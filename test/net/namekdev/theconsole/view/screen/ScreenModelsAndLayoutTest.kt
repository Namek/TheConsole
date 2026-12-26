package net.namekdev.theconsole.view.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenModelsAndLayoutTest {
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
		usableY = 25,
		usableWidth = 1920,
		usableHeight = 1055,
		scaleX = 1.0,
		scaleY = 1.0,
	)

	@Test
	fun defaultHeightIsFortyPercentOfUsableHeight() {
		val bounds = ScreenLayoutCalculator.computeDropDownBounds(
			primaryScreen,
			ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO,
		)
		assertEquals(0, bounds.x)
		assertEquals(0, bounds.y)
		assertEquals(2048, bounds.width)
		assertEquals(442, bounds.height) // round(1104 * 0.40) = 442
	}

	@Test
	fun respectsNegativeCoordinatesAndTopInsets() {
		val leftBounds = ScreenLayoutCalculator.computeDropDownBounds(leftScreen, 0.40)
		assertEquals(-2048, leftBounds.x)
		assertEquals(170, leftBounds.y)
		assertEquals(2048, leftBounds.width)
		assertEquals(461, leftBounds.height) // round(1152 * 0.40) = 461

		val rightBounds = ScreenLayoutCalculator.computeDropDownBounds(rightScreen, 0.50)
		assertEquals(2048, rightBounds.x)
		assertEquals(25, rightBounds.y)
		assertEquals(1920, rightBounds.width)
		assertEquals(528, rightBounds.height) // round(1055 * 0.50) = 528
	}

	@Test
	fun clampsHeightRatioAndMinimumPixels() {
		val tooSmall = ScreenLayoutCalculator.computeDropDownBounds(rightScreen, 0.01)
		assertEquals(160, tooSmall.height) // MIN_WINDOW_HEIGHT_PX = 160 (15% of 1055 is 158 -> clamped to 160)

		val tooLarge = ScreenLayoutCalculator.computeDropDownBounds(rightScreen, 2.5)
		assertEquals(1055, tooLarge.height)

		val nan = ScreenLayoutCalculator.computeDropDownBounds(primaryScreen, Double.NaN)
		assertEquals(442, nan.height)
	}

	@Test
	fun heightRatioFromPixelsRoundTripsAndClamps() {
		val ratio = ScreenLayoutCalculator.heightRatioFromPixels(primaryScreen, 552)
		assertEquals(0.5, ratio, 0.001)

		val tooShortRatio = ScreenLayoutCalculator.heightRatioFromPixels(primaryScreen, 10)
		assertTrue(tooShortRatio >= ScreenLayoutCalculator.MIN_HEIGHT_RATIO)

		val tooTallRatio = ScreenLayoutCalculator.heightRatioFromPixels(primaryScreen, 9999)
		assertEquals(1.0, tooTallRatio, 0.0001)
	}

	@Test
	fun minimumDraggedHeightMatchesReopenedHeightOnTallHighResDisplays() {
		val screen1440p = ScreenInfo(
			index = 0,
			id = "\\Display1440",
			primary = true,
			x = 0,
			y = 0,
			width = 2560,
			height = 1440,
			usableX = 0,
			usableY = 0,
			usableWidth = 2560,
			usableHeight = 1440,
			scaleX = 1.0,
			scaleY = 1.0,
		)
		val screen4k = ScreenInfo(
			index = 1,
			id = "\\Display4K",
			primary = false,
			x = 2560,
			y = 0,
			width = 3840,
			height = 2160,
			usableX = 2560,
			usableY = 0,
			usableWidth = 3840,
			usableHeight = 2160,
			scaleX = 1.0,
			scaleY = 1.0,
		)

		val min1440 = ScreenLayoutCalculator.clampWindowHeight(screen1440p, 10)
		assertEquals(216, min1440)
		assertEquals(
			min1440,
			ScreenLayoutCalculator.computeDropDownBounds(
				screen1440p,
				ScreenLayoutCalculator.heightRatioFromPixels(screen1440p, min1440),
			).height,
		)

		val min4k = ScreenLayoutCalculator.clampWindowHeight(screen4k, 10)
		assertEquals(324, min4k)
		assertEquals(
			min4k,
			ScreenLayoutCalculator.computeDropDownBounds(
				screen4k,
				ScreenLayoutCalculator.heightRatioFromPixels(screen4k, min4k),
			).height,
		)
	}

	@Test
	fun screenMatcherHandlesExactUniqueIdDuplicateX11IdsAndRenumberedWindowsDisplays() {
		val screens = listOf(leftScreen, primaryScreen, rightScreen)

		// 1. Exact ID + bounds match
		assertEquals(leftScreen, ScreenMatcher.findMatch(leftScreen.fingerprint, screens))

		// 2. Unique ID survives resolution/arrangement change
		val resizedPrimary = ScreenFingerprint("\\Display0", 0, 0, 2560, 1440)
		assertEquals(primaryScreen, ScreenMatcher.findMatch(resizedPrimary, screens))

		// 3. Exact geometry survives Windows \DisplayN renumbering
		val renumberedRight = ScreenFingerprint("\\Display9", 2048, 0, 1920, 1080)
		assertEquals(rightScreen, ScreenMatcher.findMatch(renumberedRight, screens))

		// 4. Duplicate X11 ":0.0" IDs disambiguated by geometry
		val x11Left = leftScreen.copy(id = ":0.0")
		val x11Right = rightScreen.copy(id = ":0.0")
		val x11Match = ScreenMatcher.findMatch(
			ScreenFingerprint(":0.0", 2048, 0, 1920, 1080),
			listOf(x11Left, x11Right),
		)
		assertEquals(x11Right, x11Match)

		// 5. Disconnected monitor returns null
		val disconnected = ScreenFingerprint("\\Display99", 5000, 0, 3840, 2160)
		assertNull(ScreenMatcher.findMatch(disconnected, screens))
	}

	@Test
	fun screenMatcherReturnsNullWhenX11OrRenumberedWindowsMonitorIsUnplugged() {
		// (a) Unplugging one of two X11 ":0.0" displays must return null (not false-match the remaining ":0.0" output)
		val x11Primary = primaryScreen.copy(id = ":0.0", width = 1920, height = 1080)
		val x11External = rightScreen.copy(id = ":0.0", x = 1920, y = 0, width = 1920, height = 1080)
		assertEquals(x11External, ScreenMatcher.findMatch(x11External.fingerprint, listOf(x11Primary, x11External)))
		assertNull(
			"Unplugged X11 :0.0 monitor must not match remaining :0.0 monitor",
			ScreenMatcher.findMatch(x11External.fingerprint, listOf(x11Primary)),
		)

		// (b) Unplugging a Windows monitor when another monitor with different geometry is renumbered to its ID
		val renumberedRightAsDisplay1 = rightScreen.copy(id = "\\Display1")
		assertNull(
			"Unplugged Windows monitor must not false-match unrelated monitor renumbered to same ID",
			ScreenMatcher.findMatch(leftScreen.fingerprint, listOf(primaryScreen, renumberedRightAsDisplay1)),
		)
	}

	@Test
	fun findScreenForPointSupportsNegativeCoordinatesAndBoundaryFallback() {
		val screens = listOf(leftScreen, primaryScreen, rightScreen)
		assertEquals(leftScreen, AwtScreenProvider.findScreenForPoint(screens, -1000, 500))
		assertEquals(primaryScreen, AwtScreenProvider.findScreenForPoint(screens, 500, 500))
		assertEquals(rightScreen, AwtScreenProvider.findScreenForPoint(screens, 2500, 500))

		// Slightly outside top-left of leftScreen -> nearest screen is leftScreen
		assertEquals(leftScreen, AwtScreenProvider.findScreenForPoint(screens, -2060, 170))
	}

	@Test
	fun enumKeyParsingAndAliasesWork() {
		assertEquals(ScreenMode.CURSOR, ScreenMode.fromKey("cursor"))
		assertEquals(ScreenMode.PRIMARY, ScreenMode.fromKey("PRIMARY"))
		assertEquals(ScreenMode.CHOSEN, ScreenMode.fromKey("chosen"))
		assertEquals(ScreenMode.CHOSEN, ScreenMode.fromKey("pinned"))
		assertNull(ScreenMode.fromKey("invalid"))

		assertEquals(CursorVisibleBehavior.STRICT_TOGGLE, CursorVisibleBehavior.fromKey("strict-toggle"))
		assertEquals(CursorVisibleBehavior.SUMMON_OR_HIDE, CursorVisibleBehavior.fromKey("summon-or-hide"))
		assertNull(CursorVisibleBehavior.fromKey("unknown"))

		assertEquals(ChosenScreenFallback.PRIMARY, ChosenScreenFallback.fromKey("primary"))
		assertEquals(ChosenScreenFallback.CURSOR, ChosenScreenFallback.fromKey("cursor"))
		assertNull(ChosenScreenFallback.fromKey("other"))
	}

	@Test
	fun fingerprintJsonRoundTripRejectsInvalidObjects() {
		val fp = leftScreen.fingerprint
		val parsed = ScreenFingerprint.fromJson(fp.toJson())
		assertNotNull(parsed)
		assertEquals(fp, parsed)

		assertFalse(ScreenBounds(0, 0, 100, 100).contains(100, 50))
		assertTrue(ScreenBounds(0, 0, 100, 100).contains(99, 50))
	}
}
