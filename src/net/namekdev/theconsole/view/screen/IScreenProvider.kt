package net.namekdev.theconsole.view.screen

import java.awt.GraphicsConfiguration
import java.awt.GraphicsDevice
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Toolkit
import kotlin.math.abs

interface IScreenProvider {
	fun getScreens(): List<ScreenInfo>
	fun getPrimaryScreen(): ScreenInfo? {
		val screens = getScreens()
		return screens.firstOrNull { it.primary } ?: screens.firstOrNull()
	}
	fun getCursorLocation(): Point?
	fun getCursorScreen(): ScreenInfo?
	fun getCursorScreen(screens: List<ScreenInfo>): ScreenInfo? {
		if (screens.isEmpty()) return null
		val loc = getCursorLocation() ?: return null
		return AwtScreenProvider.findScreenForPoint(screens, loc.x, loc.y)
	}
	fun getScreenAt(x: Int, y: Int): ScreenInfo?
	fun getGraphicsConfiguration(screen: ScreenInfo): GraphicsConfiguration? = null
}

class AwtScreenProvider : IScreenProvider {
	private data class DeviceEntry(
		val device: GraphicsDevice,
		val gc: GraphicsConfiguration,
		val info: ScreenInfo,
	)

	override fun getScreens(): List<ScreenInfo> = queryDeviceEntries().map { it.info }

	override fun getCursorLocation(): Point? = try {
		MouseInfo.getPointerInfo()?.location
	} catch (_: Exception) {
		null
	}

	override fun getCursorScreen(): ScreenInfo? = getCursorScreen(getScreens())

	override fun getCursorScreen(screens: List<ScreenInfo>): ScreenInfo? {
		if (screens.isEmpty()) return null

		val pointerInfo = try {
			MouseInfo.getPointerInfo()
		} catch (_: Exception) {
			null
		} ?: return null

		// Prefer direct GraphicsDevice match (most reliable across mixed-DPI boundaries on Windows/macOS)
		val pointerDevice = pointerInfo.device
		if (pointerDevice != null) {
			val deviceId = pointerDevice.iDstring ?: "Display"
			val bounds = try {
				pointerDevice.defaultConfiguration?.bounds
			} catch (_: Exception) {
				null
			}
			if (bounds != null) {
				val fp = ScreenFingerprint(deviceId, bounds.x, bounds.y, bounds.width, bounds.height)
				ScreenMatcher.findMatch(fp, screens)?.let { return it }
			}
			val matchingById = screens.filter { it.id == deviceId }
			if (matchingById.size == 1) {
				return matchingById[0]
			}
		}

		val loc = pointerInfo.location ?: return null
		return findScreenForPoint(screens, loc.x, loc.y)
	}

	override fun getScreenAt(x: Int, y: Int): ScreenInfo? {
		val screens = getScreens()
		if (screens.isEmpty()) return null
		return findScreenForPoint(screens, x, y)
	}

	override fun getGraphicsConfiguration(screen: ScreenInfo): GraphicsConfiguration? {
		if (GraphicsEnvironment.isHeadless()) {
			return null
		}

		val devices = try {
			GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
		} catch (_: Exception) {
			return null
		}

		val candidates = devices.mapNotNull { device ->
			val gc = try {
				device.defaultConfiguration
			} catch (_: Exception) {
				null
			} ?: return@mapNotNull null
			val bounds = gc.bounds
			val fp = ScreenFingerprint(
				id = device.iDstring ?: "Display",
				x = bounds.x,
				y = bounds.y,
				width = bounds.width,
				height = bounds.height,
			)
			Pair(fp, gc)
		}
		if (candidates.isEmpty()) return null

		val target = screen.fingerprint
		// Tier 1: exact ID + geometry
		candidates.firstOrNull { it.first == target }?.let { return it.second }
		// Tier 2: exact geometry
		candidates.firstOrNull {
			it.first.x == target.x && it.first.y == target.y &&
				it.first.width == target.width && it.first.height == target.height
		}?.let { return it.second }
		// Tier 3: unique ID match
		val idMatches = candidates.filter { it.first.id == target.id }
		if (idMatches.size == 1) {
			return idMatches[0].second
		}
		return null
	}

