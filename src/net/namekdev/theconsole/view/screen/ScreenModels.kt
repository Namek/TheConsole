package net.namekdev.theconsole.view.screen

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import kotlin.math.roundToInt

data class ScreenBounds(
	val x: Int,
	val y: Int,
	val width: Int,
	val height: Int,
) {
	val right: Int
		get() = x + width

	val bottom: Int
		get() = y + height

	val centerX: Int
		get() = x + width / 2

	val centerY: Int
		get() = y + height / 2

	fun contains(px: Int, py: Int): Boolean =
		px >= x && px < right && py >= y && py < bottom
}

data class ScreenFingerprint(
	val id: String,
	val x: Int,
	val y: Int,
	val width: Int,
	val height: Int,
) {
	fun toJson(): JsonObject = Json.`object`()
		.add("id", id)
		.add("x", x)
		.add("y", y)
		.add("width", width)
		.add("height", height)

	fun describe(): String = "$id (${width}x${height} at $x,$y)"

	companion object {
		fun fromJson(obj: JsonObject?): ScreenFingerprint? {
			if (obj == null) return null
			val idVal = obj.get("id") ?: return null
			val xVal = obj.get("x") ?: return null
			val yVal = obj.get("y") ?: return null
			val wVal = obj.get("width") ?: return null
			val hVal = obj.get("height") ?: return null
			if (!idVal.isString || !xVal.isNumber || !yVal.isNumber || !wVal.isNumber || !hVal.isNumber) {
				return null
			}
			val x = parseIntOrNull(xVal) ?: return null
			val y = parseIntOrNull(yVal) ?: return null
			val w = parseIntOrNull(wVal) ?: return null
			val h = parseIntOrNull(hVal) ?: return null
			if (w <= 0 || h <= 0) return null
			return ScreenFingerprint(
				id = idVal.asString(),
				x = x,
				y = y,
				width = w,
				height = h,
			)
		}

		private fun parseIntOrNull(value: com.eclipsesource.json.JsonValue): Int? = try {
			value.asInt()
		} catch (_: NumberFormatException) {
			null
		} catch (_: UnsupportedOperationException) {
			null
		}
	}
}

data class ScreenInfo(
	val index: Int,
	val id: String,
	val primary: Boolean,
	val x: Int,
	val y: Int,
	val width: Int,
	val height: Int,
	val usableX: Int,
	val usableY: Int,
	val usableWidth: Int,
	val usableHeight: Int,
	val scaleX: Double,
	val scaleY: Double,
) {
	val bounds: ScreenBounds
		get() = ScreenBounds(x, y, width, height)

	val usableBounds: ScreenBounds
		get() = ScreenBounds(usableX, usableY, usableWidth, usableHeight)

	val fingerprint: ScreenFingerprint
		get() = ScreenFingerprint(id, x, y, width, height)

	val scalePercent: Int
		get() = (scaleX * 100.0).roundToInt()

	fun displayLabel(): String {
		val primaryTag = if (primary) " (Primary)" else ""
		return "Screen ${index + 1}$primaryTag — ${width}×${height} @ ${scalePercent}%"
	}

	fun summaryLine(isActive: Boolean = false, isChosen: Boolean = false, heightRatio: Double? = null): String {
		val tags = mutableListOf<String>()
		if (primary) tags.add("primary")
		if (isActive) tags.add("active")
		if (isChosen) tags.add("chosen")
		val tagStr = if (tags.isNotEmpty()) " [${tags.joinToString(", ")}]" else ""
		val heightStr = if (heightRatio != null) ", height ${(heightRatio * 100.0).roundToInt()}%" else ""
		return "#$index$tagStr $id ${width}x${height} @ ${scalePercent}% (usable ${usableX},${usableY} ${usableWidth}x${usableHeight}$heightStr)"
	}
}

enum class ScreenMode(val key: String) {
	CURSOR("cursor"),
	PRIMARY("primary"),
	CHOSEN("chosen");

	companion object {
		fun fromKey(value: String?): ScreenMode? = when (value?.trim()?.lowercase()) {
			"cursor" -> CURSOR
			"primary" -> PRIMARY
			"chosen", "pinned", "fixed" -> CHOSEN
			else -> null
		}
	}
}

enum class CursorVisibleBehavior(val key: String) {
	STRICT_TOGGLE("strict-toggle"),
	SUMMON_OR_HIDE("summon-or-hide");

	companion object {
		fun fromKey(value: String?): CursorVisibleBehavior? = when (value?.trim()?.lowercase()) {
			"strict-toggle", "strict", "toggle", "hide" -> STRICT_TOGGLE
			"summon-or-hide", "summon", "relocate" -> SUMMON_OR_HIDE
			else -> null
		}
	}
}

