package net.namekdev.theconsole.scripts

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.FileVisitResult.CONTINUE
import java.nio.file.FileVisitResult.SKIP_SUBTREE
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.attribute.BasicFileAttributes
import java.util.Queue
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.regex.Pattern
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.internal.ScriptCommand
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.state.api.IConsoleContextProvider
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.utils.RecursiveWatcher
import net.namekdev.theconsole.utils.api.IDatabase

class JsFilesManager @JvmOverloads constructor(
	settingsDatabase: IDatabase,
	private val consoleContextProvider: IConsoleContextProvider,
	private val commandManager: CommandManager,
	private val moduleManager: ModuleManager,
	scriptsWatchDir: Path = PathUtils.scriptsDir,
) {
	private val scriptsWatchDir: Path = scriptsWatchDir.toAbsolutePath().normalize()
	private val scriptsDatabase: IDatabase.ISectionAccessor = settingsDatabase.scriptsSection
	private val scriptExtensionMatcher: PathMatcher =
		FileSystems.getDefault().getPathMatcher("glob:**/*.$SCRIPT_FILE_EXTENSION")

	private val lifecycleLock = Any()
	private val scriptsLock = Any()
	private val scripts = ConcurrentSkipListMap<String, ScriptCommand>()
	private val scriptPaths = HashMap<String, Path>()
	private var watcher: RecursiveWatcher? = null
	private var reloadExecutor: ExecutorService? = null
	@Volatile
	private var disposed = false

	private val scriptsFolderWatcher = RecursiveWatcher.WatchListener { events ->
		val executor = synchronized(lifecycleLock) {
			if (disposed) return@WatchListener
			reloadExecutor ?: Executors.newSingleThreadExecutor { runnable ->
				Thread(runnable, "TheConsole-ScriptsReload").apply { isDaemon = true }
			}.also { reloadExecutor = it }
		}

		try {
			executor.execute {
				if (!disposed) {
					handleWatchEvents(events)
				}
			}
		} catch (_: RejectedExecutionException) {
			// Disposed concurrently
		}
	}

	internal fun handleWatchEvents(events: Queue<RecursiveWatcher.FileChangeEvent>) {
		synchronized(scriptsLock) {
			if (disposed) return
			val reloadedModulesInBatch = HashSet<Path>()

			for (evt in events) {
				if (disposed) return
				val fullPath = evt.parentFolderPath.resolve(evt.relativePath).toAbsolutePath().normalize()
				val isScriptFile = scriptExtensionMatcher.matches(fullPath)
				val handledByModule = moduleManager.handleWatchEvent(fullPath, evt.eventType, isScriptFile, reloadedModulesInBatch)

				if (evt.eventType == ENTRY_DELETE) {
					removeScriptsAtOrUnderPath(fullPath)
					continue
				}

				if (handledByModule) {
					continue
				}

				when (evt.eventType) {
					ENTRY_CREATE, ENTRY_MODIFY -> {
						if (evt.eventType == ENTRY_CREATE && Files.isDirectory(fullPath)) {
							reloadedModulesInBatch.addAll(analyzeScriptsFolder(fullPath))
						} else {
							tryReadScriptFile(fullPath)
						}
					}
				}
			}
		}
	}

	fun init() {
		if (!Files.isDirectory(scriptsWatchDir)) {
			val path = scriptsWatchDir.toAbsolutePath().toString()
			logs.log("No scripts folder found, creating a new one: $path")
			File(path).mkdirs()
		}

		// TODO if the scripts folder doesn't exist, then create it and copy standard scripts from internals

		analyzeScriptsFolder(scriptsWatchDir)

		try {
			val recursiveWatcher = RecursiveWatcher(scriptsWatchDir, 500, scriptsFolderWatcher)
			val shouldStart = synchronized(lifecycleLock) {
				if (disposed) {
					false
				} else {
					watcher = recursiveWatcher
					true
				}
			}
			if (shouldStart) {
				recursiveWatcher.start()
			}
		} catch (exc: IOException) {
			logs.error(exc.toString())
		}
	}

	fun dispose() {
		val currentWatcher: RecursiveWatcher?
		val currentReloadExecutor: ExecutorService?
		synchronized(lifecycleLock) {
			disposed = true
			currentWatcher = watcher
			watcher = null
			currentReloadExecutor = reloadExecutor
			reloadExecutor = null
		}
		currentWatcher?.stop()
		currentReloadExecutor?.shutdownNow()
	}

	private val logs: AppLogs
		get() = consoleContextProvider.generalLogs

	private fun createScriptStorage(name: String): IDatabase.ISectionAccessor =
		scriptsDatabase.getSection(name, true)

	private fun analyzeScriptsFolder(folder: Path): List<Path> {
		val modulePaths = ArrayList<Path>()
		val scriptPaths = ArrayList<Path>()

		Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
			override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
				val normalizedDir = dir.toAbsolutePath().normalize()
				if (normalizedDir != scriptsWatchDir && ModuleManager.isModule(normalizedDir)) {
					modulePaths.add(normalizedDir)
					return SKIP_SUBTREE
				}
				return CONTINUE
			}

			override fun visitFile(file: Path, attr: BasicFileAttributes): FileVisitResult {
				if (attr.isRegularFile) {
					scriptPaths.add(file)
				}
				return CONTINUE
			}

			override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = CONTINUE
		})

		// initialize modules first, later single-file scripts
		modulePaths.forEach { moduleManager.receiveModulePath(it) }
		scriptPaths.forEach { tryReadScriptFile(it) }
		return modulePaths
	}

	private fun tryReadScriptFile(path: Path) {
		val normalizedPath = path.toAbsolutePath().normalize()
		if (!scriptExtensionMatcher.matches(normalizedPath) || !Files.isRegularFile(normalizedPath)) {
			return
		}

		val scriptName = pathToScriptName(normalizedPath)

		try {
			val code = String(Files.readAllBytes(normalizedPath), StandardCharsets.UTF_8)
			val features = parseProvidedFeatures(code)

			synchronized(scriptsLock) {
				var script = scripts[scriptName]
				if (script == null) {
					logs.log("Loading script: $scriptName")
					script = ScriptCommand(scriptName, createScriptStorage(scriptName))
					scripts[scriptName] = script
					commandManager.put(scriptName, script)
				} else {
					logs.log("Reloading script: $scriptName")
				}
				scriptPaths[scriptName] = normalizedPath

				script.setup(code, features)
			}
		} catch (exc: IOException) {
			logs.error("$normalizedPath: $exc")
		}
	}

	private fun removeScriptsAtOrUnderPath(path: Path) {
		val normalizedPath = path.toAbsolutePath().normalize()

		synchronized(scriptsLock) {
			val namesToRemove = ArrayList<String>()
			for ((scriptName, trackedPath) in scriptPaths) {
				if (trackedPath == normalizedPath || (trackedPath.startsWith(normalizedPath) && !Files.exists(trackedPath))) {
					namesToRemove.add(scriptName)
				}
			}

			for (scriptName in namesToRemove) {
				scriptPaths.remove(scriptName)
				val script = scripts.remove(scriptName)
				if (script != null) {
					commandManager.remove(scriptName, script)
				}
			}
		}
	}

	private fun pathToScriptName(path: Path): String {
		val filename = path.fileName.toString()
		return if (filename.lowercase().endsWith(".$SCRIPT_FILE_EXTENSION")) {
			filename.substring(0, filename.length - SCRIPT_FILE_EXTENSION.length - 1)
		} else {
			filename
		}
	}

	companion object {
		private const val SCRIPT_FILE_EXTENSION = "js"
		private val PROVIDES_REGEX: Pattern = Pattern.compile(
			"""///\s*provides:\s*((\w+),?)+""",
			Pattern.UNICODE_CHARACTER_CLASS,
		)

		internal fun parseProvidedFeatures(code: String): List<String> {
			val features = ArrayList<String>()
			val firstLine = code.lineSequence().firstOrNull()
			if (firstLine != null) {
				val m = PROVIDES_REGEX.matcher(firstLine)
				m.region(0, firstLine.length)

				var i = 1
				while (m.find() && i <= m.groupCount()) {
					features.add(m.group(i))
					i += 2
				}
			}
			return features
		}
	}
}
