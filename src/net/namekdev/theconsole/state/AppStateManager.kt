package net.namekdev.theconsole.state

import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import javafx.application.Platform
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.internal.ReplCommand
import net.namekdev.theconsole.commands.internal.ScreenCommand
import net.namekdev.theconsole.commands.internal.SettingsCommand
import net.namekdev.theconsole.view.utils.WindowSettingsController
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.ResetCommandLineHandlerEvent
import net.namekdev.theconsole.events.ScriptsFolderClickEvent
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.scripts.JsFilesManager
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextManager
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.state.logging.AppLogs.Subscription
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.utils.api.IDatabase
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsolePromptInput
import net.namekdev.theconsole.view.api.IWindowController

class AppStateManager @JvmOverloads constructor(
	private val windowController: IWindowController,
	appSettingsDir: Path = PathUtils.appSettingsDir,
	private val scriptsDir: Path = appSettingsDir.resolve("scripts"),
) : IConsoleContextManager {
	private val jsFilesManager: JsFilesManager
	private val commandManager: CommandManager
	private val database: IDatabase
	private val replManager: ReplManager
	private val moduleManager: ModuleManager
	private val eventSubscriptions: List<AutoCloseable>
	val windowSettings: WindowSettingsController

	private val contextLock = Any()
	@Volatile
	private var currentTabContext: IConsoleContext? = null
	private val contextInfos = CopyOnWriteArrayList<ContextInfo>()
	override val generalLogs = AppLogs()

	private val contextListeners = CopyOnWriteArrayList<ConsoleContextListener>()

	init {
		database = Database()
		try {
			database.load(appSettingsDir.resolve("settings.db").toString())
		} catch (exc: RuntimeException) {
			generalLogs.error(exc.message ?: exc.toString())
		}

		replManager = ReplManager()
		commandManager = CommandManager(database)
		moduleManager = ModuleManager(database, commandManager, replManager, this, scriptsDir)
		jsFilesManager = JsFilesManager(database, this, commandManager, moduleManager, scriptsDir)
		jsFilesManager.init()

		windowSettings = WindowSettingsController(database.viewSection)

		commandManager.put("repl", ReplCommand(replManager))
		commandManager.put("screen", ScreenCommand(windowController, windowSettings))
		commandManager.put("settings", SettingsCommand())

		eventSubscriptions = listOf(
			Events.subscribe<ScriptsFolderClickEvent> { evt -> onOpenScriptFolder(evt) },
			Events.subscribe<ResetCommandLineHandlerEvent> { evt -> onResetCommandLineHandlerEvent(evt) },
		)
	}

	fun dispose() {
		eventSubscriptions.forEach { subscription ->
			try {
				subscription.close()
			} catch (_: Exception) {
			}
		}

		jsFilesManager.dispose()

		for (info in ArrayList(contextInfos)) {
			destroyContext(info.context)
		}

		moduleManager.dispose()
		currentTabContext = null
	}

	fun onOpenScriptFolder(@Suppress("UNUSED_PARAMETER") evt: ScriptsFolderClickEvent) {
		windowController.isVisible = false
		val dir = scriptsDir
		Thread({
			try {
				Files.createDirectories(dir)
				if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
					Desktop.getDesktop().open(dir.toFile())
				} else if (PathUtils.IS_MAC) {
					ProcessBuilder("open", dir.toAbsolutePath().toString()).start()
				} else if (!PathUtils.IS_WINDOWS) {
					ProcessBuilder("xdg-open", dir.toAbsolutePath().toString()).start()
				}
			} catch (exc: Exception) {
				generalLogs.error("Could not open scripts folder: ${exc.message}")
			}
		}, "OpenScriptsFolder").apply {
			isDaemon = true
			start()
		}
	}

	fun onResetCommandLineHandlerEvent(@Suppress("UNUSED_PARAMETER") evt: ResetCommandLineHandlerEvent) {
		val ctx = currentTabContext ?: return
		replManager.resetRepl(ctx)
		ctx.output.addTextEntry("REPL reset to default CommandLineHandler", ReplCommand.SOMEHOW_GREEN)
	}

	// management

	override fun createContext(input: IConsolePromptInput, output: IConsoleOutput): IConsoleContext {
		val newContext = ConsoleContext(windowController, input, output)
		val commandLineService = CommandLineService(newContext, commandManager)

		newContext.commandLineService = commandLineService

		val info = ContextInfo(newContext, commandLineService)
		synchronized(contextLock) {
			contextInfos.add(info)
		}

		Platform.runLater {
			val isAlive = synchronized(contextLock) { info in contextInfos }
			if (!isAlive) {
				return@runLater
			}

			contextListeners.forEach { it.onNewContextCreated(newContext) }

			synchronized(contextLock) {
				if (info in contextInfos && contextInfos.none { it.isSubscribedToLogs }) {
					info.subscribeToLogs(generalLogs)
				}
			}
		}

		return newContext
	}

	override fun destroyContext(context: IConsoleContext) {
		val info = synchronized(contextLock) {
			val found = contextInfos.firstOrNull { it.context == context } ?: return
			contextInfos.remove(found)
			found
		}

		info.commandLineService.dispose()

		contextListeners.forEach { it.onContextDestroying(context) }

		if (context is ConsoleContext) {
			context.dispose()
		}

		synchronized(contextLock) {
			if (info.unsubscribeLogs() && contextInfos.none { it.isSubscribedToLogs }) {
				// find new Context for general logs
				contextInfos.firstOrNull()?.subscribeToLogs(generalLogs)
			}
		}
	}

	override fun setCurrentTabByContext(context: IConsoleContext) {
		currentTabContext = context
	}

	private class ContextInfo(
		val context: IConsoleContext,
		val commandLineService: CommandLineService,
	) {
		@Volatile
		var logsSubscription: Subscription? = null

		val isSubscribedToLogs: Boolean
			get() = logsSubscription != null

		fun subscribeToLogs(generalLogs: AppLogs) {
			logsSubscription = generalLogs.subscribe { log ->
				if (log.isError) {
					context.output.addErrorEntry(log.text)
				} else {
					context.output.addTextEntry(log.text)
				}
			}
		}

		fun unsubscribeLogs(): Boolean {
			val subscription = logsSubscription ?: return false
			subscription.unsubscribe()
			logsSubscription = null
			return true
		}
	}

	// provider

	override val contextForCurrentTab: IConsoleContext?
		get() = currentTabContext

	override val contexts: List<IConsoleContext>
		get() = contextInfos.map { it.context }

	override fun registerContextListener(listener: ConsoleContextListener) {
		contextListeners.add(listener)
	}

	val viewSettings: IDatabase.ISectionAccessor
		get() = database.viewSection
}
