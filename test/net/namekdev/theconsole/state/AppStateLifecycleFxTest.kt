package net.namekdev.theconsole.state

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javafx.event.Event
import javafx.scene.Scene
import javafx.scene.control.Tab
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

		val createdByListener = ArrayList<IConsoleContext>()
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

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()
	}
}
