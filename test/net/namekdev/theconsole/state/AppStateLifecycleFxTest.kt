package net.namekdev.theconsole.state

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchEvent
import java.util.LinkedList
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javafx.event.Event
import javafx.scene.Scene
import javafx.scene.control.Tab
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.ResetCommandLineHandlerEvent
import net.namekdev.theconsole.events.ScriptsFolderClickEvent
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.scripts.JsFilesManager
import net.namekdev.theconsole.scripts.execution.JavaScriptEnvironment
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.FxTestSupport.createStubContextManager
import net.namekdev.theconsole.testutil.FxTestSupport.flushFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.getPrivateField
import net.namekdev.theconsole.testutil.FxTestSupport.runOnFxThread
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.RecursiveWatcher
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.components.ConsoleView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class AppStateLifecycleFxTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun tabCloseRequestDisposesConsoleTabAndDestroysContext() {
		val destroyedContexts = ArrayList<IConsoleContext>()
		val contextManager = createStubContextManager(onDestroy = { destroyedContexts.add(it) })

		val (tab1, tab2) = runOnFxThread {
			val view = ConsoleView()
			Scene(view, 800.0, 400.0)
			view.init(contextManager, null)
			val t1 = view.createTab()
			val t2 = view.createTab()

			// Attach pending scene focus listener on t2 so we can verify tab.dispose() clears it
			t2.focusInput()
			assertNotNull("Expected pendingSceneFocusListener before close", getPrivateField(t2, "pendingSceneFocusListener"))

			// Fire tab close request on t2 (simulates clicking tab × button)
			val closeEvt = Event(t2, t2, Tab.TAB_CLOSE_REQUEST_EVENT)
			t2.onCloseRequest.handle(closeEvt)
			assertFalse("Closing second tab should not consume close event", closeEvt.isConsumed)
			view.tabPane.tabs.remove(t2)

			assertNull("tab.dispose() should clear pendingSceneFocusListener on tab close request", getPrivateField(t2, "pendingSceneFocusListener"))
			assertEquals(listOf(t2.context), destroyedContexts)

			// Closing the last remaining tab must be consumed without destroying context
			val lastCloseEvt = Event(t1, t1, Tab.TAB_CLOSE_REQUEST_EVENT)
			t1.onCloseRequest.handle(lastCloseEvt)
			assertTrue("Last tab close request must be consumed", lastCloseEvt.isConsumed)
			assertEquals(1, destroyedContexts.size)

			view.dispose()
			Pair(t1, t2)
		}

		assertNotNull(tab1)
		assertNotNull(tab2)
	}

	@Test
	fun appStateManagerDisposeCleansUpEventsWatcherModuleEnvAndContexts() {
		val settingsDir = tempFolder.newFolder("app-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val windowController = mock(IWindowController::class.java)

		val manager = AppStateManager(windowController, settingsDir, scriptsDir)
		val output = RecordingConsoleOutput()
		val ctx = manager.createContext(StubPromptInput(), output)
		manager.setCurrentTabByContext(ctx)
		flushFxThread()

		assertEquals(1, manager.contexts.size)
		assertEquals(2, ctx.jsEnv.eval("1 + 1"))

		manager.dispose()

		// 1) All contexts destroyed and their JsEnvs closed
		assertTrue("All contexts should be destroyed on dispose()", manager.contexts.isEmpty())
		assertNull("Disposed context jsEnv should be closed", ctx.jsEnv.eval("1 + 1"))

		// 2) Global Events subscriptions removed
		output.texts.clear()
		Events.post(ResetCommandLineHandlerEvent())
		assertTrue("ResetCommandLineHandlerEvent must not fire after dispose()", output.texts.isEmpty())

		Events.post(ScriptsFolderClickEvent(Any()))
		verify(windowController, never()).isVisible = false

		// 3) JsFilesManager watcher stopped and cleared
		val jsFilesManager = getPrivateField(manager, "jsFilesManager") as JsFilesManager
		assertNull("JsFilesManager watcher should be stopped and cleared", getPrivateField(jsFilesManager, "watcher"))

		// 4) ModuleManager tmpJsEnv closed
		val moduleManager = getPrivateField(manager, "moduleManager") as ModuleManager
		val tmpJsEnv = getPrivateField(moduleManager, "tmpJsEnv") as JavaScriptEnvironment
		assertNull("ModuleManager tmpJsEnv should be closed on dispose()", tmpJsEnv.eval("1 + 1"))
	}

	@Test
	fun rapidDualContextCreationSubscribesGeneralLogsAndDestroyBeforeFlushSkipsDeadContext() {
		val settingsDir = tempFolder.newFolder("rapid-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)

		val createdByListener = CopyOnWriteArrayList<IConsoleContext>()
		manager.registerContextListener(object : ConsoleContextListener {
			override fun onNewContextCreated(context: IConsoleContext) {
				createdByListener.add(context)
			}
			override fun onContextDestroying(context: IConsoleContext) {}
		})

		try {
			val out1 = RecordingConsoleOutput()
			val out2 = RecordingConsoleOutput()
			val outDead = RecordingConsoleOutput()

			// Run inside a single FX turn so none of the Platform.runLater callbacks run until after all operations
			val (ctx1, ctx2, ctxDead) = runOnFxThread {
				val c1 = manager.createContext(StubPromptInput(), out1)
				val c2 = manager.createContext(StubPromptInput(), out2)
				val cDead = manager.createContext(StubPromptInput(), outDead)
				manager.destroyContext(cDead)
				Triple(c1, c2, cDead)
			}

			flushFxThread()
			waitUntil(5_000) { createdByListener.contains(ctx1) && createdByListener.contains(ctx2) }

			// Dead context destroyed before runLater must NEVER receive onNewContextCreated
			assertTrue(createdByListener.contains(ctx1))
			assertTrue(createdByListener.contains(ctx2))
			assertFalse("Context destroyed before FX flush must not receive onNewContextCreated", createdByListener.contains(ctxDead))

			// Even though 2 tabs existed before the first runLater ran, generalLogs must attach to exactly one active tab
			manager.generalLogs.log("startup-notice")
			val recipients = listOf(out1, out2).count { it.texts.contains("startup-notice") }
			assertEquals("Exactly one active context should receive generalLogs", 1, recipients)
			assertFalse("Destroyed context must not receive generalLogs", outDead.texts.contains("startup-notice"))

			// Destroying the subscribed context transfers generalLogs to the remaining active context
			manager.destroyContext(ctx1)
			manager.generalLogs.log("after-close-notice")
			assertTrue("Remaining active context should take over generalLogs", out2.texts.contains("after-close-notice"))
		} finally {
			manager.dispose()
		}
	}

	@Test
	fun destroyContextAndAppDisposeInvokeModuleReplDisposeBeforeModuleUnload() {
		val settingsDir = tempFolder.newFolder("repl-teardown-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("closerepl"))
		Files.writeString(
			modDir.resolve("index.js"),
			"""
			module.exports = {
				onunload: function() {
					console.log("module-unloaded");
				},
				commandLineHandler: {
					handleExecution: function() {},
					dispose: function() {
						this.context.output.addTextEntry("repl-disposed");
					}
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		try {
			val out1 = RecordingConsoleOutput()
			val out2 = RecordingConsoleOutput()
			val ctx1 = manager.createContext(StubPromptInput(), out1)
			val ctx2 = manager.createContext(StubPromptInput(), out2)
			flushFxThread()
			waitUntil(5_000) {
				ctx1.jsEnv.getObject("closerepl") != null && ctx2.jsEnv.getObject("closerepl") != null
			}

			val replManager = getPrivateField(manager, "replManager") as ReplManager
			val replName = "scripts/closerepl"
			assertNotNull("Expected closerepl module REPL to be registered", replManager.getDynamicRepl(replName))

			replManager.setRepl(ctx1, replName)
			replManager.setRepl(ctx2, replName)

			// 1) Tab close (destroyContext) runs ModuleRepl.dispose() before module.onunload()
			out1.texts.clear()
			manager.destroyContext(ctx1)
			val disposeIdx1 = out1.texts.indexOf("repl-disposed")
			val unloadIdx1 = out1.texts.indexOf("module-unloaded")
			assertTrue("destroyContext must run ModuleRepl.dispose(), got: ${out1.texts}", disposeIdx1 >= 0)
			assertTrue("destroyContext must run module.onunload(), got: ${out1.texts}", unloadIdx1 >= 0)
			assertTrue("ModuleRepl.dispose() must run before module.onunload(), got: ${out1.texts}", disposeIdx1 < unloadIdx1)

			// 2) App shutdown (AppStateManager.dispose) also runs ModuleRepl.dispose() before module.onunload()
			out2.texts.clear()
			manager.dispose()
			val disposeIdx2 = out2.texts.indexOf("repl-disposed")
			val unloadIdx2 = out2.texts.indexOf("module-unloaded")
			assertTrue("AppStateManager.dispose() must run ModuleRepl.dispose(), got: ${out2.texts}", disposeIdx2 >= 0)
			assertTrue("AppStateManager.dispose() must run module.onunload(), got: ${out2.texts}", unloadIdx2 >= 0)
			assertTrue("ModuleRepl.dispose() must run before module.onunload() on app dispose, got: ${out2.texts}", disposeIdx2 < unloadIdx2)
		} finally {
			manager.dispose()
		}
	}

	@Test
	fun appStateManagerDisposeDoesNotHangWhenBackgroundModuleReloadWaitsOnBusyTab() {
		val settingsDir = tempFolder.newFolder("shutdown-busy-reload-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("busymod"))
		val indexJs = modDir.resolve("index.js")
		Files.writeString(
			indexJs,
			"""
			module.exports = {
				commands: {
					busyCmd: () => "v1"
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		val jsFilesManager = getPrivateField(manager, "jsFilesManager") as JsFilesManager
		val moduleManager = getPrivateField(manager, "moduleManager") as ModuleManager
		val tmpJsEnv = getPrivateField(moduleManager, "tmpJsEnv") as JavaScriptEnvironment

		try {
			val input = StubPromptInput()
			val output = RecordingConsoleOutput()
			val ctx = manager.createContext(input, output)
			manager.setCurrentTabByContext(ctx)
			flushFxThread()
			waitUntil(5_000) { ctx.jsEnv.getObject("busymod") != null }

			val holdEntered = CountDownLatch(1)
			val holdInterrupted = CountDownLatch(1)
			ctx.jsEnv.bindObject(
				"__holdJsLock",
				Runnable {
					holdEntered.countDown()
					try {
						Thread.sleep(30_000)
					} catch (_: InterruptedException) {
						holdInterrupted.countDown()
					}
				},
			)

			// 1) Start a slow JS command on the tab's execution worker that holds ctx.jsEnv.contextLock
			val cls = ctx.commandLineService as CommandLineService
			input.setLine("__holdJsLock.run()")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertTrue("Timed out waiting for busy tab to acquire jsEnv.contextLock", holdEntered.await(5, TimeUnit.SECONDS))

			// 2) Start a background module reload that acquires scriptsLock + moduleLock and blocks on ctx.jsEnv.contextLock
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						busyCmd: () => "v2"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			val reloadStarted = CountDownLatch(1)
			val reloadFinished = CountDownLatch(1)
			val reloadThread = Thread({
				reloadStarted.countDown()
				jsFilesManager.handleWatchEvents(
					LinkedList(
						listOf(
							RecursiveWatcher.FileChangeEvent(
								modDir,
								object : WatchEvent<Path> {
									override fun kind(): WatchEvent.Kind<Path> = ENTRY_MODIFY
									override fun count(): Int = 1
									override fun context(): Path = Path.of("index.js")
								},
							)
						)
					)
				)
				reloadFinished.countDown()
			}, "Test-BlockedReload").apply { isDaemon = true }
			reloadThread.start()
			assertTrue(reloadStarted.await(5, TimeUnit.SECONDS))

			// Wait until reloadThread is actually blocked waiting on ctx.jsEnv.contextLock
			val blockDeadline = System.currentTimeMillis() + 5_000
			while (System.currentTimeMillis() < blockDeadline && reloadThread.state != Thread.State.BLOCKED) {
				Thread.sleep(10)
			}
			assertEquals("Expected background reload thread to block on busy tab's contextLock", Thread.State.BLOCKED, reloadThread.state)

			// 3) Dispose AppStateManager from a shutdown thread — must cancel busy tab and finish without deadlocking!
			val disposeFinished = CountDownLatch(1)
			val disposeError = java.util.concurrent.atomic.AtomicReference<Throwable?>()
			val shutdownThread = Thread({
				try {
					manager.dispose()
				} catch (t: Throwable) {
					disposeError.set(t)
				} finally {
					disposeFinished.countDown()
				}
			}, "Test-Shutdown").apply { isDaemon = true }
			shutdownThread.start()

			assertTrue("AppStateManager.dispose() hung while background reload waited on busy tab", disposeFinished.await(5, TimeUnit.SECONDS))
			disposeError.get()?.let { throw AssertionError("AppStateManager.dispose() threw", it) }

			assertTrue("Busy tab worker should have been interrupted during shutdown", holdInterrupted.await(5, TimeUnit.SECONDS))
			assertTrue("Blocked reload thread should unblock and finish cleanly", reloadFinished.await(5, TimeUnit.SECONDS))
			assertTrue("All contexts should be destroyed", manager.contexts.isEmpty())
			assertNull("Disposed context jsEnv should be closed", ctx.jsEnv.eval("1 + 1"))
			assertNull("ModuleManager tmpJsEnv should be closed", tmpJsEnv.eval("1 + 1"))
			assertNull("JsFilesManager watcher should be cleared", getPrivateField(jsFilesManager, "watcher"))
		} finally {
			manager.dispose()
		}
	}

	@Test
	fun appStateManagerDisposeOnFxThreadWithBusyTabRunsReplDisposeAndModuleUnload() {
		val settingsDir = tempFolder.newFolder("fx-dispose-busy-tab-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("fxbusymod"))
		Files.writeString(
			modDir.resolve("index.js"),
			"""
			module.exports = {
				onunload: function() {
					console.log("fxbusy-module-unloaded");
				},
				commandLineHandler: {
					handleExecution: function(input) {
						__fxBusyHold.run();
					},
					dispose: function() {
						this.context.output.addTextEntry("fxbusy-repl-disposed");
					}
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		try {
			val input = StubPromptInput()
			val output = RecordingConsoleOutput()
			val ctx = manager.createContext(input, output)
			manager.setCurrentTabByContext(ctx)
			flushFxThread()
			waitUntil(5_000) { ctx.jsEnv.getObject("fxbusymod") != null }

			val replManager = getPrivateField(manager, "replManager") as ReplManager
			val replName = "scripts/fxbusymod"
			replManager.setRepl(ctx, replName)

			val holdEntered = CountDownLatch(1)
			val holdInterrupted = CountDownLatch(1)
			ctx.jsEnv.bindObject(
				"__fxBusyHold",
				Runnable {
					holdEntered.countDown()
					try {
						Thread.sleep(30_000)
					} catch (_: InterruptedException) {
						holdInterrupted.countDown()
					}
				},
			)

			val cls = ctx.commandLineService as CommandLineService
			input.setLine("block")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertTrue("Busy REPL command should start executing", holdEntered.await(5, TimeUnit.SECONDS))

			output.texts.clear()

			// Call AppStateManager.dispose() directly on the JavaFX Application Thread while the tab is busy
			runOnFxThread {
				manager.dispose()
			}

			assertTrue("Busy tab command should have been interrupted", holdInterrupted.await(5, TimeUnit.SECONDS))
			val disposeIdx = output.texts.indexOf("fxbusy-repl-disposed")
			val unloadIdx = output.texts.indexOf("fxbusy-module-unloaded")
			assertTrue("FX-thread AppStateManager.dispose() must run ModuleRepl.dispose(), got: ${output.texts}", disposeIdx >= 0)
			assertTrue("FX-thread AppStateManager.dispose() must run module.onunload() before moduleManager.dispose(), got: ${output.texts}", unloadIdx >= 0)
			assertTrue("ModuleRepl.dispose() must run before module.onunload(), got: ${output.texts}", disposeIdx < unloadIdx)
			assertTrue("All contexts should be destroyed", manager.contexts.isEmpty())
			assertNull("Context jsEnv should be closed", ctx.jsEnv.eval("1 + 1"))
		} finally {
			manager.dispose()
		}
	}

	@Test
	fun appStateManagerDisposeDoesNotDeadlockWhenIdleTabPrecedesInfiniteJsTabDuringModuleReload() {
		val settingsDir = tempFolder.newFolder("three-thread-deadlock-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("deadlockmod"))
		val indexJs = modDir.resolve("index.js")
		Files.writeString(
			indexJs,
			"""
			module.exports = {
				onunload: function() {
					console.log("deadlockmod-unloaded");
				},
				commands: {
					dlCmd: () => "v1"
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		val jsFilesManager = getPrivateField(manager, "jsFilesManager") as JsFilesManager
		val moduleManager = getPrivateField(manager, "moduleManager") as ModuleManager
		val tmpJsEnv = getPrivateField(moduleManager, "tmpJsEnv") as JavaScriptEnvironment

		try {
			// Tab 1 (earlier in contextInfos): idle
			val out1 = RecordingConsoleOutput()
			val ctx1 = manager.createContext(StubPromptInput(), out1)
			// Tab 2 (later in contextInfos): will run a non-interruptible infinite JS loop
			val input2 = StubPromptInput()
			val out2 = RecordingConsoleOutput()
			val ctx2 = manager.createContext(input2, out2)
			flushFxThread()
			waitUntil(5_000) {
				ctx1.jsEnv.getObject("deadlockmod") != null && ctx2.jsEnv.getObject("deadlockmod") != null
			}

			val loopStarted = CountDownLatch(1)
			ctx2.jsEnv.bindObject("__loopEntered", Runnable { loopStarted.countDown() })

			val cls2 = ctx2.commandLineService as CommandLineService
			input2.setLine("__loopEntered.run(); while (true) {}")
			cls2.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertTrue("Tab 2 infinite JS loop should start executing", loopStarted.await(5, TimeUnit.SECONDS))

			// Trigger a background module reload that acquires ModuleManager.moduleLock and blocks on Tab 2's contextLock
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onunload: function() {
						console.log("deadlockmod-unloaded-v2");
					},
					commands: {
						dlCmd: () => "v2"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			val reloadFinished = CountDownLatch(1)
			val reloadThread = Thread({
				jsFilesManager.handleWatchEvents(
					LinkedList(
						listOf(
							RecursiveWatcher.FileChangeEvent(
								modDir,
								object : WatchEvent<Path> {
									override fun kind(): WatchEvent.Kind<Path> = ENTRY_MODIFY
									override fun count(): Int = 1
									override fun context(): Path = Path.of("index.js")
								},
							)
						)
					)
				)
				reloadFinished.countDown()
			}, "Test-DeadlockReload").apply { isDaemon = true }
			reloadThread.start()

			val blockDeadline = System.currentTimeMillis() + 5_000
			while (System.currentTimeMillis() < blockDeadline && reloadThread.state != Thread.State.BLOCKED) {
				Thread.sleep(10)
			}
			assertEquals("Expected reload thread to block on Tab 2's jsEnv.contextLock", Thread.State.BLOCKED, reloadThread.state)

			// Dispose AppStateManager: must cancel Tab 2 BEFORE calling onContextDestroying(Tab 1) so no 3-thread deadlock occurs!
			out1.texts.clear()
			val disposeFinished = CountDownLatch(1)
			val disposeError = java.util.concurrent.atomic.AtomicReference<Throwable?>()
			val shutdownThread = Thread({
				try {
					manager.dispose()
				} catch (t: Throwable) {
					disposeError.set(t)
				} finally {
					disposeFinished.countDown()
				}
			}, "Test-DeadlockShutdown").apply { isDaemon = true }
			shutdownThread.start()

			assertTrue("AppStateManager.dispose() deadlocked with idle Tab 1 + looping Tab 2 + blocked reload", disposeFinished.await(5, TimeUnit.SECONDS))
			disposeError.get()?.let { throw AssertionError("AppStateManager.dispose() threw", it) }

			assertTrue("Blocked reload thread should unblock and finish cleanly", reloadFinished.await(5, TimeUnit.SECONDS))
			assertTrue("Idle Tab 1 should still run module.onunload() cleanly", out1.texts.any { it.startsWith("deadlockmod-unloaded") })
			assertTrue("All contexts should be destroyed", manager.contexts.isEmpty())
			assertNull("Tab 1 jsEnv should be closed", ctx1.jsEnv.eval("1 + 1"))
			assertNull("Tab 2 jsEnv should be closed", ctx2.jsEnv.eval("1 + 1"))
			assertNull("ModuleManager tmpJsEnv should be closed", tmpJsEnv.eval("1 + 1"))
		} finally {
			manager.dispose()
		}
	}

	@Test
	fun createContextDoesNotBlockFxThreadWhenModuleLockIsHeldAndAvoidsUninitializedRequireRace() {
		val settingsDir = tempFolder.newFolder("create-context-off-fx-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("initmod"))
		val indexJs = modDir.resolve("index.js")
		Files.writeString(
			indexJs,
			"""
			module.exports = {
				onload: function() { console.log("initmod-v1-loaded"); },
				commands: {
					initCmd: () => "v1"
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		val jsFilesManager = getPrivateField(manager, "jsFilesManager") as JsFilesManager
		val loggedErrors = CopyOnWriteArrayList<String>()
		val logSub = manager.generalLogs.subscribe { entry ->
			if (entry.isError) {
				loggedErrors.add(entry.text)
			}
		}

		try {
			// Tab 1: wait for initial module load, then block holding Tab 1's jsEnv.contextLock
			val input1 = StubPromptInput()
			val ctx1 = manager.createContext(input1, RecordingConsoleOutput())
			flushFxThread()
			waitUntil(5_000) { ctx1.jsEnv.getObject("initmod") != null }

			val holdEntered = CountDownLatch(1)
			val releaseHold = CountDownLatch(1)
			ctx1.jsEnv.bindObject(
				"__holdTab1",
				Runnable {
					holdEntered.countDown()
					try {
						releaseHold.await(15, TimeUnit.SECONDS)
					} catch (_: InterruptedException) {
					}
				},
			)
			val cls1 = ctx1.commandLineService as CommandLineService
			input1.setLine("__holdTab1.run()")
			cls1.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertTrue(holdEntered.await(5, TimeUnit.SECONDS))

			// Start a background module reload that acquires ModuleManager.moduleLock and blocks on Tab 1's contextLock
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() { console.log("initmod-v2-loaded"); },
					commands: {
						initCmd: () => "v2"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			val reloadFinished = CountDownLatch(1)
			val reloadThread = Thread({
				jsFilesManager.handleWatchEvents(
					LinkedList(
						listOf(
							RecursiveWatcher.FileChangeEvent(
								modDir,
								object : WatchEvent<Path> {
									override fun kind(): WatchEvent.Kind<Path> = ENTRY_MODIFY
									override fun count(): Int = 1
									override fun context(): Path = Path.of("index.js")
								},
							)
						)
					)
				)
				reloadFinished.countDown()
			}, "Test-ModuleLockReload").apply { isDaemon = true }
			reloadThread.start()
			waitUntil(5_000) { reloadThread.state == Thread.State.BLOCKED }

			// Create Tab 2 on the FX thread (simulating Ctrl+T) AND flush FX thread while moduleLock is held!
			val out2 = RecordingConsoleOutput()
			val startNanos = System.nanoTime()
			val ctx2 = runOnFxThread {
				manager.createContext(StubPromptInput(), out2)
			}
			flushFxThread()
			val fxElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
			assertTrue(
				"createContext() + FX flush must not block on ModuleManager.moduleLock (took ${fxElapsedMs}ms)",
				fxElapsedMs < 500,
			)

			// Also create Tab 3 and immediately trigger a reload once unblocked (tests uninitialized require race!)
			val out3 = RecordingConsoleOutput()
			val ctx3 = manager.createContext(StubPromptInput(), out3)

			// Unblock Tab 1 so reloadThread completes and Tab 2 & Tab 3 initialize cleanly
			releaseHold.countDown()
			assertTrue(reloadFinished.await(5, TimeUnit.SECONDS))
			flushFxThread()

			waitUntil(5_000) {
				ctx2.jsEnv.getObject("initmod") != null && ctx3.jsEnv.getObject("initmod") != null
			}
			assertEquals("v2", ctx2.jsEnv.eval("initmod.commands.initCmd()"))
			assertEquals("v2", ctx3.jsEnv.eval("initmod.commands.initCmd()"))
			assertTrue(
				"Concurrent reload during tab creation must not produce ReferenceError/loader errors, got: $loggedErrors",
				loggedErrors.isEmpty(),
			)
		} finally {
			logSub.unsubscribe()
			manager.dispose()
		}
	}

	@Test
	fun appStateManagerDisposeWaitsForInFlightAsyncTabTeardownBeforeDisposingModuleManager() {
		val settingsDir = tempFolder.newFolder("async-teardown-join-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("joinmod"))
		Files.writeString(
			modDir.resolve("index.js"),
			"""
			module.exports = {
				onunload: function() {
					__slowUnloadDelay.run();
					console.log("joinmod-unloaded");
				},
				commandLineHandler: {
					handleExecution: function() {
						__busyBeforeClose.run();
					},
					dispose: function() {
						this.context.output.addTextEntry("joinmod-repl-disposed");
					}
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		try {
			val input = StubPromptInput()
			val output = RecordingConsoleOutput()
			val ctx = manager.createContext(input, output)
			flushFxThread()
			waitUntil(5_000) { ctx.jsEnv.getObject("joinmod") != null }

			val replManager = getPrivateField(manager, "replManager") as ReplManager
			replManager.setRepl(ctx, "scripts/joinmod")

			val busyEntered = CountDownLatch(1)
			val unloadStarted = CountDownLatch(1)
			ctx.jsEnv.bindObject(
				"__busyBeforeClose",
				Runnable {
					busyEntered.countDown()
					try {
						Thread.sleep(30_000)
					} catch (_: InterruptedException) {
					}
				},
			)
			ctx.jsEnv.bindObject(
				"__slowUnloadDelay",
				Runnable {
					unloadStarted.countDown()
					Thread.sleep(120)
				},
			)

			val cls = ctx.commandLineService as CommandLineService
			input.setLine("work")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertTrue(busyEntered.await(5, TimeUnit.SECONDS))

			output.texts.clear()

			// Close the busy tab on the FX thread (spawning async TheConsole-TabTeardown)
			runOnFxThread {
				manager.destroyContext(ctx)
			}

			// Immediately invoke AppStateManager.dispose() while TheConsole-TabTeardown is still running!
			manager.dispose()

			// AppStateManager.dispose() must NOT return until the async tab teardown finishes
			// both ModuleRepl.dispose() and module.onunload() BEFORE moduleManager.dispose() runs.
			assertTrue("module.onunload() should have started", unloadStarted.await(1, TimeUnit.SECONDS))
			val disposeIdx = output.texts.indexOf("joinmod-repl-disposed")
			val unloadIdx = output.texts.indexOf("joinmod-unloaded")
			assertTrue("Async teardown must finish ModuleRepl.dispose() before AppStateManager.dispose() returns, got: ${output.texts}", disposeIdx >= 0)
			assertTrue("Async teardown must finish module.onunload() before moduleManager.dispose(), got: ${output.texts}", unloadIdx >= 0)
			assertTrue("ModuleRepl.dispose() must run before module.onunload(), got: ${output.texts}", disposeIdx < unloadIdx)
			assertNull("Closed context jsEnv must be closed when AppStateManager.dispose() returns", ctx.jsEnv.eval("1 + 1"))
		} finally {
			manager.dispose()
		}
	}

	@Test
	fun appStateManagerDisposeCompletesBoundedlyWhenTabIsWedgedInUninterruptibleHostIoWhileCleaningNormalTabs() {
		val settingsDir = tempFolder.newFolder("uninterruptible-io-shutdown-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("iomod"))
		Files.writeString(
			modDir.resolve("index.js"),
			"""
			module.exports = {
				onunload: function() {
					console.log("iomod-unloaded");
				},
				commandLineHandler: {
					handleExecution: function() {},
					dispose: function() {
						this.context.output.addTextEntry("iomod-repl-disposed");
					}
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		val releaseWedgedIo = CountDownLatch(1)
		val wedgedWorkerExited = CountDownLatch(1)

		try {
			// Tab 1: normal idle tab with module REPL active
			val outNormal = RecordingConsoleOutput()
			val normalCtx = manager.createContext(StubPromptInput(), outNormal)

			// Tab 2: wedged in an uninterruptible host I/O call (ignores InterruptedException)
			val wedgedInput = StubPromptInput()
			val wedgedCtx = manager.createContext(wedgedInput, RecordingConsoleOutput())

			flushFxThread()
			waitUntil(5_000) {
				normalCtx.jsEnv.getObject("iomod") != null && wedgedCtx.jsEnv.getObject("iomod") != null
			}

			val replManager = getPrivateField(manager, "replManager") as ReplManager
			replManager.setRepl(normalCtx, "scripts/iomod")

			val wedgedEntered = CountDownLatch(1)
			wedgedCtx.jsEnv.bindObject(
				"__wedgedHostIo",
				Runnable {
					wedgedEntered.countDown()
					try {
						while (releaseWedgedIo.count > 0) {
							try {
								releaseWedgedIo.await(5, TimeUnit.SECONDS)
							} catch (_: InterruptedException) {
							}
						}
					} finally {
						wedgedWorkerExited.countDown()
					}
				},
			)

			val wedgedCls = wedgedCtx.commandLineService as CommandLineService
			wedgedInput.setLine("__wedgedHostIo.run()")
			wedgedCls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertTrue("Wedged host I/O call should start", wedgedEntered.await(5, TimeUnit.SECONDS))

			outNormal.texts.clear()

			// AppStateManager.dispose() must complete within bounded time without hanging on wedged Tab 2,
			// while still running normal Tab 1's ModuleRepl.dispose() -> module.onunload() cleanly!
			val startNanos = System.nanoTime()
			manager.dispose()
			val disposeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

			assertTrue("AppStateManager.dispose() must complete within bounded time despite wedged host I/O (took ${disposeMs}ms)", disposeMs < 3_000)
			val disposeIdx = outNormal.texts.indexOf("iomod-repl-disposed")
			val unloadIdx = outNormal.texts.indexOf("iomod-unloaded")
			assertTrue("Normal tab must still run ModuleRepl.dispose(), got: ${outNormal.texts}", disposeIdx >= 0)
			assertTrue("Normal tab must still run module.onunload(), got: ${outNormal.texts}", unloadIdx >= 0)
			assertTrue("Normal tab must run ModuleRepl.dispose() before module.onunload(), got: ${outNormal.texts}", disposeIdx < unloadIdx)
			assertTrue("All contexts should be cleared", manager.contexts.isEmpty())
			assertNull("Normal tab jsEnv should be closed", normalCtx.jsEnv.eval("1 + 1"))
		} finally {
			releaseWedgedIo.countDown()
			assertTrue("Wedged test worker should exit cleanly once latch released", wedgedWorkerExited.await(5, TimeUnit.SECONDS))
			manager.dispose()
		}
	}

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()

		private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
			val deadline = System.currentTimeMillis() + timeoutMs
			while (System.currentTimeMillis() < deadline) {
				if (condition()) return
				Thread.sleep(15)
			}
			assertTrue("Timed out after ${timeoutMs}ms waiting for condition", condition())
		}
	}
}
