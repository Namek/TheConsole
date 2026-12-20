package net.namekdev.theconsole.view.components

import java.lang.reflect.Field
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import javafx.concurrent.Worker
import javafx.embed.swing.JFXPanel
import javafx.event.Event
import javafx.scene.Scene
import javafx.scene.control.TextField
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.layout.BorderPane
import javafx.scene.web.WebView
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextManager
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsolePromptInput
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.*
import static org.mockito.Mockito.*

class ConsoleFontSizeFxTest {
	@Rule
	public val TemporaryFolder tempFolder = new TemporaryFolder()

	@BeforeClass
	def static void initJavaFxToolkit() {
		new JFXPanel()
		Platform.implicitExit = false
	}

	@Test
	def void hotkeysUpdatePromptAndWebViewAcrossTabsAndPersist() {
		val settingsFile = tempFolder.newFile("fx-settings.db")
		val db = new Database()
		db.load(settingsFile.absolutePath)

		val view = runOnFxThread [
			val consoleView = new ConsoleView()
			new Scene(consoleView, 800, 400)
			consoleView.init(createStubContextManager(), db.viewSection)
			consoleView.createTab()
			consoleView.applyCss()
			consoleView.layout()
			return consoleView
		]

		val tab1 = runOnFxThread [ view.tabPane.tabs.get(0) as ConsoleTab ]
		val prompt1 = getPrivateField(tab1, "promptInput") as TextField
		val webView1 = getPrivateField(tab1, "webView") as WebView
		val pane1 = getPrivateField(tab1, "pane") as BorderPane

		waitForWebViewLoaded(webView1)
		runOnFxThread [ tab1.consoleOutput.addTextEntry("hello console") ]
		flushFxThread()

		assertEquals("16px", getPreComputedStyle(webView1, "fontSize"))
		val initialPromptHeight = runOnFxThread [
			view.applyCss()
			view.layout()
			return prompt1.height
		]

		// Attach child handlers to verify the EventFilter genuinely consumes font-size hotkeys
		val prompt1ReceivedKey = new AtomicBoolean(false)
		val webView1ReceivedKey = new AtomicBoolean(false)
		runVoidOnFxThread [
			prompt1.addEventHandler(KeyEvent.KEY_PRESSED, [ prompt1ReceivedKey.set(true) ])
			webView1.addEventHandler(KeyEvent.KEY_PRESSED, [ webView1ReceivedKey.set(true) ])
		]

		// Press Ctrl + = while focus/target is promptInput
		runVoidOnFxThread [ Event.fireEvent(prompt1, keyPressed(prompt1, KeyCode.EQUALS, "=", false, true)) ]
		flushFxThread()

		assertEquals(18, view.fontSize)
		assertFalse("Ctrl+= should be consumed before reaching promptInput", prompt1ReceivedKey.get)
		assertEquals("-fx-font-size: 18px;", runOnFxThread [ prompt1.style ])
		assertEquals("18px", getPreComputedStyle(webView1, "fontSize"))

		// Verify normal keys still reach promptInput untouched
		runVoidOnFxThread [ Event.fireEvent(prompt1, keyPressed(prompt1, KeyCode.A, "a", false, false)) ]
		flushFxThread()
		assertTrue("Normal keys should still reach promptInput", prompt1ReceivedKey.get)
		assertEquals(18, view.fontSize)

		// Press Ctrl + = multiple times targeting webView (verifies EventFilter works when WebView has focus)
		for (var i = 0; i < 4; i++) {
			runVoidOnFxThread [ Event.fireEvent(webView1, keyPressed(webView1, KeyCode.EQUALS, "=", false, true)) ]
		}
		flushFxThread()

		assertFalse("Ctrl+= on WebView should be consumed", webView1ReceivedKey.get)
		assertEquals(26, view.fontSize)
		assertEquals("26px", getPreComputedStyle(webView1, "fontSize"))
		val lineHeightAt26 = parsePx(getPreComputedStyle(webView1, "lineHeight"))
		assertTrue("Line height should scale with font size (was " + lineHeightAt26 + ")", lineHeightAt26 >= 28.0)

		// Verify BorderPane resized promptInput and webView without overlap
		val largerPromptHeight = runOnFxThread [
			view.applyCss()
			view.layout()
			assertEquals(pane1.height, webView1.height + prompt1.height, 1.0)
			return prompt1.height
		]
		assertTrue("Prompt height should grow with larger font", largerPromptHeight > initialPromptHeight)

		// Create a second tab and ensure it inherits current font size (26px)
		val tab2 = runOnFxThread [
			val t = view.createTab()
			view.tabPane.selectionModel.select(t)
			return t
		]
		val prompt2 = getPrivateField(tab2, "promptInput") as TextField
		val webView2 = getPrivateField(tab2, "webView") as WebView
		val prompt2ReceivedKey = new AtomicBoolean(false)
		runVoidOnFxThread [
			prompt2.addEventHandler(KeyEvent.KEY_PRESSED, [ prompt2ReceivedKey.set(true) ])
		]
		waitForWebViewLoaded(webView2)
		runOnFxThread [ tab2.consoleOutput.addTextEntry("second tab") ]
		flushFxThread()

		assertEquals("-fx-font-size: 26px;", runOnFxThread [ prompt2.style ])
		assertEquals("26px", getPreComputedStyle(webView2, "fontSize"))

		// Press Ctrl + - and verify BOTH tabs update
		runVoidOnFxThread [ Event.fireEvent(prompt2, keyPressed(prompt2, KeyCode.MINUS, "-", false, true)) ]
		flushFxThread()

		assertEquals(24, view.fontSize)
		assertFalse("Ctrl+- should be consumed before reaching promptInput", prompt2ReceivedKey.get)
		assertEquals("24px", getPreComputedStyle(webView1, "fontSize"))
		assertEquals("24px", getPreComputedStyle(webView2, "fontSize"))
		assertEquals("-fx-font-size: 24px;", runOnFxThread [ prompt1.style ])
		assertEquals("-fx-font-size: 24px;", runOnFxThread [ prompt2.style ])

		// Verify persisted font size in settings.db
		val reloadedDb = new Database()
		reloadedDb.load(settingsFile.absolutePath)
		assertEquals(24, reloadedDb.viewSection.root.get("fontSize").asInt)

		// Press Ctrl + 0 to reset to default (16px)
		runVoidOnFxThread [ Event.fireEvent(prompt2, keyPressed(prompt2, KeyCode.DIGIT0, "0", false, true)) ]
		flushFxThread()

		assertEquals(16, view.fontSize)
		assertFalse("Ctrl+0 should be consumed before reaching promptInput", prompt2ReceivedKey.get)
		assertEquals("16px", getPreComputedStyle(webView1, "fontSize"))
		assertEquals("16px", getPreComputedStyle(webView2, "fontSize"))
	}

