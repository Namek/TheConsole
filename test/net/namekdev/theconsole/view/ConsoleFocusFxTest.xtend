package net.namekdev.theconsole.view

import java.awt.Component
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.lang.reflect.Field
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import javafx.concurrent.Worker
import javafx.embed.swing.JFXPanel
import javafx.event.Event
import javafx.scene.Scene
import javafx.scene.control.TextField
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.web.WebView
import javax.swing.JFrame
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextManager
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsolePromptInput
import net.namekdev.theconsole.view.components.ConsoleTab
import net.namekdev.theconsole.view.components.ConsoleView
import org.junit.After
import org.junit.Assume
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentCaptor

import static org.junit.Assert.*
import static org.mockito.ArgumentMatchers.*
import static org.mockito.Mockito.*

class ConsoleFocusFxTest {
	@Rule
	public val TemporaryFolder tempFolder = new TemporaryFolder()

	var UndecoratedUtilityWindow activeWindow
	var ConsoleAppWindowController activeController

	@BeforeClass
	def static void initJavaFxToolkit() {
		new JFXPanel()
		Platform.implicitExit = false
	}

	@After
	def void tearDown() {
		if (activeController !== null) {
			activeController.dispose()
			activeController = null
		}
		if (activeWindow !== null) {
			val windowToDispose = activeWindow
			activeWindow = null
			runOnEdt [ windowToDispose.dispose() ]
		}
	}

	@Test
	def void focusesPromptInputWhenLaunchedVisible() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val mockRobot = mock(Robot)
		val consoleView = runOnFxThread [
			val view = new ConsoleView()
			val scene = new Scene(view)
			val window = new UndecoratedUtilityWindow(scene)
			val controller = new ConsoleAppWindowController(window, window.fxContainer, [ view.focusInput() ], mockRobot)
			activeWindow = window
			activeController = controller

			view.init(createStubContextManager(), null)
			view.createTab()
			controller.setOpacity(0.85f)
			controller.visible = true
			return view
		]

		val tab = runOnFxThread [ consoleView.tabPane.tabs.get(0) as ConsoleTab ]
		val prompt = getPrivateField(tab, "promptInput") as TextField
		val webView = getPrivateField(tab, "webView") as WebView

		waitUntilFocused(activeWindow, prompt)

		// Verify startup WebView load and log output do not steal focus from the prompt input
		waitForWebViewLoaded(webView)
		runVoidOnFxThread [ tab.consoleOutput.addTextEntry("startup output") ]
		flushFxThread()

		assertTrue("Host window should be focused", runOnEdt [ activeWindow.isFocused ])
		assertTrue("JFXPanel should hold AWT focus", runOnEdt [ activeWindow.fxContainer.isFocusOwner ])
		assertTrue("Embedded JavaFX window should be focused", runOnFxThread [ prompt.scene.window.isFocused ])
		assertSame("Scene focusOwner should be promptInput", prompt, runOnFxThread [ prompt.scene.focusOwner ])
		assertTrue("promptInput should remain focused after WebView loads", runOnFxThread [ prompt.isFocused ])

