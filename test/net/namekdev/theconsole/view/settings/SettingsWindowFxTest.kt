package net.namekdev.theconsole.view.settings

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import java.awt.Component
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javafx.event.Event
import javafx.scene.Scene
import javafx.scene.control.Button
import javafx.scene.control.ComboBox
import javafx.scene.control.Label
import javafx.scene.control.RadioButton
import javafx.scene.control.Slider
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.layout.StackPane
import javafx.stage.Stage
import javax.swing.JFrame
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.FxTestSupport.getPrivateField
import net.namekdev.theconsole.testutil.FxTestSupport.runOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.runVoidOnFxThread
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor
import net.namekdev.theconsole.view.ConsoleAppWindowController
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.hotkey.GlobalHotkey
import net.namekdev.theconsole.view.screen.AwtScreenProvider
import net.namekdev.theconsole.view.screen.ChosenScreenFallback
import net.namekdev.theconsole.view.screen.CursorVisibleBehavior
import net.namekdev.theconsole.view.screen.IScreenProvider
import net.namekdev.theconsole.view.screen.ScreenFingerprint
import net.namekdev.theconsole.view.screen.ScreenInfo
import net.namekdev.theconsole.view.screen.ScreenLayoutCalculator
import net.namekdev.theconsole.view.screen.ScreenMode
import net.namekdev.theconsole.view.utils.WindowSettingsController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.BeforeClass
import org.junit.Test
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyFloat
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class SettingsWindowFxTest {
	private var activeSettingsWindow: SettingsWindow? = null

	private val screen0 = ScreenInfo(0, "\\Display0", true, 0, 0, 1920, 1080, 0, 0, 1920, 1040, 1.0, 1.0)
	private val screen1 = ScreenInfo(1, "\\Display1", false, 1920, 0, 2560, 1440, 1920, 0, 2560, 1440, 1.5, 1.5)

	@After
	fun tearDown() {
		activeSettingsWindow?.let { sw ->
			runVoidOnFxThread { sw.dispose() }
			activeSettingsWindow = null
		}
	}

	@Test
	fun configuresModesFallbackDisconnectedWarningAndHotkeyCapture() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val settings = WindowSettingsController()
		val wc = mock(IWindowController::class.java)
		`when`(wc.screens).thenReturn(listOf(screen0, screen1))
		`when`(wc.currentScreen).thenReturn(screen0)
		`when`(wc.getHeightRatioForCurrentScreen()).thenReturn(0.40)

		val showingCallback = AtomicBoolean(false)
		val captureCallback = AtomicBoolean(false)

		val sw = SettingsWindow(
			windowSettings = settings,
			windowController = wc,
			onShowingChanged = { showingCallback.set(it) },
			onHotkeyCaptureChanged = { captureCallback.set(it) },
		)
		activeSettingsWindow = sw

		runVoidOnFxThread { sw.show() }
		assertTrue("Settings window should be showing", runOnFxThread { sw.isShowing })
		assertTrue("Showing callback should be notified", showingCallback.get())

		val stage = getPrivateField(sw, "stage") as Stage
		assertEquals("TheConsole: Settings", runOnFxThread { stage.title })
		assertEquals(javafx.stage.StageStyle.UNDECORATED, runOnFxThread { stage.style })
		assertFalse("Settings window must not be resizable", runOnFxThread { stage.isResizable })
		val fitsCursorMode = runOnFxThread {
			val root = stage.scene.root
			root.prefHeight(stage.scene.width) <= stage.scene.height + 2.0
		}
		assertTrue("All settings content must fit without scrolling in Cursor mode", fitsCursorMode)

		// 1. Cursor mode toggle behavior (Strict toggle -> Summon or hide)
		val summonRadio = getPrivateField(sw, "summonOrHideRadio") as RadioButton
		runVoidOnFxThread { summonRadio.fire() }
		assertEquals(CursorVisibleBehavior.SUMMON_OR_HIDE, settings.cursorVisibleBehavior)

		// 2. Switch to Chosen screen mode + select fallback
		val chosenRadio = getPrivateField(sw, "modeChosenRadio") as RadioButton
		runVoidOnFxThread { chosenRadio.fire() }
		assertEquals(ScreenMode.CHOSEN, settings.screenMode)
		val fitsChosenMode = runOnFxThread {
			val root = stage.scene.root
			root.prefHeight(stage.scene.width) <= stage.scene.height + 2.0
		}
		assertTrue("All settings content must fit without scrolling in Chosen mode", fitsChosenMode)

		@Suppress("UNCHECKED_CAST")
		val fallbackCombo = getPrivateField(sw, "fallbackCombo") as ComboBox<ChosenScreenFallback>
		assertEquals(ChosenScreenFallback.PRIMARY, runOnFxThread { fallbackCombo.value })
		runVoidOnFxThread { fallbackCombo.value = ChosenScreenFallback.CURSOR }
		assertEquals(ChosenScreenFallback.CURSOR, settings.chosenScreenFallback)

		// 3. Disconnected chosen screen displays warning label
		settings.setChosenScreen(ScreenFingerprint("\\Display99", 9000, 0, 3840, 2160))
		FxTestSupport.flushFxThread()
		val disconnectedLabel = getPrivateField(sw, "chosenDisconnectedLabel") as Label
		assertTrue("Disconnected warning should be visible", runOnFxThread { disconnectedLabel.isVisible })

		// 4. Hotkey capture mode pauses global hotkey and captures new combo
		val changeButton = getPrivateField(sw, "hotkeyChangeButton") as Button
		runVoidOnFxThread { changeButton.fire() }
		assertTrue("Hotkey capture callback should be active", captureCallback.get())

		runVoidOnFxThread {
			Event.fireEvent(
				stage.scene,
				KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.SPACE, false, true, true, false),
			)
		}
		assertFalse("Hotkey capture should end after valid shortcut", captureCallback.get())
		assertEquals(
			GlobalHotkey(NativeKeyEvent.VC_SPACE, ctrl = true, alt = true, shift = false, meta = false),
			settings.globalHotkey,
		)

		// 4b. Opacity slider previews live while dragging and persists on release / direct change
		val opacitySlider = getPrivateField(sw, "opacitySlider") as Slider
		runVoidOnFxThread {
			opacitySlider.isValueChanging = true
			opacitySlider.value = 60.0
		}
		verify(wc).opacity = 0.60f
		assertEquals(
			"Dragging opacity slider should not persist before release",
			WindowSettingsController.DEFAULT_OPACITY,
			settings.opacity,
			0.001f,
		)

		runVoidOnFxThread { opacitySlider.isValueChanging = false }
		assertEquals(0.60f, settings.opacity, 0.001f)

		runVoidOnFxThread { opacitySlider.value = 75.0 }
		verify(wc).opacity = 0.75f
		assertEquals(0.75f, settings.opacity, 0.001f)

		// 5. Closing notifies onShowingChanged(false)
		runVoidOnFxThread { sw.close() }
		assertFalse(runOnFxThread { sw.isShowing })
		assertFalse(showingCallback.get())
	}

	@Test
	fun sliderDragPreviewsDeduplicatesAndHiddenWindowSkipsRefresh() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val windowRoot = Json.`object`()
		val windowSection = mock(ISectionAccessor::class.java)
		val viewSection = mock(ISectionAccessor::class.java)
		`when`(windowSection.root).thenReturn(windowRoot)
		`when`(windowSection.withRootLocked(anyRootAction())).thenAnswer { inv ->
			inv.getArgument<(JsonObject) -> Any?>(0).invoke(windowRoot)
		}
		`when`(viewSection.getSection(WindowSettingsController.WINDOW_SECTION_KEY, true)).thenReturn(windowSection)

		val settings = WindowSettingsController(viewSection)
		val wc = mock(IWindowController::class.java)
		`when`(wc.screens).thenReturn(listOf(screen0, screen1))
		`when`(wc.currentScreen).thenReturn(screen0)
		`when`(wc.getHeightRatioForCurrentScreen()).thenReturn(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO)

		val sw = SettingsWindow(windowSettings = settings, windowController = wc)
		activeSettingsWindow = sw

		runVoidOnFxThread { sw.show() }
		FxTestSupport.flushFxThread()
		clearInvocations(wc, windowSection)

		val heightSlider = getPrivateField(sw, "heightSlider") as Slider
		val opacitySlider = getPrivateField(sw, "opacitySlider") as Slider

		// 1. Height slider drag previews without persisting, deduplicating unchanged rounded ticks
		runVoidOnFxThread {
			heightSlider.isValueChanging = true
			heightSlider.value = 55.1
			heightSlider.value = 55.4
			heightSlider.value = 54.8
		}
		val expectedPreviewBounds = ScreenLayoutCalculator.computeDropDownBounds(screen0, 0.55)
		verify(wc, times(1)).setSize(expectedPreviewBounds.width, expectedPreviewBounds.height)
		verify(wc, never()).setHeightRatioForCurrentScreen(anyDouble())
		verify(windowSection, never()).save()
		assertEquals(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO, settings.getHeightRatio(screen0), 0.0001)

		// Releasing height drag persists once and does not trigger redundant screen refresh
		runVoidOnFxThread { heightSlider.isValueChanging = false }
		FxTestSupport.flushFxThread()
		verify(windowSection, times(1)).save()
		assertEquals(0.55, settings.getHeightRatio(screen0), 0.0001)
		verify(wc, never()).screens

		// Direct non-drag height change persists immediately
		clearInvocations(wc, windowSection)
		runVoidOnFxThread { heightSlider.value = 65.0 }
		FxTestSupport.flushFxThread()
		verify(windowSection, times(1)).save()
		assertEquals(0.65, settings.getHeightRatio(screen0), 0.0001)

		// 2. Opacity slider deduplicates unchanged rounded ticks during drag and persists once on release
		clearInvocations(wc, windowSection)
		runVoidOnFxThread {
			opacitySlider.isValueChanging = true
			opacitySlider.value = 60.1
			opacitySlider.value = 60.4
			opacitySlider.value = 59.8
		}
		verify(wc, times(1)).opacity = 0.60f
		verify(windowSection, never()).save()

		runVoidOnFxThread { opacitySlider.isValueChanging = false }
		FxTestSupport.flushFxThread()
		verify(windowSection, times(1)).save()
		assertEquals(0.60f, settings.opacity, 0.001f)
		verify(wc, never()).screens

		// 3. External settings changes while window is closed/hidden do not trigger refreshFromState()
		runVoidOnFxThread { sw.close() }
		FxTestSupport.flushFxThread()
		clearInvocations(wc)

		settings.setScreenMode(ScreenMode.PRIMARY)
		settings.setOpacity(0.50f)
		FxTestSupport.flushFxThread()

		verify(wc, never()).screens
		verify(wc, never()).currentScreen
		verify(wc, never()).opacity = anyFloat()
		verify(wc, never()).setSize(anyInt(), anyInt())
	}

	@Test
	fun showAndReopenReuseSingleScreenEnumerationSnapshot() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val getScreensCalls = AtomicInteger(0)
		val countingProvider = object : IScreenProvider {
			private val all = listOf(screen0, screen1)
			override fun getScreens(): List<ScreenInfo> {
				getScreensCalls.incrementAndGet()
				return all
			}

			override fun getCursorLocation(): Point = Point(100, 100)
			override fun getCursorScreen(): ScreenInfo? = getCursorScreen(getScreens())
			override fun getScreenAt(x: Int, y: Int): ScreenInfo? = AwtScreenProvider.findScreenForPoint(getScreens(), x, y)
		}

		val mockFrame = mock(JFrame::class.java)
		`when`(mockFrame.width).thenReturn(1920)
		`when`(mockFrame.height).thenReturn(400)
		`when`(mockFrame.x).thenReturn(0)
		`when`(mockFrame.y).thenReturn(0)

		val settings = WindowSettingsController()
		val controller = ConsoleAppWindowController(
			window = mockFrame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = countingProvider,
			settings = settings,
		)
		try {
			val sw = SettingsWindow(windowSettings = settings, windowController = controller)
			activeSettingsWindow = sw

			// Initial show should enumerate screens exactly once (even after FX focus pulse)
			getScreensCalls.set(0)
			runVoidOnFxThread { sw.show() }
			FxTestSupport.flushFxThread()
			assertEquals("Initial SettingsWindow.show() should enumerate screens once", 1, getScreensCalls.get())

			// Close and reopen should also enumerate screens exactly once
			runVoidOnFxThread { sw.close() }
			FxTestSupport.flushFxThread()
			getScreensCalls.set(0)
			runVoidOnFxThread { sw.show() }
			FxTestSupport.flushFxThread()
			assertEquals("Re-opening SettingsWindow.show() should enumerate screens once", 1, getScreensCalls.get())
		} finally {
			controller.dispose()
		}
	}

	@Test
	fun losingFocusWhileCapturingHotkeyCancelsCapture() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val settings = WindowSettingsController()
		val wc = mock(IWindowController::class.java)
		`when`(wc.screens).thenReturn(listOf(screen0, screen1))
		`when`(wc.currentScreen).thenReturn(screen0)
		`when`(wc.getHeightRatioForCurrentScreen()).thenReturn(0.40)

		val captureCallback = AtomicBoolean(false)
		val captureClearedLatch = CountDownLatch(1)
		val sw = SettingsWindow(
			windowSettings = settings,
			windowController = wc,
			onHotkeyCaptureChanged = { active ->
				captureCallback.set(active)
				if (!active) {
					captureClearedLatch.countDown()
				}
			},
		)
		activeSettingsWindow = sw

		var otherStage: Stage? = null
		try {
			runVoidOnFxThread { sw.show() }
			val stage = getPrivateField(sw, "stage") as Stage
			val changeButton = getPrivateField(sw, "hotkeyChangeButton") as Button

			runVoidOnFxThread {
				stage.toFront()
				stage.requestFocus()
				changeButton.fire()
			}
			assertTrue("Hotkey capture should be active", captureCallback.get())

			// Shift focus to another top-level Stage -> SettingsWindow loses focus without closing
			runVoidOnFxThread {
				val other = Stage().apply {
					scene = Scene(StackPane(), 120.0, 80.0)
					isAlwaysOnTop = true
				}
				otherStage = other
				other.show()
				other.toFront()
				other.requestFocus()
			}
			assertTrue(
				"Losing focus should cancel hotkey capture and invoke onHotkeyCaptureChanged(false)",
				captureClearedLatch.await(5, TimeUnit.SECONDS),
			)
			assertFalse("Hotkey capture callback should be false after losing focus", captureCallback.get())
			assertTrue("Settings window should remain open after losing focus", runOnFxThread { sw.isShowing })
			assertEquals("Change...", runOnFxThread { changeButton.text })
		} finally {
			otherStage?.let { s -> runVoidOnFxThread { s.close() } }
		}
	}

	@Test
	fun refreshButtonExpandsStageToFitDisconnectedMonitorWarning() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val settings = WindowSettingsController()
		settings.setScreenMode(ScreenMode.CHOSEN)
		settings.setChosenScreen(screen1.fingerprint)

		val connectedScreens = mutableListOf(screen0, screen1)
		val wc = mock(IWindowController::class.java)
		`when`(wc.screens).thenAnswer { connectedScreens.toList() }
		`when`(wc.currentScreen).thenReturn(screen0)
		`when`(wc.getHeightRatioForCurrentScreen()).thenReturn(0.40)

		val sw = SettingsWindow(windowSettings = settings, windowController = wc)
		activeSettingsWindow = sw

		runVoidOnFxThread { sw.show() }
		val stage = getPrivateField(sw, "stage") as Stage
		val refreshButton = getPrivateField(sw, "refreshScreensButton") as Button
		val disconnectedLabel = getPrivateField(sw, "chosenDisconnectedLabel") as Label

		assertFalse("Warning should be hidden while chosen monitor is connected", runOnFxThread { disconnectedLabel.isVisible })
		val heightBeforeDisconnect = runOnFxThread { stage.height }

		// Disconnect chosen screen1 and click Refresh -> warning appears and stage expands so nothing clips
		connectedScreens.remove(screen1)
		runVoidOnFxThread { refreshButton.fire() }

		assertTrue("Warning should be visible after Refresh detects disconnection", runOnFxThread { disconnectedLabel.isVisible })
		val heightAfterDisconnect = runOnFxThread { stage.height }
		assertTrue(
			"Stage height should expand to fit the disconnected warning ($heightAfterDisconnect vs $heightBeforeDisconnect)",
			heightAfterDisconnect > heightBeforeDisconnect,
		)
		val fitsWithoutClipping = runOnFxThread {
			val root = stage.scene.root
			root.prefHeight(stage.scene.width) <= stage.scene.height + 2.0
		}
		assertTrue("All settings content must fit without clipping after clicking Refresh", fitsWithoutClipping)
	}

	@Test
	fun disposeFromBackgroundThreadClosesShowingStageAndNotifiesCallback() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val settings = WindowSettingsController()
		val wc = mock(IWindowController::class.java)
		`when`(wc.screens).thenReturn(listOf(screen0, screen1))
		`when`(wc.currentScreen).thenReturn(screen0)
		`when`(wc.getHeightRatioForCurrentScreen()).thenReturn(0.40)

		val showingCallback = AtomicBoolean(false)
		val hiddenLatch = CountDownLatch(1)
		val sw = SettingsWindow(
			windowSettings = settings,
			windowController = wc,
			onShowingChanged = { showing ->
				showingCallback.set(showing)
				if (!showing) {
					hiddenLatch.countDown()
				}
			},
		)
		activeSettingsWindow = sw

		runVoidOnFxThread { sw.show() }
		val stage = getPrivateField(sw, "stage") as Stage
		assertTrue("Settings stage should be showing before dispose", runOnFxThread { stage.isShowing })
		assertTrue(showingCallback.get())

		// Dispose from a non-FX background thread (mirrors shutdown hook calling ConsoleApp.dispose())
		val bgThread = Thread({ sw.dispose() }, "test-settings-dispose")
		bgThread.start()
		bgThread.join(5_000)
		assertFalse("Background dispose thread should finish promptly", bgThread.isAlive)

		assertTrue(
			"onShowingChanged(false) should fire when stage closes on FX thread",
			hiddenLatch.await(5, TimeUnit.SECONDS),
		)
		FxTestSupport.flushFxThread()

		assertFalse("Stage must be closed after off-FX dispose()", runOnFxThread { stage.isShowing })
		assertFalse(showingCallback.get())
		assertFalse(runOnFxThread { sw.isShowing })
	}

	private fun anyRootAction(): (JsonObject) -> Any? {
		org.mockito.ArgumentMatchers.any<(JsonObject) -> Any?>()
		return { null }
	}

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()
	}
}
