package net.namekdev.theconsole.modules

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchEvent
import java.util.concurrent.ConcurrentSkipListMap
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.repl.ModuleRepl
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.scripts.execution.JavaScriptEnvironment
import net.namekdev.theconsole.scripts.execution.ScriptAssertError
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextProvider
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.utils.api.IDatabase
import org.graalvm.polyglot.Source

/**
 * Registers commands.
 *
 * @author Namek
 */
class ModuleManager @JvmOverloads constructor(
	private val settings: IDatabase,
	private val commandManager: CommandManager,
	private val replManager: ReplManager,
	private val consoleContextProvider: IConsoleContextProvider,
	scriptsDir: Path = PathUtils.scriptsDir,
) {
	private val scriptsDir: Path = scriptsDir.toAbsolutePath().normalize()
	private val moduleLock = Any()
	private val loadedModules = ConcurrentSkipListMap<String, Module>()
	private val tmpJsEnv = JavaScriptEnvironment()
	@Volatile
	private var disposed = false

	private val consoleContextListener = object : ConsoleContextListener {
		override fun onNewContextCreated(context: IConsoleContext) {
			synchronized(moduleLock) {
				if (disposed) return
				ensureRequireJsInitialized(context.jsEnv)
				loadedModules.forEach { (_, module) ->
					if (context.jsEnv.getObject(module.variableName) == null) {
						triggerModuleRequire(context.jsEnv, module, true)
					}
				}
			}
		}

		override fun onContextDestroying(context: IConsoleContext) {
			synchronized(moduleLock) {
				if (disposed) return
				loadedModules.forEach { (_, module) ->
					triggerModuleUnload(context.jsEnv, module, true)
				}
			}
		}
	}

	init {
		initRequireJs(tmpJsEnv)
		consoleContextProvider.registerContextListener(consoleContextListener)
	}

	private val logs: AppLogs
		get() = consoleContextProvider.generalLogs

	internal fun findModuleForPath(path: Path): Module? {
		val normalizedPath = path.toAbsolutePath().normalize()
		return loadedModules.values.firstOrNull { module ->
			normalizedPath.startsWith(module.directory)
		}
	}

	private fun findModulesUnderPath(normalizedPath: Path): List<Module> =
		loadedModules.values.filter { module ->
			module.directory.startsWith(normalizedPath)
		}

	private fun findModuleDirectory(normalizedPath: Path): Path? {
		if (!normalizedPath.startsWith(scriptsDir) || normalizedPath == scriptsDir) {
			return null
		}

		var candidate: Path? = if (Files.isDirectory(normalizedPath)) normalizedPath else normalizedPath.parent
		var matched: Path? = null
		while (candidate != null && candidate != scriptsDir && candidate.startsWith(scriptsDir)) {
			if (isModule(candidate)) {
				matched = candidate
			}
			candidate = candidate.parent
		}
		return matched
	}

	fun doesFileBelongToModule(path: Path): Boolean = findModuleForPath(path) != null

	/**
	 * Routes a filesystem watch event if it pertains to an existing or newly created module.
	 *
	 * @return `true` if handled as a module event, `false` if the caller should handle it as a non-module path.
	 */
	fun handleWatchEvent(
		fullPath: Path,
		eventType: WatchEvent.Kind<Path>,
		isScriptFile: Boolean,
		reloadedInBatch: MutableSet<Path>,
	): Boolean {
		synchronized(moduleLock) {
			if (disposed) return false
			val normalizedPath = fullPath.toAbsolutePath().normalize()
			val existingModule = loadedModules.values.firstOrNull { module ->
				normalizedPath.startsWith(module.directory)
			}

			return when (eventType) {
				ENTRY_CREATE, ENTRY_MODIFY -> {
					if (existingModule != null) {
						val shouldReload = isScriptFile ||
							normalizedPath == existingModule.entryFile ||
							(eventType == ENTRY_CREATE && Files.isDirectory(normalizedPath))
						if (shouldReload && reloadedInBatch.add(existingModule.directory)) {
							receiveModulePathLocked(existingModule.directory)
						}
						true
					} else {
						val newModuleDir = findModuleDirectory(normalizedPath)
						if (newModuleDir != null) {
							if (reloadedInBatch.add(newModuleDir)) {
								receiveModulePathLocked(newModuleDir)
							}
							true
						} else {
							false
						}
					}
				}

				ENTRY_DELETE -> {
					if (existingModule != null) {
						val isModuleDeleted = !Files.exists(existingModule.directory) ||
							!Files.exists(existingModule.entryFile)

						if (isModuleDeleted) {
							reloadedInBatch.remove(existingModule.directory)
							receiveModuleDeletedLocked(existingModule.directory)
						} else if (
							(isScriptFile || normalizedPath == existingModule.entryFile) &&
							reloadedInBatch.add(existingModule.directory)
						) {
							receiveModulePathLocked(existingModule.directory)
						}
						true
					} else {
						val nestedDeletedModules = findModulesUnderPath(normalizedPath)
						if (nestedDeletedModules.isNotEmpty()) {
							for (module in nestedDeletedModules) {
								if (!Files.exists(module.directory) || !Files.exists(module.entryFile)) {
									reloadedInBatch.remove(module.directory)
									receiveModuleDeletedLocked(module.directory)
								}
							}
							true
						} else {
							false
						}
					}
				}

				else -> false
			}
		}
	}

	/**
	 * Load or reload a module.
	 */
	fun receiveModulePath(moduleFolder: Path) {
		synchronized(moduleLock) {
			if (disposed) return
			receiveModulePathLocked(moduleFolder.toAbsolutePath().normalize())
		}
	}

	private fun receiveModulePathLocked(normalizedFolder: Path) {
		if (normalizedFolder == scriptsDir || !normalizedFolder.startsWith(scriptsDir)) {
			return
		}

		val name = identifyModule(normalizedFolder) ?: return

		val existing = loadedModules[name]
		if (existing != null) {
			// reload module
			logs.log("Reloading module: $name")
			if (!triggerModuleRequire(existing)) {
				logs.log("Module reload was unsuccessful: $name")
			}
		} else {
			val packageJson = normalizedFolder.resolve(PACKAGE_JSON)
			val indexJs = normalizedFolder.resolve(INDEX_JS)
			var entryJs: Path? = null

			if (Files.exists(packageJson)) {
				// TODO get 'main' field inside json file
				// TODO validate package.json format, report if this file is in bad format
				entryJs = normalizedFolder.resolve("something_main.js")
			} else if (Files.exists(indexJs)) {
				entryJs = indexJs
			} else {
				logs.error("Couldn't find a module in: $normalizedFolder")
			}

			if (entryJs != null) {
				// TODO check if given variable is not already registered for other module.
				// TODO think of algorithm about other variable - maybe some module priorities configurable by user?

				val relativeFilePath = scriptsDir.relativize(entryJs)
				val relativeFilePathStr = PathUtils.normalize(relativeFilePath)
				val pathParts = relativeFilePathStr.split('/')
				if (pathParts.size < 2) {
					return
				}
				val variableName = pathParts[pathParts.size - 2]

				val moduleStorage = settings.modulesSection.getSection(name, true)
				val module = Module(name, entryJs, variableName, moduleStorage, scriptsDir)

				logs.log("Loading module: $name")
				loadedModules[name] = module
				triggerModuleRequire(module)
			}
		}
	}

	fun receiveModuleDeleted(moduleFolder: Path) {
		synchronized(moduleLock) {
			if (disposed) return
			receiveModuleDeletedLocked(moduleFolder.toAbsolutePath().normalize())
		}
	}

	private fun receiveModuleDeletedLocked(normalizedFolder: Path) {
		val module = loadedModules.values.firstOrNull { it.directory == normalizedFolder }
			?: identifyModule(normalizedFolder)?.let { loadedModules[it] }
			?: return

		logs.log("Unloading module: ${module.name}")
		loadedModules.remove(module.name)
		module.refreshCommands(commandManager, emptyList())
		module.refreshRepl(replManager, module.name, false)

		consoleContextProvider.contexts.forEach { context ->
			context.jsEnv.withContextLock {
				if (replManager.getCurrentRepl(context).name == module.name) {
					replManager.resetRepl(context)
				}
				triggerModuleUnload(context.jsEnv, module, true)
			}
		}

		triggerModuleUnload(tmpJsEnv, module, false)
	}

	fun dispose() {
		synchronized(moduleLock) {
			disposed = true
			tmpJsEnv.close()
		}
	}

	/**
	 * Gets module name in format: `{containerName}/{moduleName}`.
	 */
	private fun identifyModule(moduleDir: Path): String? {
		val packageJson = moduleDir.resolve(PACKAGE_JSON)
		if (Files.exists(packageJson)) {
			// TODO algorithm: if there is package.json then get
			// author or package name from there, otherwise INDEX_JS
			return null
		}

		val end = moduleDir.nameCount
		if (end < 2) {
			return null
		}
		return "${moduleDir.getName(end - 2)}/${moduleDir.getName(end - 1)}"
	}

	private fun triggerModuleRequire(module: Module): Boolean {
		if (!triggerModuleRequire(tmpJsEnv, module, false)) {
			return false
		}

		val replName = module.name
		// get current list of commands and REPL availability from tmpJsEnv up front
		val commands = getModuleCommandNames(tmpJsEnv, module)
		val hasRepl = module.refreshRepl(
			replManager,
			replName,
			hasModuleRepl(tmpJsEnv, module),
		)

		val activeContexts = consoleContextProvider.contexts
		activeContexts.forEach { context ->
			context.jsEnv.withContextLock {
				val currentRepl = replManager.getCurrentRepl(context)
				val wasUsingModuleRepl = currentRepl.name == replName

				if (wasUsingModuleRepl) {
					if (hasRepl && currentRepl is ModuleRepl) {
						// Dispose old REPL in place without transiently switching handler to basicHandler
						currentRepl.dispose()
					} else {
						replManager.resetRepl(context)
					}
				}

				val reloaded = triggerModuleRequire(context.jsEnv, module, true)

				if (wasUsingModuleRepl && hasRepl) {
					if (reloaded && replManager.getCurrentRepl(context) === currentRepl) {
						// Only re-attach if the user has not exited/switched the REPL in the meantime
						replManager.setRepl(context, replName)
					} else if (!reloaded && replManager.getCurrentRepl(context) === currentRepl) {
						replManager.resetRepl(context)
					}
				}
			}
		}

		// load/unload commands
		module.refreshCommands(this.commandManager, commands)

		return true
	}

	/**
	 * Load module by `require()`-ing given `.js` file.
	 */
	private fun triggerModuleRequire(jsEnv: JavaScriptEnvironment, module: Module, callLoadHooks: Boolean): Boolean {
		return jsEnv.withContextLock {
			ensureRequireJsInitialized(jsEnv)
			// if same module is already loaded then unload it first
			triggerModuleUnload(jsEnv, module, callLoadHooks)

			// load module and leave it as a global variable
			try {
				val ret = loadModule(jsEnv, module, callLoadHooks, module.context)
				if (ret is Throwable) {
					logs.error(ret.toString())
					false
				} else {
					true
				}
			} catch (assertion: ScriptAssertError) {
				logs.error("${module.name} :: module.onload - assertion error: ")
				if (assertion.isError) {
					logs.error(assertion.text)
				} else {
					logs.log(assertion.text)
				}
				false
			} catch (exc: Exception) {
				exc.printStackTrace()
				false
			} catch (error: Error) {
				error.printStackTrace()
				false
			}
		}
	}

	private fun triggerModuleUnload(jsEnv: JavaScriptEnvironment, module: Module, callOnUnload: Boolean) {
		jsEnv.withContextLock {
			val moduleObj = jsEnv.getObject(module.variableName)
			val cachePrefix = if (module.relativeDirectory.isNotEmpty()) "${module.relativeDirectory}/" else ""
			try {
				jsEnv.executeFunction(
					MODULE_UNLOADER_SOURCE,
					module.variableName,
					module.relativeEntryFilePath,
					cachePrefix,
					callOnUnload && moduleObj != null,
				)
			} catch (assertion: ScriptAssertError) {
				logs.error("${module.name} :: module.onunload - assertion error: ")
				if (assertion.isError) {
					logs.error(assertion.text)
				} else {
					logs.log(assertion.text)
				}
			}

			if (moduleObj != null) {
				jsEnv.unbindObject(module.variableName)
			}
		}
	}

	private fun loadModule(
		jsEnv: JavaScriptEnvironment,
		module: Module,
		callLoadHooks: Boolean,
		moduleContext: ModuleContext,
	): Any? = jsEnv.executeFunction(
		MODULE_LOADER_SOURCE,
		module.variableName,
		module.relativeEntryFilePath,
		callLoadHooks,
		moduleContext,
	)

	private fun getModuleCommandNames(jsEnv: JavaScriptEnvironment, module: Module): List<String> =
		jsEnv.executeFunctionToStringArray(MODULE_COMMAND_NAMES_SOURCE, module.variableName).asList()

	private fun hasModuleRepl(jsEnv: JavaScriptEnvironment, module: Module): Boolean =
		jsEnv.executeFunction(MODULE_HAS_REPL_SOURCE, module.variableName) == true

	private fun ensureRequireJsInitialized(jsEnv: JavaScriptEnvironment) {
		if (jsEnv.getObject("require") == null) {
			initRequireJs(jsEnv)
		}
	}

	private fun initRequireJs(jsEnv: JavaScriptEnvironment) {
		val normalizedScriptsDir = scriptsDir.toAbsolutePath().toString().replace('\\', '/')
		initRequireJs(jsEnv, normalizedScriptsDir)
	}

	companion object {
		private const val PACKAGE_JSON = "package.json"
		private const val INDEX_JS = "index.js"

		private val REQUIRE_JS_SOURCE: Source = Source.newBuilder(
			"js",
			ModuleManager::class.java.getResourceAsStream("require.js")!!.use { stream ->
				String(stream.readAllBytes(), StandardCharsets.UTF_8)
			},
			"theconsole-require.js",
		).buildLiteral()

		private val SET_REQUIRE_LOCAL_DIR_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(localDir) {
				if (typeof require !== 'undefined' && require.settings) {
					require.settings.localDir = localDir;
				}
			})
			""".trimIndent(),
			"theconsole-require-localdir.js",
		).buildLiteral()

		private val MODULE_LOADER_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar, entryPath, callLoadHooks, moduleContext) {
				var mod = require(entryPath);
				globalThis[moduleVar] = mod;
				if (callLoadHooks && mod && typeof mod.onload === 'function') {
					mod.onload.apply(moduleContext, null);
				}
			})
			""".trimIndent(),
			"theconsole-module-loader.js",
		).buildLiteral()

		private val MODULE_UNLOADER_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar, entryPath, cachePrefix, callOnUnload) {
				try {
					var mod = globalThis[moduleVar];
					if (callOnUnload && mod && typeof mod.onunload === 'function') {
						mod.onunload();
					}
				} finally {
					if (typeof require !== 'undefined' && require.cache) {
						delete require.cache[entryPath];
						if (cachePrefix && cachePrefix.length > 0) {
							Object.keys(require.cache).forEach(function(k) {
								if (k.indexOf(cachePrefix) === 0) {
									delete require.cache[k];
								}
							});
						}
					}
				}
			})
			""".trimIndent(),
			"theconsole-module-unloader.js",
		).buildLiteral()

		private val MODULE_COMMAND_NAMES_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar) {
				var mod = globalThis[moduleVar];
				if (!mod || !mod.commands || typeof mod.commands !== 'object') {
					return null;
				}
				return Object.keys(mod.commands);
			})
			""".trimIndent(),
			"theconsole-module-command-names.js",
		).buildLiteral()

		private val MODULE_HAS_REPL_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar) {
				var mod = globalThis[moduleVar];
				return Boolean(mod && mod.commandLineHandler && typeof mod.commandLineHandler === 'object');
			})
			""".trimIndent(),
			"theconsole-module-has-repl.js",
		).buildLiteral()

		internal fun initRequireJs(jsEnv: JavaScriptEnvironment, normalizedScriptsDir: String): Any? {
			val evalResult = jsEnv.eval(REQUIRE_JS_SOURCE)
			if (evalResult is Throwable) {
				return evalResult
			}
			return jsEnv.executeFunction(SET_REQUIRE_LOCAL_DIR_SOURCE, normalizedScriptsDir)
		}

		@JvmStatic
		fun isModule(dir: Path): Boolean {
			val packageJson = Paths.get(dir.toString(), PACKAGE_JSON)
			val indexJs = Paths.get(dir.toString(), INDEX_JS)
			return Files.exists(packageJson) || Files.exists(indexJs)
		}
	}
}