		// Wait past the fallback window and verify Robot was NOT needed when window focused normally
		Thread.sleep(100)
		flushEdt()
		verify(mockRobot, never()).mousePress(anyInt())
		verify(mockRobot, never()).mouseRelease(anyInt())
	}

	@Test
	def void focusesPromptInputWhenLaunchedHiddenThenOpened() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val mockRobot = mock(Robot)
		val consoleView = runOnFxThread [
			val view = new ConsoleView()
			val scene = new Scene(view)
			val window = new UndecoratedUtilityWindow(scene)
			val controller = new ConsoleAppWindowController(window, window.fxContainer, [ view.focusInput() ], mockRobot)
			activeWindow = window
			activeController = controller

			view.init(createStubContextManager(), null)
			view.createTab()
			controller.setOpacity(0.85f)
			controller.visible = false
			return view
		]

		flushEdt()
		flushFxThread()

		val tab = runOnFxThread [ consoleView.tabPane.tabs.get(0) as ConsoleTab ]
		val prompt = getPrivateField(tab, "promptInput") as TextField

		assertFalse("Window should start hidden", runOnEdt [ activeWindow.isVisible ])
		assertFalse("promptInput should not be focused while hidden", runOnFxThread [ prompt.isFocused ])

		activeController.visible = true
		waitUntilFocused(activeWindow, prompt)

		assertTrue("JFXPanel should hold AWT focus after opening", runOnEdt [ activeWindow.fxContainer.isFocusOwner ])
		assertTrue("promptInput should be focused after opening", runOnFxThread [ prompt.isFocused ])
	}

	@Test
	def void refocusesActiveTabPromptInputWhenReopenedAfterFocusMovedAway() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val mockRobot = mock(Robot)
		val consoleView = runOnFxThread [
			val view = new ConsoleView()
			val scene = new Scene(view)
			val window = new UndecoratedUtilityWindow(scene)
			val controller = new ConsoleAppWindowController(window, window.fxContainer, [ view.focusInput() ], mockRobot)
			activeWindow = window
			activeController = controller

			view.init(createStubContextManager(), null)
			view.createTab()
			val tab2 = view.createTab()
			view.tabPane.selectionModel.select(tab2)
			controller.visible = true
			return view
		]

		val tab1 = runOnFxThread [ consoleView.tabPane.tabs.get(0) as ConsoleTab ]
		val tab2 = runOnFxThread [ consoleView.tabPane.tabs.get(1) as ConsoleTab ]
		val prompt1 = getPrivateField(tab1, "promptInput") as TextField
		val prompt2 = getPrivateField(tab2, "promptInput") as TextField

		waitUntilFocused(activeWindow, prompt2)

		// Move focus away from promptInput onto TabPane, then hide and reopen
		runVoidOnFxThread [ consoleView.tabPane.requestFocus() ]
		flushFxThread()
		assertFalse("prompt2 should lose focus when TabPane is focused", runOnFxThread [ prompt2.isFocused ])

		activeController.visible = false
		waitUntil(2000, [ !runOnEdt [ activeWindow.isVisible ] ])

		activeController.visible = true
		waitUntilFocused(activeWindow, prompt2)

		assertTrue("Active tab promptInput should be focused after reopen", runOnFxThread [ prompt2.isFocused ])
		assertFalse("Inactive tab promptInput should not be focused", runOnFxThread [ prompt1.isFocused ])

		// Simulate second-instance app.show() while window is already visible with focus on TabPane
		runVoidOnFxThread [ consoleView.tabPane.requestFocus() ]
		flushFxThread()
		assertFalse(runOnFxThread [ prompt2.isFocused ])

		activeController.visible = true
		waitUntilFocused(activeWindow, prompt2)
	}

	@Test
	def void defersFocusUntilTabContentAttachesToScene() {
		val consoleView = runOnFxThread [
			val view = new ConsoleView()
			new Scene(view, 800, 400)
			view.init(createStubContextManager(), null)
			view.createTab()
			return view
		]

		val tab = runOnFxThread [ consoleView.tabPane.tabs.get(0) as ConsoleTab ]
		val prompt = getPrivateField(tab, "promptInput") as TextField

		// Call focusInput before CSS/layout creates TabPaneSkin and attaches tab content
		val attachedBeforeLayout = runOnFxThread [
			val hadScene = prompt.scene !== null
			consoleView.focusInput()
			return hadScene
		]
		assertFalse("promptInput should not yet be attached to scene before CSS/layout", attachedBeforeLayout)

		// Trigger CSS/layout so TabPaneSkin attaches the tab content
		runVoidOnFxThread [
			consoleView.applyCss()
			consoleView.layout()
		]
		waitUntil(2000, [ runOnFxThread [ prompt.scene !== null && prompt.scene.focusOwner === prompt ] ])
	}

	@Test
	def void usesWindowsRobotFallbackOnlyWhenWindowRemainsUnfocused() {
		val mockWindow = mock(JFrame)
		val mockFxContainer = mock(Component)
		val mockRobot = mock(Robot)
		val focusCallbackCount = new AtomicInteger(0)

		when(mockWindow.isVisible).thenReturn(true)
		when(mockWindow.isFocused).thenReturn(false)
		when(mockWindow.x).thenReturn(100)
		when(mockWindow.y).thenReturn(50)
		when(mockWindow.width).thenReturn(800)
		when(mockWindow.height).thenReturn(400)

		val controller = new ConsoleAppWindowController(mockWindow, mockFxContainer, [ focusCallbackCount.incrementAndGet() ], mockRobot)
		activeController = controller

		controller.visible = true
		flushEdt()

		// Must focus fxContainer, never JFrame directly
		verify(mockWindow, never()).requestFocus()
		verify(mockWindow).toFront()
		verify(mockFxContainer, atLeastOnce()).requestFocus()
		assertTrue("onFocusInput callback should be invoked", focusCallbackCount.get >= 1)

		// Wait for fallback timer to fire while mockWindow remains unfocused
		waitUntil(2000, [
			try {
				verify(mockRobot, times(1)).mousePress(InputEvent.BUTTON1_DOWN_MASK)
				verify(mockRobot, times(1)).mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
				return true
			}
			catch (AssertionError e) {
				return false
			}
		])
	}

	@Test
	def void cancelsWindowsRobotFallbackWhenWindowGainsFocusOrHides() {
		val mockWindow = mock(JFrame)
		val mockFxContainer = mock(Component)
		val mockRobot = mock(Robot)
		val focusCallbackCount = new AtomicInteger(0)

		when(mockWindow.isVisible).thenReturn(true)
		when(mockWindow.isFocused).thenReturn(false)
		when(mockWindow.width).thenReturn(800)
		when(mockWindow.height).thenReturn(400)

		val listenerCaptor = ArgumentCaptor.forClass(WindowFocusListener)
		val controller = new ConsoleAppWindowController(mockWindow, mockFxContainer, [ focusCallbackCount.incrementAndGet() ], mockRobot)
		activeController = controller
		verify(mockWindow).addWindowFocusListener(listenerCaptor.capture())

		// Case 1: Window gains focus before fallback timer fires
		controller.visible = true
		runOnEdt [
			when(mockWindow.isFocused).thenReturn(true)
			listenerCaptor.value.windowGainedFocus(new WindowEvent(mockWindow, WindowEvent.WINDOW_GAINED_FOCUS))
		]

		Thread.sleep(100)
		flushEdt()
		verify(mockRobot, never()).mousePress(anyInt())
		verify(mockFxContainer, atLeastOnce()).requestFocusInWindow()

		// Case 2: Window hides before fallback timer fires
		when(mockWindow.isFocused).thenReturn(false)
		controller.visible = true
		controller.visible = false
		Thread.sleep(100)
		flushEdt()
		verify(mockRobot, never()).mousePress(anyInt())
	}

	@Test
	def void tabKeyTriggersCompletionOnceAndKeepsPromptInputFocused() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val completionCalls = new AtomicInteger(0)
		val db = new Database()
		db.load(tempFolder.newFile("tab-test.db").absolutePath)
		val commandManager = new CommandManager(db)
		commandManager.put("help", mock(ICommand))
		commandManager.put("history", mock(ICommand))

		val contextManager = new IConsoleContextManager {
			override createContext(IConsolePromptInput input, IConsoleOutput output) {
				val ctx = mock(IConsoleContext)
				when(ctx.input).thenReturn(input)
				when(ctx.output).thenReturn(output)
				val cls = new CommandLineService(ctx, commandManager)
				val delegate = cls.handler
				cls.handler = new ICommandLineHandler {
					override init(IConsoleContext c, ICommandLineUtils utils) {
						delegate.init(c, utils)
					}
					override getName() { delegate.name }
					override handleCompletion() {
						completionCalls.incrementAndGet()
						delegate.handleCompletion()
					}
					override handleExecution(String in, ICommandLineUtils utils, IConsoleContext c) {
						delegate.handleExecution(in, utils, c)
					}
					override dispose() { delegate.dispose() }
				}
				return ctx
			}
			override destroyContext(IConsoleContext context) {}
			override setCurrentTabByContext(IConsoleContext context) {}
			override getContextForCurrentTab() { return null }
			override getContexts() { return Collections.emptyList() }
			override getGeneralLogs() { return new AppLogs() }
			override registerContextListener(ConsoleContextListener listener) {}
		}

		val mockRobot = mock(Robot)
		val consoleView = runOnFxThread [
			val view = new ConsoleView()
			val scene = new Scene(view)
			val window = new UndecoratedUtilityWindow(scene)
			val controller = new ConsoleAppWindowController(window, window.fxContainer, [ view.focusInput() ], mockRobot)
			activeWindow = window
			activeController = controller

			view.init(contextManager, null)
			view.createTab()
			view.createTab()
			controller.visible = true
			return view
		]

		val tab = runOnFxThread [ consoleView.tabPane.tabs.get(0) as ConsoleTab ]
		val prompt = getPrivateField(tab, "promptInput") as TextField
		val webView = getPrivateField(tab, "webView") as WebView

		waitUntilFocused(activeWindow, prompt)
		waitForWebViewLoaded(webView)

		// 1) JavaFX TAB key completes unique command and keeps prompt focused
		runVoidOnFxThread [
			prompt.text = "he"
			prompt.positionCaret(2)
			fireTabSequence(prompt, false, false)
		]
		flushFxThread()
		flushFxThread()

		assertEquals("TAB should trigger completion exactly once", 1, completionCalls.get)
		assertEquals("TAB should auto-complete command with trailing space", "help ", runOnFxThread [ prompt.text ])
		assertEquals("Caret should move to end of completed command", 5, runOnFxThread [ prompt.caretPosition ])
		assertSame("Scene focusOwner should remain promptInput after TAB", prompt, runOnFxThread [ prompt.scene.focusOwner ])
		assertTrue("promptInput should remain focused after TAB", runOnFxThread [ prompt.isFocused ])

		// 2) Pressing TAB via AWT/Swing JFXPanel also auto-completes and keeps focus
		runVoidOnFxThread [
			prompt.text = "hi"
			prompt.positionCaret(2)
		]
		flushFxThread()
		runOnEdt [
			val now = System.currentTimeMillis()
			val kfm = KeyboardFocusManager.currentKeyboardFocusManager
			kfm.dispatchKeyEvent(new java.awt.event.KeyEvent(activeWindow.fxContainer, java.awt.event.KeyEvent.KEY_PRESSED, now, 0, java.awt.event.KeyEvent.VK_TAB, '\t'))
			kfm.dispatchKeyEvent(new java.awt.event.KeyEvent(activeWindow.fxContainer, java.awt.event.KeyEvent.KEY_TYPED, now, 0, java.awt.event.KeyEvent.VK_UNDEFINED, '\t'))
			kfm.dispatchKeyEvent(new java.awt.event.KeyEvent(activeWindow.fxContainer, java.awt.event.KeyEvent.KEY_RELEASED, now, 0, java.awt.event.KeyEvent.VK_TAB, '\t'))
		]
		waitUntil(2000, [ completionCalls.get == 2 && "history ".equals(runOnFxThread [ prompt.text ]) ])
		flushFxThread()

		assertEquals("AWT TAB should trigger completion exactly once", 2, completionCalls.get)
		assertTrue("JFXPanel should retain AWT focus after TAB", runOnEdt [ activeWindow.fxContainer.isFocusOwner ])
		assertSame("Scene focusOwner should remain promptInput after AWT TAB", prompt, runOnFxThread [ prompt.scene.focusOwner ])
		assertTrue("promptInput should remain focused after AWT TAB", runOnFxThread [ prompt.isFocused ])

		// 3) Consecutive TAB on ambiguous prefix ("h") keeps prompt focused while displaying options
		runVoidOnFxThread [
			prompt.text = "h"
			prompt.positionCaret(1)
			fireTabSequence(prompt, false, false)
		]
		flushFxThread()
		flushFxThread()

		assertEquals(3, completionCalls.get)
		assertSame("Scene focusOwner should remain promptInput when showing completion options", prompt, runOnFxThread [ prompt.scene.focusOwner ])
		assertTrue("promptInput should remain focused when showing completion options", runOnFxThread [ prompt.isFocused ])

		// 4) Shift+TAB keeps prompt focused
		runVoidOnFxThread [
			fireTabSequence(prompt, true, false)
		]
		flushFxThread()
		assertSame("Scene focusOwner should remain promptInput after Shift+TAB", prompt, runOnFxThread [ prompt.scene.focusOwner ])
		assertTrue("promptInput should remain focused after Shift+TAB", runOnFxThread [ prompt.isFocused ])

		// 5) Ctrl+TAB keeps prompt focused and does not trigger completion
		val callsBeforeCtrlTab = completionCalls.get
		runVoidOnFxThread [
			fireTabSequence(prompt, false, true)
		]
		flushFxThread()
		assertEquals("Ctrl+TAB should not trigger auto-completion", callsBeforeCtrlTab, completionCalls.get)
		assertSame("Scene focusOwner should remain promptInput after Ctrl+TAB", prompt, runOnFxThread [ prompt.scene.focusOwner ])
		assertTrue("promptInput should remain focused after Ctrl+TAB", runOnFxThread [ prompt.isFocused ])
	}

	@Test
	def void tabKeyKeepsPromptInputFocusedEvenWithoutKeyPressHandler() {
		val consoleView = runOnFxThread [
			val view = new ConsoleView()
			new Scene(view, 800, 400)
			view.init(createStubContextManager(), null)
			view.createTab()
			view.applyCss()
			view.layout()
			return view
		]

		val tab = runOnFxThread [ consoleView.tabPane.tabs.get(0) as ConsoleTab ]
		val prompt = getPrivateField(tab, "promptInput") as TextField

		runVoidOnFxThread [
			prompt.requestFocus()
		]
		flushFxThread()
		assertSame(prompt, runOnFxThread [ prompt.scene.focusOwner ])

		runVoidOnFxThread [
			fireTabSequence(prompt, false, false)
		]
		flushFxThread()

		assertSame("Scene focusOwner should remain promptInput even without keyPressHandler", prompt, runOnFxThread [ prompt.scene.focusOwner ])
	}

	def private static void fireTabSequence(TextField prompt, boolean shift, boolean ctrl) {
		Event.fireEvent(prompt, new KeyEvent(prompt, prompt, KeyEvent.KEY_PRESSED, "", "\t", KeyCode.TAB, shift, ctrl, false, false))
		Event.fireEvent(prompt, new KeyEvent(prompt, prompt, KeyEvent.KEY_TYPED, "\t", "", KeyCode.UNDEFINED, shift, ctrl, false, false))
		Event.fireEvent(prompt, new KeyEvent(prompt, prompt, KeyEvent.KEY_RELEASED, "", "\t", KeyCode.TAB, shift, ctrl, false, false))
	}

	def private static void waitUntilFocused(UndecoratedUtilityWindow window, TextField prompt) {
		waitUntil(3000, [
			val awtOk = runOnEdt [ window.isVisible && window.isFocused && window.fxContainer.isFocusOwner ]
			val fxOk = runOnFxThread [
				prompt.scene !== null
					&& prompt.scene.window !== null
					&& prompt.scene.window.isFocused
					&& prompt.scene.focusOwner === prompt
					&& prompt.isFocused
			]
			return awtOk && fxOk
		])
	}

	def private static void waitUntil(long timeoutMs, Callable<Boolean> condition) {
		val deadline = System.currentTimeMillis() + timeoutMs
		while (System.currentTimeMillis() < deadline) {
			if (condition.call()) {
				return
			}
			Thread.sleep(20)
		}
		assertTrue("Timed out after " + timeoutMs + "ms waiting for condition", condition.call())
	}

	def private static IConsoleContextManager createStubContextManager() {
		return new IConsoleContextManager {
			override createContext(IConsolePromptInput input, IConsoleOutput output) {
				return mock(IConsoleContext)
			}
			override destroyContext(IConsoleContext context) {}
			override setCurrentTabByContext(IConsoleContext context) {}
			override getContextForCurrentTab() { return null }
			override getContexts() { return Collections.emptyList() }
			override getGeneralLogs() { return new AppLogs() }
			override registerContextListener(ConsoleContextListener listener) {}
		}
	}

	def private static Object getPrivateField(Object target, String fieldName) {
		val Field field = target.class.getDeclaredField(fieldName)
		field.accessible = true
		return field.get(target)
	}

	def private static void waitForWebViewLoaded(WebView webView) {
		val latch = new CountDownLatch(1)
		Platform.runLater [
			val worker = webView.engine.loadWorker
			if (worker.state == Worker.State.SUCCEEDED) {
				latch.countDown()
			}
			else {
				worker.stateProperty.addListener [ ov, oldState, newState |
					if (newState == Worker.State.SUCCEEDED) {
						latch.countDown()
					}
				]
			}
		]
		assertTrue("Timed out waiting for WebView to load", latch.await(10, TimeUnit.SECONDS))
		flushFxThread()
	}

	def private static void flushEdt() {
		runOnEdt []
	}

	def private static void runOnEdt(Runnable action) {
		runOnEdt [
			action.run()
			return null
		]
	}

	def private static <T> T runOnEdt(Callable<T> action) {
		val latch = new CountDownLatch(1)
		val result = new AtomicReference<T>()
		val error = new AtomicReference<Throwable>()

		EventQueue.invokeLater [
			try {
				result.set(action.call())
			}
			catch (Throwable t) {
				error.set(t)
			}
			finally {
				latch.countDown()
			}
		]

		assertTrue("Timed out waiting for EDT", latch.await(10, TimeUnit.SECONDS))
		if (error.get !== null) {
			throw new AssertionError("Exception on EDT", error.get)
		}
		return result.get
	}

	def private static void flushFxThread() {
		runVoidOnFxThread []
	}

	def private static void runVoidOnFxThread(Runnable action) {
		runOnFxThread [
			action.run()
			return null
		]
	}

	def private static <T> T runOnFxThread(Callable<T> action) {
		val latch = new CountDownLatch(1)
		val result = new AtomicReference<T>()
		val error = new AtomicReference<Throwable>()

		Platform.runLater [
			try {
				result.set(action.call())
			}
			catch (Throwable t) {
				error.set(t)
			}
			finally {
				latch.countDown()
			}
		]

		assertTrue("Timed out waiting for FX thread", latch.await(10, TimeUnit.SECONDS))
		if (error.get !== null) {
			throw new AssertionError("Exception on FX thread", error.get)
		}
		return result.get
	}
}
