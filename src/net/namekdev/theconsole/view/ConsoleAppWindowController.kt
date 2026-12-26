package net.namekdev.theconsole.view

import java.awt.Component
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.GraphicsConfiguration
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.beans.PropertyChangeListener
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import javafx.collections.ListChangeListener
import javafx.stage.Screen
import javax.swing.JFrame
import javax.swing.Timer
import kotlin.math.abs
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.screen.AwtScreenProvider
import net.namekdev.theconsole.view.screen.ChosenScreenFallback
import net.namekdev.theconsole.view.screen.CursorVisibleBehavior
import net.namekdev.theconsole.view.screen.IScreenProvider
import net.namekdev.theconsole.view.screen.ScreenBounds
import net.namekdev.theconsole.view.screen.ScreenInfo
import net.namekdev.theconsole.view.screen.ScreenLayoutCalculator
import net.namekdev.theconsole.view.screen.ScreenMatcher
import net.namekdev.theconsole.view.screen.ScreenMode
import net.namekdev.theconsole.view.utils.WindowSettingsController

internal class ConsoleAppWindowController internal constructor(
	private val window: JFrame,
	private val fxContainer: Component?,
	private val onFocusInput: Runnable?,
	private val robot: Robot?,
	private val screenProvider: IScreenProvider = AwtScreenProvider(),
	settings: WindowSettingsController = WindowSettingsController(),
	private val pointerLocationProvider: () -> Point? = { screenProvider.getCursorLocation() },
) : IWindowController, IWindowResizeHandler {
	private data class PendingMove(
		val generation: Long,
		val screen: ScreenInfo,
	)

	@Volatile
	private var windowSettings: WindowSettingsController = settings

	private var windowsFocusFallbackTimer: Timer? = null
	private var dpiSettleTimer: Timer? = null

	@Volatile
	private var activeScreen: ScreenInfo? = null
	@Volatile
	private var expectedBounds: ScreenBounds? = null
	@Volatile
	private var isUserResizing: Boolean = false
	@Volatile
	private var focusStealSuppressed: Boolean = false
	private val pendingResizeBounds = AtomicReference<ScreenBounds?>(null)
	@Volatile
	private var lastDispatchedResizeHeight: Int = -1
	private val resizeFlushScheduled = AtomicBoolean(false)
	private val moveGeneration = AtomicLong(0L)
	private val pendingTargetMove = AtomicReference<PendingMove?>(null)
	@Volatile
	private var dragScreen: ScreenInfo? = null
	@Volatile
	private var dragStartPointerY: Int = 0
	@Volatile
	private var dragStartWindowHeight: Int = 0
	@Volatile
	private var dragCurrentHeight: Int = 0

	internal val isUserResizingActive: Boolean
		get() = isUserResizing

	private val placementGeneration = AtomicLong(0L)
	private val disposed = AtomicBoolean(false)
	private var lastRefreshedGeneration: Long = -1L
	private var lastRefreshedGc: GraphicsConfiguration? = null

	private val windowFocusListener = object : WindowAdapter() {
		override fun windowGainedFocus(e: WindowEvent) {
			cancelWindowsFocusFallback()
			focusFxContent()
		}

		override fun windowLostFocus(e: WindowEvent) {
			if (isUserResizing) {
				cancelResize()
			}
		}
	}

	private val graphicsConfigListener = PropertyChangeListener { evt ->
		val newGc = evt.newValue as? GraphicsConfiguration ?: return@PropertyChangeListener
		if (newGc != evt.oldValue && !isUserResizing) {
			val target = expectedBounds
			if (target != null) {
				val gen = placementGeneration.get()
				EventQueue.invokeLater {
					if (!disposed.get() && !isUserResizing && placementGeneration.get() == gen) {
						val drifted = reapplyBoundsIfDrifted(target)
						if (drifted || lastRefreshedGeneration != gen || lastRefreshedGc != newGc) {
							lastRefreshedGeneration = gen
							lastRefreshedGc = newGc
							refreshFxContainer()
						}
					}
				}
			} else {
				EventQueue.invokeLater {
					if (!disposed.get() && !isUserResizing && lastRefreshedGc != newGc) {
						lastRefreshedGc = newGc
						refreshFxContainer()
					}
				}
			}
		}
	}

	private val fxScreensChangeListener = ListChangeListener<Screen> {
		if (!disposed.get()) {
			EventQueue.invokeLater {
				if (!disposed.get() && window.isVisible && !isUserResizing) {
					reconcileVisibleWindowAfterDisplayChange()
				}
			}
		}
	}

	// Legacy 4-arg constructor kept for existing focus tests with mock Robot/JFrame
	internal constructor(
		window: JFrame,
		fxContainer: Component?,
		onFocusInput: Runnable?,
		robot: Robot?,
	) : this(
		window = window,
		fxContainer = fxContainer,
		onFocusInput = onFocusInput,
		robot = robot,
		screenProvider = AwtScreenProvider(),
		settings = WindowSettingsController(),
		pointerLocationProvider = { Point(window.x + window.width / 2, window.y + window.height / 2) },
	)

	constructor(
		window: UndecoratedUtilityWindow,
		onFocusInput: Runnable?,
		settings: WindowSettingsController = WindowSettingsController(),
		screenProvider: IScreenProvider = AwtScreenProvider(),
	) : this(
		window = window,
		fxContainer = window.fxContainer,
		onFocusInput = onFocusInput,
		robot = createWindowsFocusRobot(),
		screenProvider = screenProvider,
		settings = settings,
		pointerLocationProvider = { screenProvider.getCursorLocation() },
	)

	init {
		window.addWindowFocusListener(windowFocusListener)
		window.addPropertyChangeListener("graphicsConfiguration", graphicsConfigListener)
		registerDisplayChangeListener()
	}

	fun attachSettings(settings: WindowSettingsController) {
		this.windowSettings = settings
		opacity = settings.opacity
		EventQueue.invokeLater {
			if (!disposed.get() && !window.isVisible) {
				val target = resolveTargetScreenForShow()
				if (target != null) {
					applyDropDownBoundsOnEdt(target)
				}
			}
		}
	}

	fun setFocusStealSuppressed(suppressed: Boolean) {
		focusStealSuppressed = suppressed
		if (suppressed) {
			EventQueue.invokeLater { cancelWindowsFocusFallback() }
		}
	}

	fun dispose() {
		if (!disposed.compareAndSet(false, true)) return
		placementGeneration.incrementAndGet()
		isUserResizing = false
		dragScreen = null
		clearPendingResize()
		clearPendingMove()
		unregisterDisplayChangeListener()
		EventQueue.invokeLater {
			cancelWindowsFocusFallback()
			cancelDpiSettleTimer()
			window.removeWindowFocusListener(windowFocusListener)
			window.removePropertyChangeListener("graphicsConfiguration", graphicsConfigListener)
		}
	}

	override var isVisible: Boolean
		get() = window.isVisible
		set(visible) {
			EventQueue.invokeLater {
				if (disposed.get()) return@invokeLater
				if (visible) {
					showOnEdt(repositionIfHidden = true)
				} else {
					hideOnEdt()
				}
			}
		}

	override fun toggleVisible() {
		EventQueue.invokeLater {
			if (disposed.get()) return@invokeLater
			if (!window.isVisible) {
				showOnEdt(repositionIfHidden = true)
				return@invokeLater
			}

			val settings = windowSettings
			if (settings.screenMode == ScreenMode.CURSOR &&
				settings.cursorVisibleBehavior == CursorVisibleBehavior.SUMMON_OR_HIDE
			) {
				val liveScreens = screenProvider.getScreens()
				val cursorScreen = screenProvider.getCursorScreen(liveScreens)
				val current = detectCurrentScreen(liveScreens)
				if (cursorScreen != null && (current == null || !isSameScreen(cursorScreen, current))) {
					applyDropDownBoundsOnEdt(cursorScreen)
					bringToFrontAndFocusOnEdt()
					return@invokeLater
				}
			}

			hideOnEdt()
		}
	}

	private fun showOnEdt(repositionIfHidden: Boolean) {
		cancelWindowsFocusFallback()

		if (!window.isVisible && repositionIfHidden) {
			val targetScreen = resolveTargetScreenForShow()
			if (targetScreen != null) {
				applyDropDownBoundsOnEdt(targetScreen)
			}
		}

		// Position the hidden window on the target screen BEFORE activating macOS foreground
		// so "Displays have separate Spaces" activates on the intended display.
		if (PathUtils.IS_MAC && !focusStealSuppressed) {
			requestMacForeground()
		}

		window.isVisible = true
		bringToFrontAndFocusOnEdt()
	}

	private fun hideOnEdt() {
		placementGeneration.incrementAndGet()
		isUserResizing = false
		dragScreen = null
		clearPendingResize()
		clearPendingMove()
		cancelWindowsFocusFallback()
		cancelDpiSettleTimer()
		window.isVisible = false
	}

	private fun bringToFrontAndFocusOnEdt() {
		if (focusStealSuppressed) {
			return
		}
		if (PathUtils.IS_MAC) {
			requestMacForeground()
		}
		window.toFront()
		focusFxContent()
		scheduleWindowsFocusFallbackIfNeeded()
	}

	internal fun resolveTargetScreenForShow(): ScreenInfo? =
		resolveTargetScreenForShow(screenProvider.getScreens())

	private fun resolveTargetScreenForShow(screens: List<ScreenInfo>): ScreenInfo? {
		if (screens.isEmpty()) return null

		val primary = screens.firstOrNull { it.primary } ?: screens.first()
		val settings = windowSettings
		return when (settings.screenMode) {
			ScreenMode.PRIMARY -> primary

			ScreenMode.CURSOR -> screenProvider.getCursorScreen(screens) ?: primary

			ScreenMode.CHOSEN -> {
				val matched = ScreenMatcher.findMatch(settings.chosenScreen, screens)
				if (matched != null) {
					matched
				} else {
					// Chosen screen is disconnected — keep saved preference intact and use configured fallback
					when (settings.chosenScreenFallback) {
						ChosenScreenFallback.PRIMARY -> primary
						ChosenScreenFallback.CURSOR -> screenProvider.getCursorScreen(screens) ?: primary
					}
				}
			}
		}
	}

	private fun reconcileVisibleWindowAfterDisplayChange() {
		val screens = screenProvider.getScreens()
		if (screens.isEmpty()) return

		val current = activeScreen?.let { ScreenMatcher.findMatch(it.fingerprint, screens) }
			?: resolveTargetScreenForShow(screens)
			?: screens.first()
		applyDropDownBoundsOnEdt(current)
	}

	private fun applyDropDownBoundsOnEdt(screen: ScreenInfo) {
		val heightRatio = windowSettings.getHeightRatio(screen)
		val targetBounds = ScreenLayoutCalculator.computeDropDownBounds(screen, heightRatio)
		applyScreenBoundsOnEdt(screen, targetBounds)
	}

	private fun applyScreenBoundsOnEdt(screen: ScreenInfo, target: ScreenBounds) {
		val gen = placementGeneration.incrementAndGet()
		cancelDpiSettleTimer()

		val previousGc = window.graphicsConfiguration
		val targetGc = screenProvider.getGraphicsConfiguration(screen)
		val crossesDpiOrScreen = previousGc != null && targetGc != null && previousGc != targetGc

		activeScreen = screen
		expectedBounds = target

		window.setBounds(target.x, target.y, target.width, target.height)

		// On Windows mixed-DPI setups, moving a JFrame across monitors triggers WM_DPICHANGED
		// which can rescale/shift the frame right after setBounds. Re-apply synchronously if drifted.
		if (reapplyBoundsIfDrifted(target) || crossesDpiOrScreen) {
			lastRefreshedGeneration = gen
			lastRefreshedGc = window.graphicsConfiguration
			refreshFxContainer()
			scheduleDpiSettleCheck(gen, target)
		}
	}

	private fun reapplyBoundsIfDrifted(target: ScreenBounds): Boolean {
		if (window.x != target.x ||
			window.y != target.y ||
			window.width != target.width ||
			window.height != target.height
		) {
			window.setBounds(target.x, target.y, target.width, target.height)
			return true
		}
		return false
	}

	private fun scheduleDpiSettleCheck(generation: Long, target: ScreenBounds) {
		cancelDpiSettleTimer()
		dpiSettleTimer = Timer(DPI_SETTLE_DELAY_MS) {
			dpiSettleTimer = null
			if (disposed.get() || isUserResizing || placementGeneration.get() != generation) {
				return@Timer
			}
			if (reapplyBoundsIfDrifted(target)) {
				refreshFxContainer()
			}
		}.apply {
			isRepeats = false
			start()
		}
	}

	private fun cancelDpiSettleTimer() {
		if (EventQueue.isDispatchThread()) {
			dpiSettleTimer?.stop()
			dpiSettleTimer = null
		} else {
			EventQueue.invokeLater {
				dpiSettleTimer?.stop()
				dpiSettleTimer = null
			}
		}
	}

	private fun refreshFxContainer() {
		if (window is UndecoratedUtilityWindow) {
			window.refreshEmbeddedFxForDpiChange()
		} else {
			fxContainer?.revalidate()
			fxContainer?.repaint()
		}
	}

	private fun currentPointerY(fallbackPointerY: Int): Int =
		pointerLocationProvider()?.y ?: fallbackPointerY

	override fun beginResize(fallbackPointerY: Int): Boolean {
		val (screen, startHeight) = beginUserResize()
		if (screen == null) {
			cancelResize()
			return false
		}
		dragScreen = screen
		dragStartPointerY = currentPointerY(fallbackPointerY)
		dragStartWindowHeight = startHeight
		dragCurrentHeight = startHeight
		return true
	}

	override fun updateResize(fallbackPointerY: Int) {
		if (!isUserResizing) return
		val screen = dragScreen ?: return
		val deltaY = currentPointerY(fallbackPointerY) - dragStartPointerY
		val desiredHeight = dragStartWindowHeight + deltaY
		dragCurrentHeight = desiredHeight
		updateUserResizeHeight(screen, desiredHeight)
	}

	override fun endResize(fallbackPointerY: Int) {
		if (!isUserResizing) return
		val screen = dragScreen
		val finalHeight = if (screen != null) {
			val deltaY = currentPointerY(fallbackPointerY) - dragStartPointerY
			dragStartWindowHeight + deltaY
		} else {
			dragCurrentHeight
		}
		dragScreen = null
		endUserResize(screen, finalHeight)
	}

	override fun cancelResize() {
		if (!isUserResizing && dragScreen == null) return
		placementGeneration.incrementAndGet()
		isUserResizing = false
		dragScreen = null
		clearPendingResize()
	}

	override fun resetHeight() {
		resetHeightForCurrentScreen()
	}

	// Bottom-edge drag resize hooks
	fun beginUserResize(): Pair<ScreenInfo?, Int> {
		placementGeneration.incrementAndGet()
		isUserResizing = true
		clearPendingResize()
		clearPendingMove()
		cancelDpiSettleTimer()
		cancelWindowsFocusFallback()
		val screen = detectCurrentScreen()
		val initialHeight = if (EventQueue.isDispatchThread()) {
			window.height
		} else {
			expectedBounds?.height?.takeIf { it > 0 } ?: window.height
		}
		lastDispatchedResizeHeight = initialHeight
		return Pair(screen, initialHeight)
	}

	fun updateUserResizeHeight(screen: ScreenInfo, desiredHeightPx: Int) {
		val clampedHeight = ScreenLayoutCalculator.clampWindowHeight(screen, desiredHeightPx)
		if (clampedHeight == lastDispatchedResizeHeight) {
			return
		}
		lastDispatchedResizeHeight = clampedHeight
		val updated = ScreenBounds(screen.usableX, screen.usableY, screen.usableWidth, clampedHeight)
		activeScreen = screen
		expectedBounds = updated
		pendingResizeBounds.set(updated)
		scheduleResizeFlushOnEdt()
	}

	fun endUserResize(screen: ScreenInfo?, finalHeightPx: Int) {
		placementGeneration.incrementAndGet()
		isUserResizing = false
		dragScreen = null
		clearPendingResize()
		if (screen != null) {
			val clampedHeight = ScreenLayoutCalculator.clampWindowHeight(screen, finalHeightPx)
			val ratio = ScreenLayoutCalculator.heightRatioFromPixels(screen, clampedHeight)
			windowSettings.setHeightRatio(screen, ratio)
			val updated = ScreenBounds(screen.usableX, screen.usableY, screen.usableWidth, clampedHeight)
			activeScreen = screen
			expectedBounds = updated
			EventQueue.invokeLater {
				if (!disposed.get()) {
					window.setBounds(updated.x, updated.y, updated.width, updated.height)
					if (!focusStealSuppressed) {
						focusFxContent()
					}
				}
			}
		}
	}

	private fun clearPendingResize() {
		pendingResizeBounds.set(null)
		lastDispatchedResizeHeight = -1
	}

	private fun scheduleResizeFlushOnEdt() {
		if (!resizeFlushScheduled.compareAndSet(false, true)) {
			return
		}
		EventQueue.invokeLater {
			var ownsSchedule = true
			try {
				while (!disposed.get()) {
					val bounds = pendingResizeBounds.getAndSet(null)
					if (bounds != null) {
						window.setBounds(bounds.x, bounds.y, bounds.width, bounds.height)
					}
					ownsSchedule = false
					resizeFlushScheduled.set(false)
					if (pendingResizeBounds.get() == null || !resizeFlushScheduled.compareAndSet(false, true)) {
						break
					}
					ownsSchedule = true
				}
			} finally {
				if (disposed.get()) {
					pendingResizeBounds.set(null)
				}
				if (ownsSchedule) {
					resizeFlushScheduled.set(false)
				}
			}
		}
	}

	// Screen query & switching API
	override val screenCount: Int
		get() = screenProvider.getScreens().size

	override val screens: List<ScreenInfo>
		get() = screenProvider.getScreens()

	override val currentScreen: ScreenInfo?
		get() = detectCurrentScreen()

	override val currentScreenIndex: Int
		get() = detectCurrentScreen()?.index ?: -1

	private fun detectCurrentScreen(): ScreenInfo? = detectCurrentScreen(screenProvider.getScreens())

	internal fun detectCurrentScreen(liveScreens: List<ScreenInfo>): ScreenInfo? {
		if (liveScreens.isEmpty()) return null

		pendingTargetMove.get()?.let { pending ->
			ScreenMatcher.findMatch(pending.screen.fingerprint, liveScreens)?.let { return it }
		}

		if (window.width > 0 && window.height > 0) {
			val centerX = window.x + window.width / 2
			val centerY = window.y + window.height / 2
			AwtScreenProvider.findScreenForPoint(liveScreens, centerX, centerY)?.let { return it }
		}

		activeScreen?.let { cached ->
			ScreenMatcher.findMatch(cached.fingerprint, liveScreens)?.let { return it }
		}

		return liveScreens.firstOrNull { it.primary } ?: liveScreens.first()
	}

	override fun setScreen(index: Int): Boolean {
		val liveScreens = screenProvider.getScreens()
		if (index !in liveScreens.indices) return false
		moveToScreen(liveScreens[index])
		return true
	}

	override fun setScreen(screenId: String): Boolean {
		val liveScreens = screenProvider.getScreens()
		val target = liveScreens.firstOrNull { it.id.equals(screenId, ignoreCase = true) } ?: return false
		moveToScreen(target)
		return true
	}

	override fun moveToNextScreen(): Boolean {
		val liveScreens = screenProvider.getScreens()
		if (liveScreens.size < 2) return false
		val currentIdx = detectCurrentScreen(liveScreens)?.index ?: 0
		val nextIdx = (currentIdx + 1) % liveScreens.size
		moveToScreen(liveScreens[nextIdx])
		return true
	}

	override fun moveToPreviousScreen(): Boolean {
		val liveScreens = screenProvider.getScreens()
		if (liveScreens.size < 2) return false
		val currentIdx = detectCurrentScreen(liveScreens)?.index ?: 0
		val prevIdx = (currentIdx - 1 + liveScreens.size) % liveScreens.size
		moveToScreen(liveScreens[prevIdx])
		return true
	}

	override fun moveToCursorScreen() {
		val liveScreens = screenProvider.getScreens()
		if (liveScreens.isEmpty()) return
		val target = screenProvider.getCursorScreen(liveScreens)
			?: liveScreens.firstOrNull { it.primary }
			?: liveScreens.first()
		moveToScreen(target)
	}

	override fun moveToPrimaryScreen() {
		val target = screenProvider.getPrimaryScreen() ?: return
		moveToScreen(target)
	}

	fun moveToScreen(screen: ScreenInfo) {
		val move = PendingMove(moveGeneration.incrementAndGet(), screen)
		pendingTargetMove.set(move)
		EventQueue.invokeLater {
			if (disposed.get()) {
				pendingTargetMove.compareAndSet(move, null)
				return@invokeLater
			}
			if (moveGeneration.get() != move.generation) {
				return@invokeLater
			}
			applyDropDownBoundsOnEdt(screen)
			pendingTargetMove.compareAndSet(move, null)
			if (window.isVisible && !focusStealSuppressed) {
				bringToFrontAndFocusOnEdt()
			}
		}
	}

	private fun clearPendingMove() {
		moveGeneration.incrementAndGet()
		pendingTargetMove.set(null)
	}

	override var screenMode: String
		get() = windowSettings.screenMode.key
		set(value) {
			val parsed = ScreenMode.fromKey(value) ?: return
			windowSettings.setScreenMode(parsed)
		}

	override var cursorVisibleBehavior: String
		get() = windowSettings.cursorVisibleBehavior.key
		set(value) {
			val parsed = CursorVisibleBehavior.fromKey(value) ?: return
			windowSettings.setCursorVisibleBehavior(parsed)
		}

	override var chosenScreenFallback: String
		get() = windowSettings.chosenScreenFallback.key
		set(value) {
			val parsed = ChosenScreenFallback.fromKey(value) ?: return
			windowSettings.setChosenScreenFallback(parsed)
		}

	override fun pinCurrentScreen(): Boolean {
		val current = detectCurrentScreen() ?: return false
		windowSettings.setChosenScreen(current.fingerprint)
		windowSettings.setScreenMode(ScreenMode.CHOSEN)
		return true
	}

	override fun pinScreen(index: Int): Boolean {
		val liveScreens = screenProvider.getScreens()
		if (index !in liveScreens.indices) return false
		val target = liveScreens[index]
		windowSettings.setChosenScreen(target.fingerprint)
		windowSettings.setScreenMode(ScreenMode.CHOSEN)
		moveToScreen(target)
		return true
	}

	override fun getHeightRatioForCurrentScreen(): Double {
		val current = detectCurrentScreen() ?: return ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO
		return windowSettings.getHeightRatio(current)
	}

	override fun setHeightRatioForCurrentScreen(ratio: Double) {
		val current = detectCurrentScreen() ?: return
		windowSettings.setHeightRatio(current, ratio)
		moveToScreen(current)
	}

	internal fun previewHeightRatio(screen: ScreenInfo, ratio: Double) {
		val clampedRatio = ScreenLayoutCalculator.clampHeightRatio(ratio)
		val targetBounds = ScreenLayoutCalculator.computeDropDownBounds(screen, clampedRatio)
		EventQueue.invokeLater {
			if (!disposed.get()) {
				applyScreenBoundsOnEdt(screen, targetBounds)
			}
		}
	}

	override fun resetHeightForCurrentScreen() {
		val current = detectCurrentScreen() ?: return
		windowSettings.resetHeightRatio(current)
		moveToScreen(current)
	}

	private fun requestMacForeground() {
		try {
			if (Desktop.isDesktopSupported()) {
				Desktop.getDesktop().requestForeground(true)
			}
		} catch (_: Exception) {
		}
	}

	private fun focusFxContent() {
		if (fxContainer != null) {
			if (window.isFocused) {
				fxContainer.requestFocusInWindow()
			} else {
				fxContainer.requestFocus()
			}
		}

		onFocusInput?.run()
	}

	private fun scheduleWindowsFocusFallbackIfNeeded() {
		if (robot == null || window.isFocused || isUserResizing || focusStealSuppressed) {
			return
		}

		windowsFocusFallbackTimer = Timer(WINDOWS_FOCUS_FALLBACK_DELAY_MS) {
			windowsFocusFallbackTimer = null
			if (!window.isVisible || window.isFocused || isUserResizing || focusStealSuppressed) {
				return@Timer
			}

			stealFocusWithRobotClick()
			EventQueue.invokeLater {
				if (window.isVisible && !focusStealSuppressed) {
					focusFxContent()
				}
			}
		}.apply {
			isRepeats = false
			start()
		}
	}

	private fun cancelWindowsFocusFallback() {
		if (EventQueue.isDispatchThread()) {
			windowsFocusFallbackTimer?.stop()
			windowsFocusFallbackTimer = null
		} else {
			EventQueue.invokeLater {
				windowsFocusFallbackTimer?.stop()
				windowsFocusFallbackTimer = null
			}
		}
	}

	internal fun stealFocusWithRobotClick(): Boolean {
		if (robot == null || window.width <= 0 || window.height <= 0 || focusStealSuppressed || isUserResizing) {
			return false
		}

		// Windows workaround to reliably steal focus when toggled from another app.
		// Target the horizontal center and safely above the bottom resize handle so we
		// stay far from monitor seams and never accidentally click the resize strip.
		try {
			val oldMouseLocation = pointerLocationProvider()
			val winRect = Rectangle(window.x, window.y, window.width, window.height)
			val clickX = winRect.x + (winRect.width / 2)
			val clickY = if (winRect.height > ROBOT_BOTTOM_SAFE_MARGIN_PX * 2) {
				winRect.y + winRect.height - ROBOT_BOTTOM_SAFE_MARGIN_PX
			} else {
				winRect.y + (winRect.height / 2)
			}

			robot.mouseMove(clickX, clickY)

			// On Windows mixed-DPI setups, AWT Robot.mouseMove can initially land at a scaled offset
			// when crossing DPI boundaries; a second move once on the destination monitor snaps accurately.
			var landed = pointerLocationProvider()
			if (landed != null && !isSafeInteriorPoint(winRect, landed)) {
				robot.mouseMove(clickX, clickY)
				landed = pointerLocationProvider()
			}

			val safeToClick = landed != null && isSafeInteriorPoint(winRect, landed)
			if (safeToClick) {
				robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
				robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
			}

			if (oldMouseLocation != null) {
				robot.mouseMove(oldMouseLocation.x, oldMouseLocation.y)
				val restored = pointerLocationProvider()
				if (restored != null &&
					(abs(restored.x - oldMouseLocation.x) > POINTER_RESTORE_TOLERANCE_PX ||
						abs(restored.y - oldMouseLocation.y) > POINTER_RESTORE_TOLERANCE_PX)
				) {
					robot.mouseMove(oldMouseLocation.x, oldMouseLocation.y)
				}
			}
			return safeToClick
		} catch (_: Exception) {
			return false
		}
	}

	private fun isSafeInteriorPoint(winRect: Rectangle, point: Point): Boolean {
		val minX = winRect.x + minOf(2, winRect.width / 4)
		val maxX = winRect.x + winRect.width - minOf(2, winRect.width / 4)
		val minY = winRect.y + minOf(2, winRect.height / 4)
		val bottomGuard = if (winRect.height > RESIZE_HANDLE_HEIGHT_PX + 8) RESIZE_HANDLE_HEIGHT_PX + 2 else 1
		val maxY = winRect.y + winRect.height - bottomGuard
		return point.x in minX..maxX && point.y in minY..maxY
	}

	private fun isSameScreen(a: ScreenInfo, b: ScreenInfo): Boolean =
		ScreenMatcher.matchesSameMonitor(a.fingerprint, b.fingerprint)

	private fun registerDisplayChangeListener() {
		try {
			Platform.runLater {
				if (!disposed.get()) {
					Screen.getScreens().addListener(fxScreensChangeListener)
				}
			}
		} catch (_: IllegalStateException) {
		}
	}

	private fun unregisterDisplayChangeListener() {
		try {
			Platform.runLater {
				Screen.getScreens().removeListener(fxScreensChangeListener)
			}
		} catch (_: IllegalStateException) {
		}
	}

	override fun setPosition(x: Int, y: Int) {
		placementGeneration.incrementAndGet()
		expectedBounds = null
		clearPendingMove()
		EventQueue.invokeLater { window.setLocation(x, y) }
	}

	override val x: Int
		get() = window.x

	override val y: Int
		get() = window.y

	override fun setSize(width: Int, height: Int) {
		placementGeneration.incrementAndGet()
		expectedBounds = null
		clearPendingMove()
		EventQueue.invokeLater { window.setSize(width, height) }
	}

	override val width: Int
		get() = window.width

	override val height: Int
		get() = window.height

	override var opacity: Float
		get() = window.opacity
		set(value) {
			val clamped = WindowSettingsController.clampOpacity(value)
			EventQueue.invokeLater {
				if (!disposed.get()) {
					try {
						window.opacity = clamped
					} catch (_: UnsupportedOperationException) {
					}
				}
			}
		}

	companion object {
		private const val WINDOWS_FOCUS_FALLBACK_DELAY_MS = 50
		private const val DPI_SETTLE_DELAY_MS = 60
		private const val ROBOT_BOTTOM_SAFE_MARGIN_PX = 22
		private const val RESIZE_HANDLE_HEIGHT_PX = 6
		private const val POINTER_RESTORE_TOLERANCE_PX = 4

		private fun createWindowsFocusRobot(): Robot? {
			if (!PathUtils.IS_WINDOWS) {
				return null
			}
			return try {
				Robot()
			} catch (_: Exception) {
				null
			}
		}
	}
}
