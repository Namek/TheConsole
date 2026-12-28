package net.namekdev.theconsole.state

import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
	private val activeTeardowns = ConcurrentHashMap.newKeySet<TeardownHandle>()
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

		// Phase 1: Drain all active contexts (unsubscribing general logs), cancel/interrupt all tab workers,
		// and stop the file watcher before entering any teardown hooks.
		val contextsToDestroy = synchronized(contextLock) {
			val drained = ArrayList(contextInfos)
			contextInfos.clear()
			for (info in drained) {
				info.unsubscribeLogs()
			}
			drained
		}

		for (info in contextsToDestroy) {
			info.commandLineService.beginCancelForDispose()
		}

		jsFilesManager.dispose()

		// Phase 2: Await worker termination across all tabs against one shared grace deadline and
		// force-cancel GraalJS on any tab still stuck in non-interruptible JS BEFORE invoking
		// onContextDestroying (which acquires ModuleManager.moduleLock) on any tab.
		val cancelDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FORCED_JS_CANCEL_GRACE_MS)
		val tabsNeedingForceCancel = ArrayList<ContextInfo>()
		for (info in contextsToDestroy) {
			val remainingMs = TimeUnit.NANOSECONDS.toMillis(
				(cancelDeadlineNanos - System.nanoTime()).coerceAtLeast(0L)
			)
			if (!info.commandLineService.awaitWorkersTerminated(remainingMs)) {
				tabsNeedingForceCancel.add(info)
			}
		}

		if (tabsNeedingForceCancel.isNotEmpty()) {
			val forceCancelDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FORCED_JS_CANCEL_TIMEOUT_MS)
			// Initiate cancellation across all stuck tabs in parallel first
			for (info in tabsNeedingForceCancel) {
				info.context.jsEnv.cancelExecution(0L)
			}
			for (info in tabsNeedingForceCancel) {
				val remainingMs = TimeUnit.NANOSECONDS.toMillis(
					(forceCancelDeadlineNanos - System.nanoTime()).coerceAtLeast(0L)
				)
				if (remainingMs > 0L) {
					info.context.jsEnv.cancelExecution(remainingMs)
				}
			}
		}

		// Phase 3: Finish REPL disposal, module unload hooks, and context disposal for each tab
		// whose workers have exited; skip wedged host-I/O tabs so shutdown never hangs on contextLock/moduleLock.
		for (info in contextsToDestroy) {
			val workerExited = info !in tabsNeedingForceCancel ||
				info.commandLineService.awaitWorkersTerminated(POST_CANCEL_WORKER_AWAIT_MS)
			if (workerExited) {
				finishContextTeardown(info)
			} else {
				(info.context as? ConsoleContext)?.jsUtils?.dispose()
			}
		}

		awaitActiveTeardowns(SHUTDOWN_TEARDOWN_AWAIT_MS)

		moduleManager.dispose()
		currentTabContext = null
	}

	private fun awaitActiveTeardowns(timeoutMs: Long) {
		val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
		var interrupted = false
		while (true) {
			val snapshot = activeTeardowns.filter { it.thread !== Thread.currentThread() }
			if (snapshot.isEmpty()) break
			if (deadlineNanos - System.nanoTime() <= 0L) break
			for (handle in snapshot) {
				val waitNanos = deadlineNanos - System.nanoTime()
				if (waitNanos <= 0L) break
				try {
					handle.completed.await(waitNanos, TimeUnit.NANOSECONDS)
				} catch (_: InterruptedException) {
					interrupted = true
					break
				}
			}
			if (interrupted) break
		}
		if (interrupted) {
			Thread.currentThread().interrupt()
		}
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
		val cls = ctx.commandLineService as? CommandLineService
		val resetAction = {
			replManager.resetRepl(ctx)
			ctx.output.addTextEntry("REPL reset to default CommandLineHandler", ReplCommand.SOMEHOW_GREEN)
			Unit
		}
		if (cls != null) {
			cls.submitAction(resetAction)
		} else {
			resetAction()
		}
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
			val isAlive = synchronized(contextLock) {
				if (info !in contextInfos) {
					false
				} else {
					if (contextInfos.none { it.isSubscribedToLogs }) {
						info.subscribeToLogs(generalLogs)
					}
					true
				}
			}
			if (!isAlive) {
				return@runLater
			}

			commandLineService.submitAction {
				val stillAlive = synchronized(contextLock) { info in contextInfos }
				if (!stillAlive) {
					return@submitAction
				}
				contextListeners.forEach { it.onNewContextCreated(newContext) }
			}
		}

		return newContext
	}

	override fun destroyContext(context: IConsoleContext) {
		val runAsyncOnFx = Platform.isFxApplicationThread()
		var teardownHandle: TeardownHandle? = null

		val info = synchronized(contextLock) {
			val found = contextInfos.firstOrNull { it.context == context } ?: return
			contextInfos.remove(found)
			if (found.unsubscribeLogs() && contextInfos.none { it.isSubscribedToLogs }) {
				// find new Context for general logs
				contextInfos.firstOrNull()?.subscribeToLogs(generalLogs)
			}
			if (runAsyncOnFx) {
				val handle = TeardownHandle()
				activeTeardowns.add(handle)
				teardownHandle = handle
			}
			found
		}

		val finishTeardown = Runnable {
			info.commandLineService.beginCancelForDispose()
			val workersExited = info.commandLineService.awaitWorkersTerminated(FORCED_JS_CANCEL_GRACE_MS)
			if (!workersExited) {
				context.jsEnv.cancelExecution(FORCED_JS_CANCEL_TIMEOUT_MS)
			}

			if (workersExited || info.commandLineService.awaitWorkersTerminated(POST_CANCEL_WORKER_AWAIT_MS)) {
				finishContextTeardown(info)
			} else {
				(context as? ConsoleContext)?.jsUtils?.dispose()
			}
		}

		val handle = teardownHandle
		if (handle != null) {
			info.commandLineService.beginCancelForDispose()
			val thread = Thread({
				try {
					finishTeardown.run()
				} finally {
					activeTeardowns.remove(handle)
					handle.completed.countDown()
				}
			}, "TheConsole-TabTeardown").apply {
				isDaemon = true
			}
			handle.thread = thread
			thread.start()
		} else {
			finishTeardown.run()
		}
	}

	private fun finishContextTeardown(info: ContextInfo) {
		info.commandLineService.dispose()

		contextListeners.forEach { it.onContextDestroying(info.context) }

		val context = info.context
		if (context is ConsoleContext) {
			context.dispose()
		}
	}

	override fun setCurrentTabByContext(context: IConsoleContext) {
		currentTabContext = context
	}

	private class TeardownHandle {
		@Volatile
		var thread: Thread? = null
		val completed = CountDownLatch(1)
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

	companion object {
		private const val FORCED_JS_CANCEL_GRACE_MS = 150L
		private const val FORCED_JS_CANCEL_TIMEOUT_MS = 300L
		private const val POST_CANCEL_WORKER_AWAIT_MS = 50L
		private const val SHUTDOWN_TEARDOWN_AWAIT_MS = 1_500L
	}
}
