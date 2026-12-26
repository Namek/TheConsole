package net.namekdev.theconsole.view

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import java.awt.Component
import java.awt.EventQueue
import java.awt.GraphicsConfiguration
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.beans.PropertyChangeEvent
import java.beans.PropertyChangeListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JFrame
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor
import net.namekdev.theconsole.view.screen.ChosenScreenFallback
import net.namekdev.theconsole.view.screen.CursorVisibleBehavior
import net.namekdev.theconsole.view.screen.IScreenProvider
import net.namekdev.theconsole.view.screen.ScreenInfo
import net.namekdev.theconsole.view.screen.ScreenMode
import net.namekdev.theconsole.view.utils.WindowSettingsController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyFloat
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class MultiScreenWindowControllerTest {
	private var activeController: ConsoleAppWindowController? = null

	private val leftScreen = ScreenInfo(
		index = 0,
		id = "\\Display1",
		primary = false,
		x = -2048,
		y = 170,
		width = 2048,
		height = 1152,
		usableX = -2048,
		usableY = 170,
		usableWidth = 2048,
		usableHeight = 1152,
		scaleX = 1.25,
		scaleY = 1.25,
	)

	private val primaryScreen = ScreenInfo(
		index = 1,
		id = "\\Display0",
		primary = true,
		x = 0,
		y = 0,
		width = 2048,
		height = 1152,
		usableX = 0,
		usableY = 0,
		usableWidth = 2048,
		usableHeight = 1104,
		scaleX = 1.5,
		scaleY = 1.5,
	)

	private val rightScreen = ScreenInfo(
		index = 2,
		id = "\\Display2",
		primary = false,
		x = 2048,
		y = 0,
		width = 1920,
		height = 1080,
		usableX = 2048,
		usableY = 30,
		usableWidth = 1920,
		usableHeight = 1050,
		scaleX = 1.0,
		scaleY = 1.0,
	)

	@After
	fun tearDown() {
		activeController?.dispose()
		activeController = null
		flushEdt()
	}

	private class FakeScreenProvider(
		var connectedScreens: List<ScreenInfo>,
		var cursorPoint: Point? = Point(500, 500),
		var cursorScreenOverride: ScreenInfo? = null,
		var gcByScreenId: Map<String, GraphicsConfiguration> = emptyMap(),
	) : IScreenProvider {
		val getScreensCalls = AtomicInteger(0)

		override fun getScreens(): List<ScreenInfo> {
			getScreensCalls.incrementAndGet()
			return connectedScreens.mapIndexed { idx, s -> s.copy(index = idx) }
		}

		override fun getCursorLocation(): Point? = cursorPoint
		override fun getCursorScreen(): ScreenInfo? =
			cursorScreenOverride ?: getCursorScreen(getScreens())

		override fun getCursorScreen(screens: List<ScreenInfo>): ScreenInfo? =
			cursorScreenOverride ?: super.getCursorScreen(screens)

		override fun getScreenAt(x: Int, y: Int): ScreenInfo? =
			net.namekdev.theconsole.view.screen.AwtScreenProvider.findScreenForPoint(getScreens(), x, y)

		override fun getGraphicsConfiguration(screen: ScreenInfo): GraphicsConfiguration? =
			gcByScreenId[screen.id]
	}

	private class StatefulMockFrame(
		private val driftOnceOnSetBounds: Boolean = false,
	) {
		val frame: JFrame = mock(JFrame::class.java)
		val visible = AtomicBoolean(false)
		val focused = AtomicBoolean(true)
		val boundsRef = AtomicReference(Rectangle(0, 0, 800, 400))
		val opacityRef = AtomicReference(1.0f)
		val setBoundsCalls = AtomicInteger(0)
		private var drifted = false

		init {
			`when`(frame.isVisible).thenAnswer { visible.get() }
			`when`(frame.isFocused).thenAnswer { focused.get() }
			`when`(frame.x).thenAnswer { boundsRef.get().x }
			`when`(frame.y).thenAnswer { boundsRef.get().y }
			`when`(frame.width).thenAnswer { boundsRef.get().width }
			`when`(frame.height).thenAnswer { boundsRef.get().height }
			`when`(frame.bounds).thenAnswer { Rectangle(boundsRef.get()) }
			`when`(frame.opacity).thenAnswer { opacityRef.get() }
			`when`(frame.setOpacity(anyFloat())).thenAnswer { inv ->
				opacityRef.set(inv.getArgument(0))
				null
			}
			`when`(frame.setVisible(org.mockito.ArgumentMatchers.anyBoolean())).thenAnswer { inv ->
				visible.set(inv.getArgument(0))
				null
			}
			`when`(frame.setBounds(anyInt(), anyInt(), anyInt(), anyInt())).thenAnswer { inv ->
				setBoundsCalls.incrementAndGet()
				val x: Int = inv.getArgument(0)
				val y: Int = inv.getArgument(1)
				val w: Int = inv.getArgument(2)
				val h: Int = inv.getArgument(3)
				if (driftOnceOnSetBounds && !drifted) {
					drifted = true
					// Simulate Windows WM_DPICHANGED rescaling the frame to wrong dimensions on first move
					boundsRef.set(Rectangle(x, y, (w * 1.5).toInt(), (h * 1.5).toInt()))
				} else {
					boundsRef.set(Rectangle(x, y, w, h))
				}
				null
			}
		}
	}

	@Test
	fun cursorModeOpensOnCursorScreenAndRespectsStrictToggleVsSummonOrHide() {
		val provider = FakeScreenProvider(
			connectedScreens = listOf(leftScreen, primaryScreen, rightScreen),
			cursorPoint = Point(-1000, 400),
		)
		val settings = WindowSettingsController()
		settings.setScreenMode(ScreenMode.CURSOR)
		settings.setCursorVisibleBehavior(CursorVisibleBehavior.STRICT_TOGGLE)

		val mockFrame = StatefulMockFrame()
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = settings,
		)
		activeController = controller

		// Open on left screen (-2048, 170) at default 40% height (461 px)
		controller.toggleVisible()
		flushEdt()
		assertTrue(mockFrame.visible.get())
		assertEquals(Rectangle(-2048, 170, 2048, 461), mockFrame.boundsRef.get())

		// Move cursor to right screen; in STRICT_TOGGLE mode, toggleVisible MUST hide
		provider.cursorPoint = Point(2500, 400)
		controller.toggleVisible()
		flushEdt()
		assertFalse(mockFrame.visible.get())

		// Next toggle opens on right screen (2048, 30) at 40% of 1050 = 420 px
		controller.toggleVisible()
		flushEdt()
		assertTrue(mockFrame.visible.get())
		assertEquals(Rectangle(2048, 30, 1920, 420), mockFrame.boundsRef.get())

		// Switch to SUMMON_OR_HIDE: cursor moves to primary screen -> toggle moves console instead of hiding!
		settings.setCursorVisibleBehavior(CursorVisibleBehavior.SUMMON_OR_HIDE)
		provider.cursorPoint = Point(500, 500)
		controller.toggleVisible()
		flushEdt()
		assertTrue("Summon-or-hide should keep console visible when moving to cursor screen", mockFrame.visible.get())
		assertEquals(Rectangle(0, 0, 2048, 442), mockFrame.boundsRef.get())

		// Toggle again while cursor is still on primary screen -> now hides!
		controller.toggleVisible()
		flushEdt()
		assertFalse("Summon-or-hide should hide when already on cursor's screen", mockFrame.visible.get())
	}

	@Test
	fun chosenScreenFallsBackToPrimaryByDefaultWithoutLosingPinAndRestoresOnReconnect() {
		val provider = FakeScreenProvider(
			connectedScreens = listOf(leftScreen, primaryScreen, rightScreen),
			cursorPoint = Point(2500, 400),
		)
		val settings = WindowSettingsController()
		settings.setScreenMode(ScreenMode.CHOSEN)
		settings.setChosenScreen(leftScreen.fingerprint)
		assertEquals(ChosenScreenFallback.PRIMARY, settings.chosenScreenFallback)

		val mockFrame = StatefulMockFrame()
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = settings,
		)
		activeController = controller

		// Connected -> opens on chosen leftScreen
		controller.isVisible = true
		flushEdt()
		assertEquals(Rectangle(-2048, 170, 2048, 461), mockFrame.boundsRef.get())

		// Disconnect leftScreen -> falls back to primaryScreen by default, preserving saved pin!
		controller.isVisible = false
		flushEdt()
		provider.connectedScreens = listOf(primaryScreen, rightScreen)
		controller.isVisible = true
		flushEdt()
		assertEquals(Rectangle(0, 0, 2048, 442), mockFrame.boundsRef.get())
		assertEquals("Saved chosen screen fingerprint must remain preserved", leftScreen.fingerprint, settings.chosenScreen)

		// Switch fallback to CURSOR -> opens on rightScreen where cursor is
		controller.isVisible = false
		flushEdt()
		settings.setChosenScreenFallback(ChosenScreenFallback.CURSOR)
		controller.isVisible = true
		flushEdt()
		assertEquals(Rectangle(2048, 30, 1920, 420), mockFrame.boundsRef.get())

		// Reconnect leftScreen -> automatically opens back on chosen leftScreen!
		controller.isVisible = false
		flushEdt()
		provider.connectedScreens = listOf(leftScreen, primaryScreen, rightScreen)
		controller.isVisible = true
		flushEdt()
		assertEquals(Rectangle(-2048, 170, 2048, 461), mockFrame.boundsRef.get())
	}

	@Test
	fun remembersHeightIndependentlyPerScreenAndHandlesBottomEdgeResize() {
		val provider = FakeScreenProvider(connectedScreens = listOf(leftScreen, primaryScreen))
		val settings = WindowSettingsController()
		val mockFrame = StatefulMockFrame()
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = settings,
		)
		activeController = controller

		// Start on leftScreen (index 0)
		controller.setScreen(0)
		flushEdt()
		assertEquals(461, mockFrame.boundsRef.get().height)

		// User drags bottom edge on leftScreen to 700 px
		val (dragScreen, _) = controller.beginUserResize()
		controller.updateUserResizeHeight(dragScreen!!, 700)
		flushEdt()
		assertEquals(700, mockFrame.boundsRef.get().height)
		controller.endUserResize(dragScreen, 700)
		flushEdt()

		// Switch to primaryScreen (index 1) -> still uses default 40% (442 px)
		controller.setScreen(1)
		flushEdt()
		assertEquals(442, mockFrame.boundsRef.get().height)

		// Switch back to leftScreen -> remembers 700 px (~60.8%)!
		controller.setScreen(0)
		flushEdt()
		assertEquals(700, mockFrame.boundsRef.get().height)
	}

	@Test
	fun correctsMixedDpiSetBoundsDriftAutomatically() {
		val provider = FakeScreenProvider(connectedScreens = listOf(leftScreen, primaryScreen))
		val settings = WindowSettingsController()
		val mockFrame = StatefulMockFrame(driftOnceOnSetBounds = true)
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = settings,
		)
		activeController = controller

		controller.setScreen(0)
		flushEdt()

		assertTrue("Should re-apply setBounds when WM_DPICHANGED drift is detected", mockFrame.setBoundsCalls.get() >= 2)
		assertEquals(Rectangle(-2048, 170, 2048, 461), mockFrame.boundsRef.get())
	}

	@Test
	fun robotFocusStealRetriesOnMixedDpiDriftAndAbortsIfStillOutsideWindow() {
		val mockFrame = StatefulMockFrame()
		mockFrame.visible.set(true)
		mockFrame.focused.set(false)
		mockFrame.boundsRef.set(Rectangle(-2048, 170, 2048, 461))

		// Case 1: First mouseMove drifts off-window (mixed-DPI Windows quirk), second mouseMove snaps inside
		val mockRobot1 = mock(Robot::class.java)
		val pointerSequence1 = ArrayDeque(
			listOf(
				Point(500, 500),       // oldMouseLocation
				Point(-50, 900),       // drifted outside window on 1st move!
				Point(-1024, 609),     // snapped inside window on 2nd move!
				Point(500, 500),       // restored cleanly
			)
		)
		val controller1 = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = mockRobot1,
			screenProvider = FakeScreenProvider(listOf(leftScreen, primaryScreen)),
			settings = WindowSettingsController(),
			pointerLocationProvider = { pointerSequence1.removeFirstOrNull() },
		)
		activeController = controller1

		assertTrue("Should click once second move lands safely inside window", controller1.stealFocusWithRobotClick())
		verify(mockRobot1, times(2)).mouseMove(-1024, 609) // centerX = -2048 + 1024, clickY = 170 + 461 - 22 = 609
		verify(mockRobot1, times(1)).mousePress(InputEvent.BUTTON1_DOWN_MASK)
		verify(mockRobot1, times(1)).mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
		verify(mockRobot1, atLeast(1)).mouseMove(500, 500)

		controller1.dispose()

		// Case 2: Both moves land outside window -> MUST abort click to avoid clicking another app!
		val mockRobot2 = mock(Robot::class.java)
		val pointerSequence2 = ArrayDeque(
			listOf(
				Point(500, 500),  // oldMouseLocation
				Point(100, 900),  // outside
				Point(100, 900),  // still outside
				Point(500, 500),  // restored
			)
		)
		val controller2 = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = mockRobot2,
			screenProvider = FakeScreenProvider(listOf(leftScreen, primaryScreen)),
			settings = WindowSettingsController(),
			pointerLocationProvider = { pointerSequence2.removeFirstOrNull() },
		)
		activeController = controller2

		assertFalse("Must abort click if pointer cannot land inside console window", controller2.stealFocusWithRobotClick())
		verify(mockRobot2, never()).mousePress(anyInt())
		verify(mockRobot2, never()).mouseRelease(anyInt())
		verify(mockRobot2, atLeast(1)).mouseMove(500, 500)

		// Case 3: Suppressed while settings window is open
		controller2.setFocusStealSuppressed(true)
		assertFalse(controller2.stealFocusWithRobotClick())
	}

	@Test
	fun robotFocusStealFailsClosedWhenPointerLocationIsUnavailable() {
		val mockFrame = StatefulMockFrame()
		mockFrame.visible.set(true)
		mockFrame.focused.set(false)
		mockFrame.boundsRef.set(Rectangle(0, 0, 2048, 442))

		val mockRobot = mock(Robot::class.java)
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = mockRobot,
			screenProvider = FakeScreenProvider(listOf(leftScreen, primaryScreen)),
			settings = WindowSettingsController(),
			pointerLocationProvider = { null },
		)
		activeController = controller

		assertFalse(
			"Must fail closed and abort synthetic click when pointer location cannot be verified",
			controller.stealFocusWithRobotClick(),
		)
		verify(mockRobot, never()).mousePress(anyInt())
		verify(mockRobot, never()).mouseRelease(anyInt())
	}

	@Test
	fun opacitySetterAppliesLiveWindowWithoutPersistingSettingsAndAttachSettingsDoesNotSave() {
		val windowRoot = Json.`object`().add(WindowSettingsController.OPACITY_KEY, 0.72f)
		val windowSection = mock(ISectionAccessor::class.java)
		val viewSection = mock(ISectionAccessor::class.java)
		`when`(windowSection.root).thenReturn(windowRoot)
		`when`(windowSection.withRootLocked(anyRootAction())).thenAnswer { inv ->
			inv.getArgument<(JsonObject) -> Any?>(0).invoke(windowRoot)
		}
		`when`(viewSection.getSection(WindowSettingsController.WINDOW_SECTION_KEY, true)).thenReturn(windowSection)

		val settings = WindowSettingsController(viewSection)
		val settingsChanges = AtomicInteger(0)
		settings.addChangeListener { settingsChanges.incrementAndGet() }

		val provider = FakeScreenProvider(connectedScreens = listOf(leftScreen, primaryScreen))
		val mockFrame = StatefulMockFrame()
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
		)
		activeController = controller

		// attachSettings applies loaded opacity to the live window without saving or mutating settings
		controller.attachSettings(settings)
		flushEdt()
		assertEquals(0.72f, controller.opacity, 0.001f)
		assertEquals(0.72f, settings.opacity, 0.001f)
		assertEquals(0, settingsChanges.get())
		verify(windowSection, never()).save()

		// Live opacity assignment clamps and applies to window without overwriting persisted settings
		controller.opacity = 0.45f
		flushEdt()
		assertEquals(0.45f, controller.opacity, 0.001f)
		assertEquals(0.72f, settings.opacity, 0.001f)
		assertEquals(0, settingsChanges.get())
		verify(windowSection, never()).save()

		// Out-of-range live opacity is still clamped on the window and never saved
		controller.opacity = 0.05f
		flushEdt()
		assertEquals(WindowSettingsController.MIN_OPACITY, controller.opacity, 0.001f)
		assertEquals(0.72f, settings.opacity, 0.001f)
		assertEquals(0, settingsChanges.get())
		verify(windowSection, never()).save()
	}

	@Test
	fun previewHeightRatioUpdatesWindowBoundsWithoutPersistingSettings() {
		val windowRoot = Json.`object`()
		val windowSection = mock(ISectionAccessor::class.java)
		val viewSection = mock(ISectionAccessor::class.java)
		`when`(windowSection.root).thenReturn(windowRoot)
		`when`(windowSection.withRootLocked(anyRootAction())).thenAnswer { inv ->
			inv.getArgument<(JsonObject) -> Any?>(0).invoke(windowRoot)
		}
		`when`(viewSection.getSection(WindowSettingsController.WINDOW_SECTION_KEY, true)).thenReturn(windowSection)

		val settings = WindowSettingsController(viewSection)
		val provider = FakeScreenProvider(connectedScreens = listOf(leftScreen, primaryScreen))
		val mockFrame = StatefulMockFrame()
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = settings,
		)
		activeController = controller

		controller.previewHeightRatio(primaryScreen, 0.55)
		flushEdt()

		val expected = net.namekdev.theconsole.view.screen.ScreenLayoutCalculator.computeDropDownBounds(primaryScreen, 0.55)
		assertEquals(Rectangle(expected.x, expected.y, expected.width, expected.height), mockFrame.boundsRef.get())
		assertEquals(
			net.namekdev.theconsole.view.screen.ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO,
			settings.getHeightRatio(primaryScreen),
			0.0001,
		)
		verify(windowSection, never()).save()
	}

	@Test
	fun reusesSingleScreenSnapshotPerOperationWithoutRedundantEnumerations() {
		val provider = FakeScreenProvider(
			connectedScreens = listOf(leftScreen, primaryScreen, rightScreen),
			cursorPoint = Point(-1000, 400),
		)
		val settings = WindowSettingsController()
		settings.setScreenMode(ScreenMode.CURSOR)
		settings.setCursorVisibleBehavior(CursorVisibleBehavior.SUMMON_OR_HIDE)

		val mockFrame = StatefulMockFrame()
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = settings,
		)
		activeController = controller

		// 1. toggleVisible() from hidden -> single getScreens() call
		provider.getScreensCalls.set(0)
		controller.toggleVisible()
		flushEdt()
		assertEquals("toggleVisible(show) should enumerate screens once", 1, provider.getScreensCalls.get())

		// 2. toggleVisible() while visible in SUMMON_OR_HIDE -> single getScreens() call
		provider.cursorPoint = Point(2500, 400)
		provider.getScreensCalls.set(0)
		controller.toggleVisible()
		flushEdt()
		assertEquals("toggleVisible(summon-or-hide) should enumerate screens once", 1, provider.getScreensCalls.get())

		// 3. moveToNextScreen() -> single getScreens() call
		provider.getScreensCalls.set(0)
		assertTrue(controller.moveToNextScreen())
		flushEdt()
		assertEquals("moveToNextScreen() should enumerate screens once", 1, provider.getScreensCalls.get())

		// 4. moveToPreviousScreen() -> single getScreens() call
		provider.getScreensCalls.set(0)
		assertTrue(controller.moveToPreviousScreen())
		flushEdt()
		assertEquals("moveToPreviousScreen() should enumerate screens once", 1, provider.getScreensCalls.get())

		// 5. resolveTargetScreenForShow() in PRIMARY and disconnected CHOSEN fallback modes -> 1 call each
		settings.setScreenMode(ScreenMode.PRIMARY)
		provider.getScreensCalls.set(0)
		assertEquals(primaryScreen.id, controller.resolveTargetScreenForShow()?.id)
		assertEquals("resolveTargetScreenForShow(PRIMARY) should enumerate screens once", 1, provider.getScreensCalls.get())

		settings.setScreenMode(ScreenMode.CHOSEN)
		settings.setChosenScreen(net.namekdev.theconsole.view.screen.ScreenFingerprint("\\Missing", 9999, 0, 1000, 1000))
		settings.setChosenScreenFallback(ChosenScreenFallback.CURSOR)
		provider.getScreensCalls.set(0)
		assertEquals(rightScreen.id, controller.resolveTargetScreenForShow()?.id)
		assertEquals("resolveTargetScreenForShow(CHOSEN fallback) should enumerate screens once", 1, provider.getScreensCalls.get())
	}

	@Test
	fun skipsUnchangedResizeHeightsAndCoalescesRapidDragUpdatesOnEdt() {
		val provider = FakeScreenProvider(connectedScreens = listOf(leftScreen, primaryScreen))
		val settings = WindowSettingsController()
		val mockFrame = StatefulMockFrame()
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = settings,
		)
		activeController = controller

		controller.setScreen(0)
		flushEdt()
		val initialHeight = mockFrame.boundsRef.get().height
		mockFrame.setBoundsCalls.set(0)

		val (dragScreen, startHeight) = controller.beginUserResize()
		assertEquals(initialHeight, startHeight)

		// Unchanged height (e.g. horizontal-only mouse drag) skips EDT dispatch completely
		controller.updateUserResizeHeight(dragScreen!!, startHeight)
		flushEdt()
		assertEquals("Unchanged drag height must not invoke setBounds", 0, mockFrame.setBoundsCalls.get())

		// Pause EDT to simulate rapid high-frequency pointer events outpacing EDT
		val edtPaused = CountDownLatch(1)
		val releaseEdt = CountDownLatch(1)
		EventQueue.invokeLater {
			edtPaused.countDown()
			releaseEdt.await(5, TimeUnit.SECONDS)
		}
		assertTrue("Timed out pausing EDT", edtPaused.await(5, TimeUnit.SECONDS))

		try {
			for (h in 500..590 step 10) {
				controller.updateUserResizeHeight(dragScreen, h)
			}
			// Repeated heights past max clamp should also coalesce to the single clamped height
			controller.updateUserResizeHeight(dragScreen, 99999)
			controller.updateUserResizeHeight(dragScreen, 100000)
			controller.updateUserResizeHeight(dragScreen, 100001)
		} finally {
			releaseEdt.countDown()
		}
		flushEdt()

		val expectedMaxHeight = net.namekdev.theconsole.view.screen.ScreenLayoutCalculator.clampWindowHeight(dragScreen, 100001)
		assertEquals("Rapid back-to-back resize updates should coalesce into one setBounds call", 1, mockFrame.setBoundsCalls.get())
		assertEquals(expectedMaxHeight, mockFrame.boundsRef.get().height)

		// Another drag tick still clamped to the same max height must be skipped
		controller.updateUserResizeHeight(dragScreen, 100050)
		flushEdt()
		assertEquals("Repeated clamped max height must not invoke setBounds again", 1, mockFrame.setBoundsCalls.get())

		// Pending drag update cleared by endUserResize does not overwrite final height
		val edtPaused2 = CountDownLatch(1)
		val releaseEdt2 = CountDownLatch(1)
		EventQueue.invokeLater {
			edtPaused2.countDown()
			releaseEdt2.await(5, TimeUnit.SECONDS)
		}
		assertTrue("Timed out pausing EDT (2)", edtPaused2.await(5, TimeUnit.SECONDS))

		try {
			controller.updateUserResizeHeight(dragScreen, 700)
			controller.endUserResize(dragScreen, 620)
		} finally {
			releaseEdt2.countDown()
		}
		flushEdt()
		assertEquals(620, mockFrame.boundsRef.get().height)
		assertEquals("Stale pending drag height should be cleared by endUserResize", 2, mockFrame.setBoundsCalls.get())
	}

	@Test
	fun crossMonitorGraphicsConfigurationChangeRefreshesFxContainerOnceWithoutDuplicatePasses() {
		val gcPrimary = mock(GraphicsConfiguration::class.java)
		val gcLeft = mock(GraphicsConfiguration::class.java)
		val gcRescaled = mock(GraphicsConfiguration::class.java)

		val currentGc = AtomicReference(gcPrimary)
		val gcListeners = mutableListOf<PropertyChangeListener>()

		val mockFrame = StatefulMockFrame()
		`when`(mockFrame.frame.graphicsConfiguration).thenAnswer { currentGc.get() }
		`when`(
			mockFrame.frame.addPropertyChangeListener(
				org.mockito.ArgumentMatchers.eq("graphicsConfiguration"),
				org.mockito.ArgumentMatchers.any(PropertyChangeListener::class.java),
			)
		).thenAnswer { inv ->
			gcListeners.add(inv.getArgument(1))
			null
		}
		`when`(
			mockFrame.frame.setBounds(anyInt(), anyInt(), anyInt(), anyInt())
		).thenAnswer { inv ->
			val x: Int = inv.getArgument(0)
			val y: Int = inv.getArgument(1)
			val w: Int = inv.getArgument(2)
			val h: Int = inv.getArgument(3)
			mockFrame.boundsRef.set(Rectangle(x, y, w, h))
			val nextGc = if (x < 0) gcLeft else gcPrimary
			val prevGc = currentGc.getAndSet(nextGc)
			if (prevGc != nextGc) {
				val evt = PropertyChangeEvent(mockFrame.frame, "graphicsConfiguration", prevGc, nextGc)
				gcListeners.forEach { it.propertyChange(evt) }
			}
			null
		}

		val fxContainer = mock(Component::class.java)
		val provider = FakeScreenProvider(
			connectedScreens = listOf(leftScreen, primaryScreen),
			gcByScreenId = mapOf(
				primaryScreen.id to gcPrimary,
				leftScreen.id to gcLeft,
			),
		)
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = fxContainer,
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = WindowSettingsController(),
		)
		activeController = controller

		// Move across monitors (primary -> left): both setBounds's graphicsConfiguration event and
		// applyScreenBoundsOnEdt fire, but fxContainer must only refresh once.
		controller.setScreen(0)
		flushEdt()
		flushEdt()
		verify(fxContainer, times(1)).revalidate()
		verify(fxContainer, times(1)).repaint()

		// Independent OS DPI change later on the same monitor (gcLeft -> gcRescaled) must still refresh once
		currentGc.set(gcRescaled)
		val rescaleEvt = PropertyChangeEvent(mockFrame.frame, "graphicsConfiguration", gcLeft, gcRescaled)
		gcListeners.forEach { it.propertyChange(rescaleEvt) }
		flushEdt()
		verify(fxContainer, times(2)).revalidate()
		verify(fxContainer, times(2)).repaint()

		// While user is actively resizing, graphicsConfiguration events must not trigger refresh
		controller.beginUserResize()
		val duringResizeEvt = PropertyChangeEvent(mockFrame.frame, "graphicsConfiguration", gcRescaled, gcPrimary)
		gcListeners.forEach { it.propertyChange(duringResizeEvt) }
		flushEdt()
		verify(fxContainer, times(2)).revalidate()
		verify(fxContainer, times(2)).repaint()
	}

	@Test
	fun moveToScreenAndHeightResetDoNotRaiseOrStealFocusWhenFocusStealSuppressed() {
		val provider = FakeScreenProvider(connectedScreens = listOf(leftScreen, primaryScreen, rightScreen))
		val settings = WindowSettingsController()
		settings.setHeightRatio(leftScreen, 0.60)

		val mockFrame = StatefulMockFrame()
		mockFrame.visible.set(true)
		mockFrame.focused.set(false)

		val fxContainer = mock(Component::class.java)
		val onFocusInput = mock(Runnable::class.java)
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = fxContainer,
			onFocusInput = onFocusInput,
			robot = null,
			screenProvider = provider,
			settings = settings,
		)
		activeController = controller

		controller.setFocusStealSuppressed(true)

		// 1. setScreen / moveToScreen updates bounds in background without raising or focusing
		assertTrue(controller.setScreen(0))
		flushEdt()
		val expectedLeft60 = net.namekdev.theconsole.view.screen.ScreenLayoutCalculator.computeDropDownBounds(leftScreen, 0.60)
		assertEquals(
			Rectangle(expectedLeft60.x, expectedLeft60.y, expectedLeft60.width, expectedLeft60.height),
			mockFrame.boundsRef.get(),
		)

		// 2. resetHeightForCurrentScreen updates bounds to 40% without raising or focusing
		controller.resetHeightForCurrentScreen()
		flushEdt()
		val expectedLeft40 = net.namekdev.theconsole.view.screen.ScreenLayoutCalculator.computeDropDownBounds(
			leftScreen,
			net.namekdev.theconsole.view.screen.ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO,
		)
		assertEquals(
			Rectangle(expectedLeft40.x, expectedLeft40.y, expectedLeft40.width, expectedLeft40.height),
			mockFrame.boundsRef.get(),
		)

		// 3. moveToPrimaryScreen updates bounds without raising or focusing
		controller.moveToPrimaryScreen()
		flushEdt()
		assertEquals(Rectangle(0, 0, 2048, 442), mockFrame.boundsRef.get())

		verify(mockFrame.frame, never()).toFront()
		verify(fxContainer, never()).requestFocus()
		verify(fxContainer, never()).requestFocusInWindow()
		verify(onFocusInput, never()).run()

		// Once suppression is lifted, moving a visible window raises & focuses normally
		controller.setFocusStealSuppressed(false)
		assertTrue(controller.setScreen(2))
		flushEdt()
		verify(mockFrame.frame, times(1)).toFront()
		verify(fxContainer, times(1)).requestFocus()
		verify(onFocusInput, times(1)).run()
	}

	@Test
	fun beginAndEndUserResizeInvalidateStaleGraphicsConfigRunnables() {
		val gcPrimary = mock(GraphicsConfiguration::class.java)
		val gcLeft = mock(GraphicsConfiguration::class.java)
		val gcListeners = mutableListOf<PropertyChangeListener>()

		val mockFrame = StatefulMockFrame()
		`when`(mockFrame.frame.graphicsConfiguration).thenReturn(gcLeft)
		`when`(
			mockFrame.frame.addPropertyChangeListener(
				org.mockito.ArgumentMatchers.eq("graphicsConfiguration"),
				org.mockito.ArgumentMatchers.any(PropertyChangeListener::class.java),
			)
		).thenAnswer { inv ->
			gcListeners.add(inv.getArgument(1))
			null
		}

		val provider = FakeScreenProvider(
			connectedScreens = listOf(leftScreen, primaryScreen),
			gcByScreenId = mapOf(leftScreen.id to gcLeft, primaryScreen.id to gcPrimary),
		)
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = WindowSettingsController(),
		)
		activeController = controller

		// Initial placement on leftScreen -> height 461
		controller.setScreen(0)
		flushEdt()
		assertEquals(461, mockFrame.boundsRef.get().height)

		// Pause EDT, fire a graphicsConfiguration event so its runnable captures the pre-resize generation & target (461)
		val edtPaused = CountDownLatch(1)
		val releaseEdt = CountDownLatch(1)
		EventQueue.invokeLater {
			edtPaused.countDown()
			releaseEdt.await(5, TimeUnit.SECONDS)
		}
		assertTrue("Timed out pausing EDT", edtPaused.await(5, TimeUnit.SECONDS))

		try {
			val staleEvt = PropertyChangeEvent(mockFrame.frame, "graphicsConfiguration", gcPrimary, gcLeft)
			gcListeners.forEach { it.propertyChange(staleEvt) }

			// User performs a full resize to 680 while the stale graphicsConfigListener runnable is still queued
			val (dragScreen, _) = controller.beginUserResize()
			controller.updateUserResizeHeight(dragScreen!!, 680)
			controller.endUserResize(dragScreen, 680)
		} finally {
			releaseEdt.countDown()
		}
		flushEdt()
		flushEdt()

		assertEquals(
			"Stale pre-resize graphicsConfigListener runnable must not snap height back to 461",
			680,
			mockFrame.boundsRef.get().height,
		)
	}

	@Test
	fun hideDisposeAndWindowFocusLossClearUserResizingState() {
		val focusListeners = mutableListOf<WindowFocusListener>()
		val mockFrame = StatefulMockFrame()
		mockFrame.visible.set(true)
		`when`(
			mockFrame.frame.addWindowFocusListener(
				org.mockito.ArgumentMatchers.any(WindowFocusListener::class.java)
			)
		).thenAnswer { inv ->
			focusListeners.add(inv.getArgument(0))
			null
		}

		val provider = FakeScreenProvider(connectedScreens = listOf(leftScreen, primaryScreen))
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = WindowSettingsController(),
			pointerLocationProvider = { Point(500, 400) },
		)
		activeController = controller

		// 1. Focus loss mid-drag cancels resize and clears isUserResizing
		assertTrue(controller.beginResize(400))
		assertTrue(controller.isUserResizingActive)
		focusListeners.forEach { it.windowLostFocus(WindowEvent(mockFrame.frame, WindowEvent.WINDOW_LOST_FOCUS)) }
		assertFalse("Window focus loss must clear isUserResizing", controller.isUserResizingActive)

		// 2. Hiding the window clears isUserResizing
		assertTrue(controller.beginResize(400))
		assertTrue(controller.isUserResizingActive)
		controller.isVisible = false
		flushEdt()
		assertFalse("Hiding window must clear isUserResizing", controller.isUserResizingActive)

		// 3. Disposing the controller clears isUserResizing
		assertTrue(controller.beginResize(400))
		assertTrue(controller.isUserResizingActive)
		controller.dispose()
		assertFalse("Disposing controller must clear isUserResizing", controller.isUserResizingActive)
	}

	@Test
	fun currentScreenReflectsPendingMoveImmediatelyAndRapidMovesAdvanceCumulatively() {
		val provider = FakeScreenProvider(connectedScreens = listOf(leftScreen, primaryScreen, rightScreen))
		val mockFrame = StatefulMockFrame()
		val controller = ConsoleAppWindowController(
			window = mockFrame.frame,
			fxContainer = mock(Component::class.java),
			onFocusInput = null,
			robot = null,
			screenProvider = provider,
			settings = WindowSettingsController(),
		)
		activeController = controller

		// Start settled on screen #0 (leftScreen)
		assertTrue(controller.setScreen(0))
		flushEdt()
		assertEquals(0, controller.currentScreenIndex)

		// Pause EDT so moveToNextScreen()'s EDT runnable cannot execute yet
		val edtPaused = CountDownLatch(1)
		val releaseEdt = CountDownLatch(1)
		EventQueue.invokeLater {
			edtPaused.countDown()
			releaseEdt.await(5, TimeUnit.SECONDS)
		}
		assertTrue("Timed out pausing EDT", edtPaused.await(5, TimeUnit.SECONDS))

		try {
			// (a) currentScreen immediately reflects target screen #1 before EDT flushes
			assertTrue(controller.moveToNextScreen())
			assertEquals("currentScreen should reflect #1 immediately before EDT drains", 1, controller.currentScreenIndex)
			assertEquals(primaryScreen.id, controller.currentScreen?.id)

			// (b) Second back-to-back moveToNextScreen() advances cumulatively #1 -> #2 before EDT drains
			assertTrue(controller.moveToNextScreen())
			assertEquals("Second rapid moveToNextScreen() should advance to #2", 2, controller.currentScreenIndex)
			assertEquals(rightScreen.id, controller.currentScreen?.id)
		} finally {
			releaseEdt.countDown()
		}

		flushEdt()
		// After EDT drains, window lands on screen #2 (rightScreen)
		assertEquals(2, controller.currentScreenIndex)
		assertEquals(Rectangle(2048, 30, 1920, 420), mockFrame.boundsRef.get())

		// Rapid moveToPreviousScreen() also steps back cumulatively (#2 -> #1 -> #0) before EDT drains
		val edtPaused2 = CountDownLatch(1)
		val releaseEdt2 = CountDownLatch(1)
		EventQueue.invokeLater {
			edtPaused2.countDown()
			releaseEdt2.await(5, TimeUnit.SECONDS)
		}
		assertTrue("Timed out pausing EDT (2)", edtPaused2.await(5, TimeUnit.SECONDS))

		try {
			assertTrue(controller.moveToPreviousScreen())
			assertEquals(1, controller.currentScreenIndex)
			assertTrue(controller.moveToPreviousScreen())
			assertEquals(0, controller.currentScreenIndex)
		} finally {
			releaseEdt2.countDown()
		}

		flushEdt()
		assertEquals(0, controller.currentScreenIndex)
		assertEquals(Rectangle(-2048, 170, 2048, 461), mockFrame.boundsRef.get())
	}

	private fun anyRootAction(): (JsonObject) -> Any? {
		org.mockito.ArgumentMatchers.any<(JsonObject) -> Any?>()
		return { null }
	}

	private fun flushEdt() {
		val latch = CountDownLatch(1)
		EventQueue.invokeLater { latch.countDown() }
		assertTrue("Timed out flushing EDT", latch.await(10, TimeUnit.SECONDS))
	}
}