	private fun queryDeviceEntries(): List<DeviceEntry> {
		if (GraphicsEnvironment.isHeadless()) {
			return emptyList()
		}

		val ge = GraphicsEnvironment.getLocalGraphicsEnvironment()
		val devices = try {
			ge.screenDevices
		} catch (_: Exception) {
			return emptyList()
		}
		val defaultDevice = try {
			ge.defaultScreenDevice
		} catch (_: Exception) {
			devices.firstOrNull()
		}
		val toolkit = Toolkit.getDefaultToolkit()

		val raw = devices.mapNotNull { device ->
			val gc = try {
				device.defaultConfiguration
			} catch (_: Exception) {
				null
			} ?: return@mapNotNull null

			val bounds = gc.bounds
			val insets = try {
				toolkit.getScreenInsets(gc)
			} catch (_: Exception) {
				Insets(0, 0, 0, 0)
			}

			val safeTop = insets.top.coerceAtLeast(0)
			val safeLeft = insets.left.coerceAtLeast(0)
			val safeBottom = insets.bottom.coerceAtLeast(0)
			val safeRight = insets.right.coerceAtLeast(0)

			var usableX = bounds.x + safeLeft
			var usableY = bounds.y + safeTop
			var usableWidth = bounds.width - safeLeft - safeRight
			var usableHeight = bounds.height - safeTop - safeBottom

			// Guard against bogus X11 multi-monitor insets that exceed display bounds
			if (usableWidth < MIN_VALID_USABLE_WIDTH || usableHeight < MIN_VALID_USABLE_HEIGHT) {
				usableX = bounds.x
				usableY = bounds.y
				usableWidth = bounds.width
				usableHeight = bounds.height
			}

			val tx = try {
				gc.defaultTransform
			} catch (_: Exception) {
				null
			}
			val scaleX = tx?.scaleX?.takeIf { it > 0.0 && !it.isNaN() } ?: 1.0
			val scaleY = tx?.scaleY?.takeIf { it > 0.0 && !it.isNaN() } ?: 1.0

			val info = ScreenInfo(
				index = 0,
				id = device.iDstring ?: "Display",
				primary = (device == defaultDevice),
				x = bounds.x,
				y = bounds.y,
				width = bounds.width,
				height = bounds.height,
				usableX = usableX,
				usableY = usableY,
				usableWidth = usableWidth,
				usableHeight = usableHeight,
				scaleX = scaleX,
				scaleY = scaleY,
			)
			DeviceEntry(device, gc, info)
		}

		// Deterministic spatial ordering: left-to-right, top-to-bottom, then ID
		val sorted = raw.sortedWith(
			compareBy<DeviceEntry>({ it.info.x }, { it.info.y }, { it.info.id })
		)
		return sorted.mapIndexed { idx, entry ->
			entry.copy(info = entry.info.copy(index = idx))
		}
	}

	companion object {
		private const val MIN_VALID_USABLE_WIDTH = 200
		private const val MIN_VALID_USABLE_HEIGHT = 150

		fun findScreenForPoint(screens: List<ScreenInfo>, x: Int, y: Int): ScreenInfo? {
			if (screens.isEmpty()) return null
			screens.firstOrNull { it.bounds.contains(x, y) }?.let { return it }

			// Fallback to nearest screen if point sits on a virtual seam or slightly outside due to DPI rounding
			return screens.minByOrNull { screen ->
				val dx = when {
					x < screen.x -> screen.x - x
					x >= screen.x + screen.width -> x - (screen.x + screen.width - 1)
					else -> 0
				}
				val dy = when {
					y < screen.y -> screen.y - y
					y >= screen.y + screen.height -> y - (screen.y + screen.height - 1)
					else -> 0
				}
				dx + dy + abs(screen.bounds.centerX - x) / 10000
			}
		}
	}
}