	@Test
	def void restoresSavedFontSizeOnStartup() {
		val settingsFile = tempFolder.newFile("fx-startup-settings.db")
		val writerDb = new Database()
		writerDb.load(settingsFile.absolutePath)
		writerDb.viewSection.root.set("fontSize", 22)
		writerDb.save()

		val readerDb = new Database()
		readerDb.load(settingsFile.absolutePath)

		val view = runOnFxThread [
			val consoleView = new ConsoleView()
			new Scene(consoleView, 800, 400)
			consoleView.init(createStubContextManager(), readerDb.viewSection)
			consoleView.createTab()
			consoleView.applyCss()
			consoleView.layout()
			return consoleView
		]

		val tab = runOnFxThread [ view.tabPane.tabs.get(0) as ConsoleTab ]
		val prompt = getPrivateField(tab, "promptInput") as TextField
		val webView = getPrivateField(tab, "webView") as WebView

		waitForWebViewLoaded(webView)
		runOnFxThread [ tab.consoleOutput.addTextEntry("restored size") ]
		flushFxThread()

		assertEquals(22, view.fontSize)
		assertEquals("-fx-font-size: 22px;", runOnFxThread [ prompt.style ])
		assertEquals("22px", getPreComputedStyle(webView, "fontSize"))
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

	def private static KeyEvent keyPressed(javafx.event.EventTarget target, KeyCode code, String text, boolean shift, boolean ctrl) {
		return new KeyEvent(target, target, KeyEvent.KEY_PRESSED, "", text, code, shift, ctrl, false, false)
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

	def private static String getPreComputedStyle(WebView webView, String cssProperty) {
		return runOnFxThread [
			val script = "window.getComputedStyle(document.querySelector('pre'))." + cssProperty
			return webView.engine.executeScript(script) as String
		]
	}

	def private static double parsePx(String pxValue) {
		return Double.parseDouble(pxValue.replace("px", "").trim)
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
