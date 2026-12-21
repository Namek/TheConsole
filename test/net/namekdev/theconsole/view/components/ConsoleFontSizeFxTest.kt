package net.namekdev.theconsole.view.components

import java.util.concurrent.atomic.AtomicBoolean
import javafx.event.Event
import javafx.event.EventTarget
import javafx.scene.Scene
import javafx.scene.control.TextField
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.layout.BorderPane
import javafx.scene.web.WebView
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.FxTestSupport.createStubContextManager
import net.namekdev.theconsole.testutil.FxTestSupport.flushFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.getPrivateField
import net.namekdev.theconsole.testutil.FxTestSupport.runOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.runVoidOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.waitForWebViewLoaded
import net.namekdev.theconsole.utils.Database
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConsoleFontSizeFxTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun hotkeysUpdatePromptAndWebViewAcrossTabsAndPersist() {
		val settingsFile = tempFolder.newFile("fx-settings.db")
		val db = Database()
		db.load(settingsFile.absolutePath)

		val view = runOnFxThread {
			val consoleView = ConsoleView()
			Scene(consoleView, 800.0, 400.0)
			consoleView.init(createStubContextManager(), db.viewSection)
			consoleView.createTab()
			consoleView.applyCss()
			consoleView.layout()
			consoleView
		}

		val tab1 = runOnFxThread { view.tabPane.tabs[0] as ConsoleTab }
		val prompt1 = getPrivateField(tab1, "promptInput") as TextField
		val webView1 = getPrivateField(tab1, "webView") as WebView
		val pane1 = getPrivateField(tab1, "pane") as BorderPane

		waitForWebViewLoaded(webView1)
		runOnFxThread { tab1.consoleOutput.addTextEntry("hello console") }
		flushFxThread()

		assertEquals("16px", getPreComputedStyle(webView1, "fontSize"))
		val initialPromptHeight = runOnFxThread {
			view.applyCss()
			view.layout()
			prompt1.height
		}

		// Attach child handlers to verify the EventFilter genuinely consumes font-size hotkeys
		val prompt1ReceivedKey = AtomicBoolean(false)
		val webView1ReceivedKey = AtomicBoolean(false)
		runVoidOnFxThread {
			prompt1.addEventHandler(KeyEvent.KEY_PRESSED) { prompt1ReceivedKey.set(true) }
			webView1.addEventHandler(KeyEvent.KEY_PRESSED) { webView1ReceivedKey.set(true) }
		}

		// Press Ctrl + = while focus/target is promptInput
		runVoidOnFxThread { Event.fireEvent(prompt1, keyPressed(prompt1, KeyCode.EQUALS, "=", shift = false, ctrl = true)) }
		flushFxThread()

		assertEquals(18, view.fontSize)
		assertFalse("Ctrl+= should be consumed before reaching promptInput", prompt1ReceivedKey.get())
		assertEquals("-fx-font-size: 18px;", runOnFxThread { prompt1.style })
		assertEquals("18px", getPreComputedStyle(webView1, "fontSize"))

		// Verify normal keys still reach promptInput untouched
		runVoidOnFxThread { Event.fireEvent(prompt1, keyPressed(prompt1, KeyCode.A, "a", shift = false, ctrl = false)) }
		flushFxThread()
		assertTrue("Normal keys should still reach promptInput", prompt1ReceivedKey.get())
		assertEquals(18, view.fontSize)

		// Press Ctrl + = multiple times targeting webView (verifies EventFilter works when WebView has focus)
		repeat(4) {
			runVoidOnFxThread { Event.fireEvent(webView1, keyPressed(webView1, KeyCode.EQUALS, "=", shift = false, ctrl = true)) }
		}
		flushFxThread()

		assertFalse("Ctrl+= on WebView should be consumed", webView1ReceivedKey.get())
		assertEquals(26, view.fontSize)
		assertEquals("26px", getPreComputedStyle(webView1, "fontSize"))
		val lineHeightAt26 = parsePx(getPreComputedStyle(webView1, "lineHeight"))
		assertTrue("Line height should scale with font size (was $lineHeightAt26)", lineHeightAt26 >= 28.0)

		// Verify BorderPane resized promptInput and webView without overlap
		val largerPromptHeight = runOnFxThread {
			view.applyCss()
			view.layout()
			assertEquals(pane1.height, webView1.height + prompt1.height, 1.0)
			prompt1.height
		}
		assertTrue("Prompt height should grow with larger font", largerPromptHeight > initialPromptHeight)

		// Create a second tab and ensure it inherits current font size (26px)
		val tab2 = runOnFxThread {
			val t = view.createTab()
			view.tabPane.selectionModel.select(t)
			t
		}
		val prompt2 = getPrivateField(tab2, "promptInput") as TextField
		val webView2 = getPrivateField(tab2, "webView") as WebView
		val prompt2ReceivedKey = AtomicBoolean(false)
		runVoidOnFxThread {
			prompt2.addEventHandler(KeyEvent.KEY_PRESSED) { prompt2ReceivedKey.set(true) }
		}
		waitForWebViewLoaded(webView2)
		runOnFxThread { tab2.consoleOutput.addTextEntry("second tab") }
		flushFxThread()

		assertEquals("-fx-font-size: 26px;", runOnFxThread { prompt2.style })
		assertEquals("26px", getPreComputedStyle(webView2, "fontSize"))

		// Press Ctrl + - and verify BOTH tabs update
		runVoidOnFxThread { Event.fireEvent(prompt2, keyPressed(prompt2, KeyCode.MINUS, "-", shift = false, ctrl = true)) }
		flushFxThread()

		assertEquals(24, view.fontSize)
		assertFalse("Ctrl+- should be consumed before reaching promptInput", prompt2ReceivedKey.get())
		assertEquals("24px", getPreComputedStyle(webView1, "fontSize"))
		assertEquals("24px", getPreComputedStyle(webView2, "fontSize"))
		assertEquals("-fx-font-size: 24px;", runOnFxThread { prompt1.style })
		assertEquals("-fx-font-size: 24px;", runOnFxThread { prompt2.style })

		// Verify persisted font size in settings.db
		val reloadedDb = Database()
		reloadedDb.load(settingsFile.absolutePath)
		assertEquals(24, reloadedDb.viewSection.root.get("fontSize").asInt())

		// Press Ctrl + 0 to reset to default (16px)
		runVoidOnFxThread { Event.fireEvent(prompt2, keyPressed(prompt2, KeyCode.DIGIT0, "0", shift = false, ctrl = true)) }
		flushFxThread()

		assertEquals(16, view.fontSize)
		assertFalse("Ctrl+0 should be consumed before reaching promptInput", prompt2ReceivedKey.get())
		assertEquals("16px", getPreComputedStyle(webView1, "fontSize"))
		assertEquals("16px", getPreComputedStyle(webView2, "fontSize"))
	}

	@Test
	fun restoresSavedFontSizeOnStartup() {
		val settingsFile = tempFolder.newFile("fx-startup-settings.db")
		val writerDb = Database()
		writerDb.load(settingsFile.absolutePath)
		writerDb.viewSection.root.set("fontSize", 22)
		writerDb.save()

		val readerDb = Database()
		readerDb.load(settingsFile.absolutePath)

		val view = runOnFxThread {
			val consoleView = ConsoleView()
			Scene(consoleView, 800.0, 400.0)
			consoleView.init(createStubContextManager(), readerDb.viewSection)
			consoleView.createTab()
			consoleView.applyCss()
			consoleView.layout()
			consoleView
		}

		val tab = runOnFxThread { view.tabPane.tabs[0] as ConsoleTab }
		val prompt = getPrivateField(tab, "promptInput") as TextField
		val webView = getPrivateField(tab, "webView") as WebView

		waitForWebViewLoaded(webView)
		runOnFxThread { tab.consoleOutput.addTextEntry("restored size") }
		flushFxThread()

		assertEquals(22, view.fontSize)
		assertEquals("-fx-font-size: 22px;", runOnFxThread { prompt.style })
		assertEquals("22px", getPreComputedStyle(webView, "fontSize"))
	}

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()

		private fun keyPressed(target: EventTarget, code: KeyCode, text: String, shift: Boolean, ctrl: Boolean): KeyEvent =
			KeyEvent(target, target, KeyEvent.KEY_PRESSED, "", text, code, shift, ctrl, false, false)

		private fun getPreComputedStyle(webView: WebView, cssProperty: String): String =
			runOnFxThread {
				val script = "window.getComputedStyle(document.querySelector('pre')).$cssProperty"
				webView.engine.executeScript(script) as String
			}

		private fun parsePx(pxValue: String): Double = pxValue.replace("px", "").trim().toDouble()
	}
}
