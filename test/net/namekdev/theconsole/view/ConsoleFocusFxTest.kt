package net.namekdev.theconsole.view

import java.awt.Component
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javafx.event.Event
import javafx.scene.Scene
import javafx.scene.control.TextField
import javafx.scene.input.Clipboard
import javafx.scene.input.ClipboardContent
import javafx.scene.input.DragEvent
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.TransferMode
import javafx.scene.web.WebView
import javax.swing.JFrame
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.FxTestSupport.createStubContextManager
import net.namekdev.theconsole.testutil.FxTestSupport.flushFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.getPrivateField
import net.namekdev.theconsole.testutil.FxTestSupport.runOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.runVoidOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.waitForWebViewLoaded
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.components.ConsoleTab
import net.namekdev.theconsole.view.components.ConsoleView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class ConsoleFocusFxTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	private var activeWindow: UndecoratedUtilityWindow? = null
	private var activeController: ConsoleAppWindowController? = null

	@After
	fun tearDown() {
		activeController?.let {
			it.dispose()
			activeController = null
		}
		activeWindow?.let { windowToDispose ->
			activeWindow = null
			runVoidOnEdt { windowToDispose.dispose() }
		}
	}

	@Test
	fun focusesPromptInputWhenLaunchedVisible() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val mockRobot = mock(Robot::class.java)
		val consoleView = runOnFxThread {
			val view = ConsoleView()
			val scene = Scene(view)
			val window = UndecoratedUtilityWindow(scene)
			val controller = ConsoleAppWindowController(window, window.fxContainer, { view.focusInput() }, mockRobot)
			activeWindow = window
			activeController = controller

			view.init(createStubContextManager(), null)
			view.createTab()
			controller.opacity = 0.85f
			controller.isVisible = true
			view
		}

		val window = activeWindow!!
		val tab = runOnFxThread { consoleView.tabPane.tabs[0] as ConsoleTab }
		val prompt = getPrivateField(tab, "promptInput") as TextField
		val webView = getPrivateField(tab, "webView") as WebView

		waitUntilFocused(window, prompt)

		// Verify startup WebView load and log output do not steal focus from the prompt input
		waitForWebViewLoaded(webView)
		runVoidOnFxThread { tab.consoleOutput.addTextEntry("startup output") }
		flushFxThread()

		assertTrue("Host window should be focused", runOnEdt { window.isFocused })
		assertTrue("JFXPanel should hold AWT focus", runOnEdt { window.fxContainer.isFocusOwner })
		assertTrue("Embedded JavaFX window should be focused", runOnFxThread { prompt.scene.window.isFocused })
		assertSame("Scene focusOwner should be promptInput", prompt, runOnFxThread { prompt.scene.focusOwner })
		assertTrue("promptInput should remain focused after WebView loads", runOnFxThread { prompt.isFocused })

		// Wait past the fallback window and verify Robot was NOT needed when window focused normally
		Thread.sleep(100)
		flushEdt()
		verify(mockRobot, never()).mousePress(anyInt())
		verify(mockRobot, never()).mouseRelease(anyInt())
	}

	@Test
	fun focusesPromptInputWhenLaunchedHiddenThenOpened() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val mockRobot = mock(Robot::class.java)
		val consoleView = runOnFxThread {
			val view = ConsoleView()
			val scene = Scene(view)
			val window = UndecoratedUtilityWindow(scene)
			val controller = ConsoleAppWindowController(window, window.fxContainer, { view.focusInput() }, mockRobot)
			activeWindow = window
			activeController = controller

			view.init(createStubContextManager(), null)
			view.createTab()
			controller.opacity = 0.85f
			controller.isVisible = false
			view
		}

		flushEdt()
		flushFxThread()

		val window = activeWindow!!
		val controller = activeController!!
		val tab = runOnFxThread { consoleView.tabPane.tabs[0] as ConsoleTab }
		val prompt = getPrivateField(tab, "promptInput") as TextField

		assertFalse("Window should start hidden", runOnEdt { window.isVisible })
		assertFalse("promptInput should not be focused while hidden", runOnFxThread { prompt.isFocused })

		controller.isVisible = true
		waitUntilFocused(window, prompt)

		assertTrue("JFXPanel should hold AWT focus after opening", runOnEdt { window.fxContainer.isFocusOwner })
		assertTrue("promptInput should be focused after opening", runOnFxThread { prompt.isFocused })
	}

	@Test
	fun refocusesActiveTabPromptInputWhenReopenedAfterFocusMovedAway() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val mockRobot = mock(Robot::class.java)
		val consoleView = runOnFxThread {
			val view = ConsoleView()
			val scene = Scene(view)
			val window = UndecoratedUtilityWindow(scene)
			val controller = ConsoleAppWindowController(window, window.fxContainer, { view.focusInput() }, mockRobot)
			activeWindow = window
			activeController = controller

			view.init(createStubContextManager(), null)
			view.createTab()
			val tab2 = view.createTab()
			view.tabPane.selectionModel.select(tab2)
			controller.isVisible = true
			view
		}

		val window = activeWindow!!
		val controller = activeController!!
		val tab1 = runOnFxThread { consoleView.tabPane.tabs[0] as ConsoleTab }
		val tab2 = runOnFxThread { consoleView.tabPane.tabs[1] as ConsoleTab }
		val prompt1 = getPrivateField(tab1, "promptInput") as TextField
		val prompt2 = getPrivateField(tab2, "promptInput") as TextField

		waitUntilFocused(window, prompt2)

		// Move focus away from promptInput onto TabPane, then hide and reopen
		runVoidOnFxThread { consoleView.tabPane.requestFocus() }
		flushFxThread()
		assertFalse("prompt2 should lose focus when TabPane is focused", runOnFxThread { prompt2.isFocused })

		controller.isVisible = false
		waitUntil(2000) { !runOnEdt { window.isVisible } }

		controller.isVisible = true
		waitUntilFocused(window, prompt2)

		assertTrue("Active tab promptInput should be focused after reopen", runOnFxThread { prompt2.isFocused })
		assertFalse("Inactive tab promptInput should not be focused", runOnFxThread { prompt1.isFocused })

		// Simulate second-instance app.show() while window is already visible with focus on TabPane
		runVoidOnFxThread { consoleView.tabPane.requestFocus() }
		flushFxThread()
		assertFalse(runOnFxThread { prompt2.isFocused })

		controller.isVisible = true
		waitUntilFocused(window, prompt2)
	}

	@Test
	fun defersFocusUntilTabContentAttachesToScene() {
		val consoleView = runOnFxThread {
			val view = ConsoleView()
			Scene(view, 800.0, 400.0)
			view.init(createStubContextManager(), null)
			view.createTab()
			view
		}

		val tab = runOnFxThread { consoleView.tabPane.tabs[0] as ConsoleTab }
		val prompt = getPrivateField(tab, "promptInput") as TextField

		// Call focusInput before CSS/layout creates TabPaneSkin and attaches tab content
		val attachedBeforeLayout = runOnFxThread {
			val hadScene = prompt.scene != null
			consoleView.focusInput()
			hadScene
		}
		assertFalse("promptInput should not yet be attached to scene before CSS/layout", attachedBeforeLayout)

		// Trigger CSS/layout so TabPaneSkin attaches the tab content
		runVoidOnFxThread {
			consoleView.applyCss()
			consoleView.layout()
		}
		waitUntil(2000) { runOnFxThread { prompt.scene != null && prompt.scene.focusOwner === prompt } }
	}

	@Test
	fun usesWindowsRobotFallbackOnlyWhenWindowRemainsUnfocused() {
		val mockWindow = mock(JFrame::class.java)
		val mockFxContainer = mock(Component::class.java)
		val mockRobot = mock(Robot::class.java)
		val focusCallbackCount = AtomicInteger(0)

		`when`(mockWindow.isVisible).thenReturn(true)
		`when`(mockWindow.isFocused).thenReturn(false)
		`when`(mockWindow.x).thenReturn(100)
		`when`(mockWindow.y).thenReturn(50)
		`when`(mockWindow.width).thenReturn(800)
		`when`(mockWindow.height).thenReturn(400)

		val controller = ConsoleAppWindowController(mockWindow, mockFxContainer, { focusCallbackCount.incrementAndGet() }, mockRobot)
		activeController = controller

		controller.isVisible = true
		flushEdt()

		// Must focus fxContainer, never JFrame directly
		verify(mockWindow, never()).requestFocus()
		verify(mockWindow).toFront()
		verify(mockFxContainer, atLeastOnce()).requestFocus()
		assertTrue("onFocusInput callback should be invoked", focusCallbackCount.get() >= 1)

		// Wait for fallback timer to fire while mockWindow remains unfocused
		waitUntil(2000) {
			try {
				verify(mockRobot, times(1)).mousePress(InputEvent.BUTTON1_DOWN_MASK)
				verify(mockRobot, times(1)).mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
				true
			} catch (_: AssertionError) {
				false
			}
		}
	}

	@Test
	fun cancelsWindowsRobotFallbackWhenWindowGainsFocusOrHides() {
		val mockWindow = mock(JFrame::class.java)
		val mockFxContainer = mock(Component::class.java)
		val mockRobot = mock(Robot::class.java)
		val focusCallbackCount = AtomicInteger(0)

		`when`(mockWindow.isVisible).thenReturn(true)
		`when`(mockWindow.isFocused).thenReturn(false)
		`when`(mockWindow.width).thenReturn(800)
		`when`(mockWindow.height).thenReturn(400)

		val listenerCaptor = ArgumentCaptor.forClass(WindowFocusListener::class.java)
		val controller = ConsoleAppWindowController(mockWindow, mockFxContainer, { focusCallbackCount.incrementAndGet() }, mockRobot)
		activeController = controller
		verify(mockWindow).addWindowFocusListener(listenerCaptor.capture())

		// Case 1: Window gains focus before fallback timer fires
		controller.isVisible = true
		runVoidOnEdt {
			`when`(mockWindow.isFocused).thenReturn(true)
			listenerCaptor.value.windowGainedFocus(WindowEvent(mockWindow, WindowEvent.WINDOW_GAINED_FOCUS))
		}

		Thread.sleep(100)
		flushEdt()
		verify(mockRobot, never()).mousePress(anyInt())
		verify(mockFxContainer, atLeastOnce()).requestFocusInWindow()

		// Case 2: Window hides before fallback timer fires
		`when`(mockWindow.isFocused).thenReturn(false)
		controller.isVisible = true
		controller.isVisible = false
		Thread.sleep(100)
		flushEdt()
		verify(mockRobot, never()).mousePress(anyInt())
	}

	@Test
	fun tabKeyTriggersCompletionOnceAndKeepsPromptInputFocused() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val completionCalls = AtomicInteger(0)
		val db = Database()
		db.load(tempFolder.newFile("tab-test.db").absolutePath)
		val commandManager = CommandManager(db)
		commandManager.put("help", mock(ICommand::class.java))
		commandManager.put("history", mock(ICommand::class.java))

		val createdServices = ArrayList<CommandLineService>()
		val contextManager = createStubContextManager(onCreate = { input, output ->
			val ctx = mock(IConsoleContext::class.java)
			`when`(ctx.input).thenReturn(input)
			`when`(ctx.output).thenReturn(output)
			val cls = CommandLineService(ctx, commandManager)
			createdServices.add(cls)
			val delegate = cls.handler
			cls.handler = object : ICommandLineHandler {
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) = delegate.init(context, utils)
				override val name: String get() = delegate.name
				override fun handleCompletion() {
					completionCalls.incrementAndGet()
					delegate.handleCompletion()
				}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean =
					delegate.handleExecution(input, utils, context)
				override fun dispose() = delegate.dispose()
			}
			ctx
		})

		val mockRobot = mock(Robot::class.java)
		val consoleView = runOnFxThread {
			val view = ConsoleView()
			val scene = Scene(view)
			val window = UndecoratedUtilityWindow(scene)
			val controller = ConsoleAppWindowController(window, window.fxContainer, { view.focusInput() }, mockRobot)
			activeWindow = window
			activeController = controller

			view.init(contextManager, null)
			view.createTab()
			view.createTab()
			controller.isVisible = true
			view
		}

		val window = activeWindow!!
		val tab = runOnFxThread { consoleView.tabPane.tabs[0] as ConsoleTab }
		val prompt = getPrivateField(tab, "promptInput") as TextField
		val webView = getPrivateField(tab, "webView") as WebView

		waitUntilFocused(window, prompt)
		waitForWebViewLoaded(webView)

		try {
			// 1) JavaFX TAB key completes unique command and keeps prompt focused
			runVoidOnFxThread {
				prompt.text = "he"
				prompt.positionCaret(2)
				fireTabSequence(prompt, shift = false, ctrl = false)
			}
			waitUntil(2000) { completionCalls.get() == 1 && "help " == runOnFxThread { prompt.text } }
			flushFxThread()

			assertEquals("TAB should trigger completion exactly once", 1, completionCalls.get())
			assertEquals("TAB should auto-complete command with trailing space", "help ", runOnFxThread { prompt.text })
			assertEquals("Caret should move to end of completed command", 5, runOnFxThread { prompt.caretPosition })
			assertSame("Scene focusOwner should remain promptInput after TAB", prompt, runOnFxThread { prompt.scene.focusOwner })
			assertTrue("promptInput should remain focused after TAB", runOnFxThread { prompt.isFocused })

			// 2) Pressing TAB via AWT/Swing JFXPanel also auto-completes and keeps focus
			runVoidOnFxThread {
				prompt.text = "hi"
				prompt.positionCaret(2)
			}
			flushFxThread()
			runVoidOnEdt {
				val now = System.currentTimeMillis()
				val kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager()
				kfm.dispatchKeyEvent(java.awt.event.KeyEvent(window.fxContainer, java.awt.event.KeyEvent.KEY_PRESSED, now, 0, java.awt.event.KeyEvent.VK_TAB, '\t'))
				kfm.dispatchKeyEvent(java.awt.event.KeyEvent(window.fxContainer, java.awt.event.KeyEvent.KEY_TYPED, now, 0, java.awt.event.KeyEvent.VK_UNDEFINED, '\t'))
				kfm.dispatchKeyEvent(java.awt.event.KeyEvent(window.fxContainer, java.awt.event.KeyEvent.KEY_RELEASED, now, 0, java.awt.event.KeyEvent.VK_TAB, '\t'))
			}
			waitUntil(2000) { completionCalls.get() == 2 && "history " == runOnFxThread { prompt.text } }
			flushFxThread()

			assertEquals("AWT TAB should trigger completion exactly once", 2, completionCalls.get())
			assertTrue("JFXPanel should retain AWT focus after TAB", runOnEdt { window.fxContainer.isFocusOwner })
			assertSame("Scene focusOwner should remain promptInput after AWT TAB", prompt, runOnFxThread { prompt.scene.focusOwner })
			assertTrue("promptInput should remain focused after AWT TAB", runOnFxThread { prompt.isFocused })

			// 3) Consecutive TAB on ambiguous prefix ("h") keeps prompt focused while displaying options
			runVoidOnFxThread {
				prompt.text = "h"
				prompt.positionCaret(1)
				fireTabSequence(prompt, shift = false, ctrl = false)
			}
			waitUntil(2000) { completionCalls.get() == 3 }
			flushFxThread()

			assertEquals(3, completionCalls.get())
			assertSame("Scene focusOwner should remain promptInput when showing completion options", prompt, runOnFxThread { prompt.scene.focusOwner })
			assertTrue("promptInput should remain focused when showing completion options", runOnFxThread { prompt.isFocused })

			// 4) Shift+TAB keeps prompt focused
			runVoidOnFxThread {
				fireTabSequence(prompt, shift = true, ctrl = false)
			}
			waitUntil(2000) { completionCalls.get() == 4 }
			flushFxThread()
			assertSame("Scene focusOwner should remain promptInput after Shift+TAB", prompt, runOnFxThread { prompt.scene.focusOwner })
			assertTrue("promptInput should remain focused after Shift+TAB", runOnFxThread { prompt.isFocused })

			// 5) Ctrl+TAB keeps prompt focused and does not trigger completion
			val callsBeforeCtrlTab = completionCalls.get()
			runVoidOnFxThread {
				fireTabSequence(prompt, shift = false, ctrl = true)
			}
			flushFxThread()
			assertEquals("Ctrl+TAB should not trigger auto-completion", callsBeforeCtrlTab, completionCalls.get())
			assertSame("Scene focusOwner should remain promptInput after Ctrl+TAB", prompt, runOnFxThread { prompt.scene.focusOwner })
			assertTrue("promptInput should remain focused after Ctrl+TAB", runOnFxThread { prompt.isFocused })
		} finally {
			createdServices.forEach { it.dispose() }
		}
	}

	@Test
	fun tabKeyKeepsPromptInputFocusedEvenWithoutKeyPressHandler() {
		val consoleView = runOnFxThread {
			val view = ConsoleView()
			Scene(view, 800.0, 400.0)
			view.init(createStubContextManager(), null)
			view.createTab()
			view.applyCss()
			view.layout()
			view
		}

		val tab = runOnFxThread { consoleView.tabPane.tabs[0] as ConsoleTab }
		val prompt = getPrivateField(tab, "promptInput") as TextField

		runVoidOnFxThread {
			prompt.requestFocus()
		}
		flushFxThread()
		assertSame(prompt, runOnFxThread { prompt.scene.focusOwner })

		runVoidOnFxThread {
			fireTabSequence(prompt, shift = false, ctrl = false)
		}
		flushFxThread()

		assertSame("Scene focusOwner should remain promptInput even without keyPressHandler", prompt, runOnFxThread { prompt.scene.focusOwner })
	}

	@Test
	fun refocusesPromptInputAfterClickingSelectingOrDraggingWebViewScrollbar() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val previousClipboard = runOnFxThread {
			val cb = Clipboard.getSystemClipboard()
			if (cb.hasString()) cb.string else null
		}

		try {
			val mockRobot = mock(Robot::class.java)
			val consoleView = runOnFxThread {
				val view = ConsoleView()
				val scene = Scene(view)
				val window = UndecoratedUtilityWindow(scene)
				val controller = ConsoleAppWindowController(window, window.fxContainer, { view.focusInput() }, mockRobot)
				activeWindow = window
				activeController = controller

				view.init(createStubContextManager(), null)
				view.createTab()
				controller.isVisible = true
				view
			}

			val window = activeWindow!!
			val tab = runOnFxThread { consoleView.tabPane.tabs[0] as ConsoleTab }
			val prompt = getPrivateField(tab, "promptInput") as TextField
			val webView = getPrivateField(tab, "webView") as WebView

			waitUntilFocused(window, prompt)
			waitForWebViewLoaded(webView)

			// Populate enough output lines so WebView has a vertical scrollbar
			runVoidOnFxThread {
				for (i in 0 until 80) {
					tab.consoleOutput.addTextEntry("console output line $i sampleword$i")
				}
				prompt.text = "keep-my-caret"
				prompt.positionCaret(4)
			}
			waitUntil(3000) {
				runOnFxThread {
					val scrollHeight = (webView.engine.executeScript("document.body.scrollHeight") as Number).toDouble()
					val innerHeight = (webView.engine.executeScript("window.innerHeight") as Number).toDouble()
					val scrollY = (webView.engine.executeScript("window.scrollY") as Number).toDouble()
					scrollHeight > innerHeight + 50 && scrollY > 0
				}
			}

			// 1) Clicking plain output returns focus to promptInput and preserves caret
			val outputClickPt = runOnFxThread { webView.localToScene(40.0, 40.0) }
			dispatchAwtMouseClick(window.fxContainer, outputClickPt.x.toInt(), outputClickPt.y.toInt(), 1)
			waitUntilFocused(window, prompt)
			flushFxThread()
			assertEquals("Caret position should be preserved after clicking output", 4, runOnFxThread { prompt.caretPosition })

			// 2) Dragging the WebView vertical scrollbar thumb scrolls output and returns focus to promptInput
			val scrollYBeforeDrag = runOnFxThread { (webView.engine.executeScript("window.scrollY") as Number).toDouble() }
			val scrollbarStart = runOnFxThread { webView.localToScene(webView.width - 8.0, webView.height - 30.0) }
			val scrollbarEndInside = runOnFxThread { webView.localToScene(webView.width - 8.0, 20.0) }
			dispatchAwtMouseDrag(
				window.fxContainer,
				scrollbarStart.x.toInt(), scrollbarStart.y.toInt(),
				scrollbarEndInside.x.toInt(), scrollbarEndInside.y.toInt(),
			)
			waitUntilFocused(window, prompt)
			flushFxThread()
			val scrollYAfterDrag = runOnFxThread { (webView.engine.executeScript("window.scrollY") as Number).toDouble() }
			assertTrue(
				"Dragging scrollbar thumb should scroll output up (before=$scrollYBeforeDrag, after=$scrollYAfterDrag)",
				scrollYAfterDrag < scrollYBeforeDrag,
			)
			assertEquals("Caret position should be preserved after scrollbar drag", 4, runOnFxThread { prompt.caretPosition })

			// 3) Dragging scrollbar and releasing outside WebView bounds still returns focus to promptInput
			val scrollbarStart2 = runOnFxThread { webView.localToScene(webView.width - 8.0, 30.0) }
			val releaseOutside = runOnFxThread { webView.localToScene(webView.width - 200.0, webView.height + 25.0) }
			dispatchAwtMouseDrag(
				window.fxContainer,
				scrollbarStart2.x.toInt(), scrollbarStart2.y.toInt(),
				releaseOutside.x.toInt(), releaseOutside.y.toInt(),
			)
			waitUntilFocused(window, prompt)
			flushFxThread()
			assertTrue("promptInput should remain focused after scrollbar drag released outside WebView", runOnFxThread { prompt.isFocused })

			// 4) Dragging to select text copies to clipboard AND returns focus; selecting the SAME text again ALSO returns focus
			val firstPreRect = runOnFxThread {
				val x1 = (webView.engine.executeScript(
					"""
					(function() {
						var pres = document.querySelectorAll('pre');
						for (var i = 0; i < pres.length; i++) {
							var r = pres[i].getBoundingClientRect();
							if (r.top >= 10 && r.bottom <= window.innerHeight - 10) return r.left + 2;
						}
						return 10;
					})()
					""".trimIndent()
				) as Number).toDouble()
				val y1 = (webView.engine.executeScript(
					"""
					(function() {
						var pres = document.querySelectorAll('pre');
						for (var i = 0; i < pres.length; i++) {
							var r = pres[i].getBoundingClientRect();
							if (r.top >= 10 && r.bottom <= window.innerHeight - 10) return r.top + r.height / 2;
						}
						return 20;
					})()
					""".trimIndent()
				) as Number).toDouble()
				val x2 = x1 + 110.0
				Pair(webView.localToScene(x1, y1), webView.localToScene(x2, y1))
			}
			dispatchAwtMouseDrag(
				window.fxContainer,
				firstPreRect.first.x.toInt(), firstPreRect.first.y.toInt(),
				firstPreRect.second.x.toInt(), firstPreRect.second.y.toInt(),
			)
			waitUntilFocused(window, prompt)
			val copiedText = runOnFxThread { Clipboard.getSystemClipboard().string }
			assertNotNull("Selected output text should be copied to clipboard", copiedText)
			assertTrue("Copied text should come from console output, got: $copiedText", copiedText.contains("console"))

			// Clear selection by clicking output, then select the exact same text again (hits lastCopiedText equality branch)
			dispatchAwtMouseClick(window.fxContainer, outputClickPt.x.toInt(), outputClickPt.y.toInt(), 1)
			waitUntilFocused(window, prompt)
			dispatchAwtMouseDrag(
				window.fxContainer,
				firstPreRect.first.x.toInt(), firstPreRect.first.y.toInt(),
				firstPreRect.second.x.toInt(), firstPreRect.second.y.toInt(),
			)
			waitUntilFocused(window, prompt)
			assertTrue("promptInput should regain focus even when re-selecting identical text", runOnFxThread { prompt.isFocused })

			// 5) Double-clicking a word in output still selects/copies it AND returns focus to promptInput
			val doubleClickPt = runOnFxThread {
				val x = firstPreRect.first.x + 20.0
				val y = firstPreRect.first.y
				Pair(x.toInt(), y.toInt())
			}
			dispatchAwtMouseClick(window.fxContainer, doubleClickPt.first, doubleClickPt.second, 1)
			dispatchAwtMouseClick(window.fxContainer, doubleClickPt.first, doubleClickPt.second, 2)
			waitUntilFocused(window, prompt)
			val doubleClickedSelection = runOnFxThread { webView.engine.executeScript("window.getSelection().toString()") as String }
			assertTrue("Double-click should still select a word in output, got: '$doubleClickedSelection'", doubleClickedSelection.trim().isNotEmpty())

			// 6) Drag-and-drop finishing (DRAG_DONE) on WebView also returns focus to promptInput
			runVoidOnFxThread {
				webView.requestFocus()
			}
			flushFxThread()
			assertSame(webView, runOnFxThread { webView.scene.focusOwner })
			runVoidOnFxThread {
				Event.fireEvent(webView, DragEvent(webView, webView, DragEvent.DRAG_DONE, null, 0.0, 0.0, 0.0, 0.0, TransferMode.COPY, webView, null, null))
			}
			waitUntilFocused(window, prompt)
			assertTrue("promptInput should regain focus after DRAG_DONE on WebView", runOnFxThread { prompt.isFocused })
		} finally {
			runVoidOnFxThread {
				if (previousClipboard != null) {
					val content = ClipboardContent()
					content.putString(previousClipboard)
					Clipboard.getSystemClipboard().setContent(content)
				}
			}
		}
	}

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()

		private fun dispatchAwtMouseClick(target: Component, x: Int, y: Int, clickCount: Int) {
			runVoidOnEdt {
				val now = System.currentTimeMillis()
				val loc = target.locationOnScreen
				target.dispatchEvent(java.awt.event.MouseEvent(
					target, java.awt.event.MouseEvent.MOUSE_PRESSED, now,
					InputEvent.BUTTON1_DOWN_MASK, x, y, loc.x + x, loc.y + y,
					clickCount, false, java.awt.event.MouseEvent.BUTTON1,
				))
				target.dispatchEvent(java.awt.event.MouseEvent(
					target, java.awt.event.MouseEvent.MOUSE_RELEASED, now + 10,
					0, x, y, loc.x + x, loc.y + y,
					clickCount, false, java.awt.event.MouseEvent.BUTTON1,
				))
				target.dispatchEvent(java.awt.event.MouseEvent(
					target, java.awt.event.MouseEvent.MOUSE_CLICKED, now + 10,
					0, x, y, loc.x + x, loc.y + y,
					clickCount, false, java.awt.event.MouseEvent.BUTTON1,
				))
			}
			flushFxThread()
			flushFxThread()
		}

		private fun dispatchAwtMouseDrag(target: Component, x1: Int, y1: Int, x2: Int, y2: Int) {
			runVoidOnEdt {
				val now = System.currentTimeMillis()
				val loc = target.locationOnScreen
				target.dispatchEvent(java.awt.event.MouseEvent(
					target, java.awt.event.MouseEvent.MOUSE_PRESSED, now,
					InputEvent.BUTTON1_DOWN_MASK, x1, y1, loc.x + x1, loc.y + y1,
					1, false, java.awt.event.MouseEvent.BUTTON1,
				))
				val steps = 6
				for (i in 1..steps) {
					val cx = x1 + ((x2 - x1) * i) / steps
					val cy = y1 + ((y2 - y1) * i) / steps
					target.dispatchEvent(java.awt.event.MouseEvent(
						target, java.awt.event.MouseEvent.MOUSE_DRAGGED, now + i * 10L,
						InputEvent.BUTTON1_DOWN_MASK, cx, cy, loc.x + cx, loc.y + cy,
						0, false, java.awt.event.MouseEvent.BUTTON1,
					))
				}
				target.dispatchEvent(java.awt.event.MouseEvent(
					target, java.awt.event.MouseEvent.MOUSE_RELEASED, now + (steps + 1) * 10L,
					0, x2, y2, loc.x + x2, loc.y + y2,
					1, false, java.awt.event.MouseEvent.BUTTON1,
				))
			}
			flushFxThread()
			flushFxThread()
		}

		private fun fireTabSequence(prompt: TextField, shift: Boolean, ctrl: Boolean) {
			Event.fireEvent(prompt, KeyEvent(prompt, prompt, KeyEvent.KEY_PRESSED, "", "\t", KeyCode.TAB, shift, ctrl, false, false))
			Event.fireEvent(prompt, KeyEvent(prompt, prompt, KeyEvent.KEY_TYPED, "\t", "", KeyCode.UNDEFINED, shift, ctrl, false, false))
			Event.fireEvent(prompt, KeyEvent(prompt, prompt, KeyEvent.KEY_RELEASED, "", "\t", KeyCode.TAB, shift, ctrl, false, false))
		}

		private fun waitUntilFocused(window: UndecoratedUtilityWindow, prompt: TextField) {
			waitUntil(3000) {
				val awtOk = runOnEdt { window.isVisible && window.isFocused && window.fxContainer.isFocusOwner }
				val fxOk = runOnFxThread {
					prompt.scene != null &&
						prompt.scene.window != null &&
						prompt.scene.window.isFocused &&
						prompt.scene.focusOwner === prompt &&
						prompt.isFocused
				}
				awtOk && fxOk
			}
		}

		private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
			val deadline = System.currentTimeMillis() + timeoutMs
			while (System.currentTimeMillis() < deadline) {
				if (condition()) {
					return
				}
				Thread.sleep(20)
			}
			assertTrue("Timed out after ${timeoutMs}ms waiting for condition", condition())
		}

		private fun flushEdt() {
			runVoidOnEdt {}
		}

		private fun runVoidOnEdt(action: () -> Unit) {
			runOnEdt {
				action()
				null
			}
		}

		private fun <T> runOnEdt(action: () -> T): T {
			val latch = CountDownLatch(1)
			val result = AtomicReference<T>()
			val error = AtomicReference<Throwable>()

			EventQueue.invokeLater {
				try {
					result.set(action())
				} catch (t: Throwable) {
					error.set(t)
				} finally {
					latch.countDown()
				}
			}

			assertTrue("Timed out waiting for EDT", latch.await(10, TimeUnit.SECONDS))
			error.get()?.let { throw AssertionError("Exception on EDT", it) }
			return result.get()
		}
	}
}