enum class ChosenScreenFallback(val key: String) {
	PRIMARY("primary"),
	CURSOR("cursor");

	companion object {
		fun fromKey(value: String?): ChosenScreenFallback? = when (value?.trim()?.lowercase()) {
			"primary" -> PRIMARY
			"cursor" -> CURSOR
			else -> null
		}
	}
}

object ScreenMatcher {
	private val GENERIC_X11_DISPLAY_ID = Regex("^:\\d+\\.\\d+$")

	internal fun isGenericDisplayId(id: String): Boolean {
		val trimmed = id.trim()
		return trimmed.isEmpty() ||
			trimmed.equals("Display", ignoreCase = true) ||
			GENERIC_X11_DISPLAY_ID.matches(trimmed)
	}

	internal fun hasCompatibleGeometry(a: ScreenFingerprint, b: ScreenFingerprint): Boolean =
		(a.x == b.x && a.y == b.y) || (a.width == b.width && a.height == b.height)

	fun findMatch(fingerprint: ScreenFingerprint?, screens: List<ScreenInfo>): ScreenInfo? {
		if (fingerprint == null || screens.isEmpty()) return null

		// 1. Exact ID + exact geometry match
		screens.firstOrNull { s ->
			s.id == fingerprint.id &&
				s.x == fingerprint.x &&
				s.y == fingerprint.y &&
				s.width == fingerprint.width &&
				s.height == fingerprint.height
		}?.let { return it }

		// 2. Exact geometry match (survives Windows \DisplayN renumbering without false-matching unrelated monitors)
		screens.firstOrNull { s ->
			s.x == fingerprint.x &&
				s.y == fingerprint.y &&
				s.width == fingerprint.width &&
				s.height == fingerprint.height
		}?.let { return it }

		// 3. Unique non-generic ID fallback with compatible geometry (survives resolution/DPI or origin tweaks
		// without false-matching an unrelated monitor after unplugging/renumbering or shared X11 ":0.0" IDs)
		if (!isGenericDisplayId(fingerprint.id)) {
			val idMatches = screens.filter { it.id == fingerprint.id }
			if (idMatches.size == 1 && hasCompatibleGeometry(idMatches[0].fingerprint, fingerprint)) {
				return idMatches[0]
			}
		}

		return null
	}

	fun matchesSameMonitor(a: ScreenFingerprint, b: ScreenFingerprint): Boolean =
		a.x == b.x && a.y == b.y && a.width == b.width && a.height == b.height
}

object ScreenLayoutCalculator {
	const val DEFAULT_HEIGHT_RATIO = 0.40
	const val MIN_HEIGHT_RATIO = 0.15
	const val MAX_HEIGHT_RATIO = 1.0
	const val MIN_WINDOW_HEIGHT_PX = 160

	fun clampHeightRatio(ratio: Double): Double {
		if (ratio.isNaN() || ratio.isInfinite()) return DEFAULT_HEIGHT_RATIO
		return ratio.coerceIn(MIN_HEIGHT_RATIO, MAX_HEIGHT_RATIO)
	}

	fun computeDropDownBounds(screen: ScreenInfo, heightRatio: Double): ScreenBounds {
		val usable = screen.usableBounds
		val safeWidth = usable.width.coerceAtLeast(1)
		val safeUsableHeight = usable.height.coerceAtLeast(1)
		val clampedRatio = clampHeightRatio(heightRatio)
		val minPx = minWindowHeightPx(safeUsableHeight)
		val height = (safeUsableHeight * clampedRatio).roundToInt().coerceIn(minPx, safeUsableHeight)
		return ScreenBounds(
			x = usable.x,
			y = usable.y,
			width = safeWidth,
			height = height,
		)
	}

	fun clampWindowHeight(screen: ScreenInfo, desiredHeightPx: Int): Int {
		val usableHeight = screen.usableHeight.coerceAtLeast(1)
		val minPx = minWindowHeightPx(usableHeight)
		return desiredHeightPx.coerceIn(minPx, usableHeight)
	}

	private fun minWindowHeightPx(usableHeight: Int): Int {
		val safeUsableHeight = usableHeight.coerceAtLeast(1)
		val ratioMinPx = (safeUsableHeight * MIN_HEIGHT_RATIO).roundToInt()
		return minOf(maxOf(MIN_WINDOW_HEIGHT_PX, ratioMinPx), safeUsableHeight)
	}

	fun heightRatioFromPixels(screen: ScreenInfo, heightPx: Int): Double {
		val usableHeight = screen.usableHeight.coerceAtLeast(1)
		val clampedPx = clampWindowHeight(screen, heightPx)
		return clampHeightRatio(clampedPx.toDouble() / usableHeight.toDouble())
	}
}
