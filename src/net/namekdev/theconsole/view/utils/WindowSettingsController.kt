package net.namekdev.theconsole.view.utils

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import java.util.concurrent.CopyOnWriteArrayList
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor
import net.namekdev.theconsole.view.hotkey.GlobalHotkey
import net.namekdev.theconsole.view.screen.ChosenScreenFallback
import net.namekdev.theconsole.view.screen.CursorVisibleBehavior
import net.namekdev.theconsole.view.screen.ScreenFingerprint
import net.namekdev.theconsole.view.screen.ScreenInfo
import net.namekdev.theconsole.view.screen.ScreenLayoutCalculator
import net.namekdev.theconsole.view.screen.ScreenMatcher
import net.namekdev.theconsole.view.screen.ScreenMode

class WindowSettingsController @JvmOverloads constructor(
	viewSettings: ISectionAccessor? = null,
) {
	private data class ScreenHeightEntry(
		val screen: ScreenFingerprint,
		val heightRatio: Double,
	)

	private val storage: ISectionAccessor? = viewSettings?.getSection(WINDOW_SECTION_KEY, true)
	private val lock = Any()
	private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

	private var _opacity: Float = DEFAULT_OPACITY
	private var _screenMode: ScreenMode = DEFAULT_SCREEN_MODE
	private var _cursorVisibleBehavior: CursorVisibleBehavior = DEFAULT_CURSOR_VISIBLE_BEHAVIOR
	private var _chosenScreenFallback: ChosenScreenFallback = DEFAULT_CHOSEN_SCREEN_FALLBACK
	private var _chosenScreen: ScreenFingerprint? = null
	private var _globalHotkey: GlobalHotkey = GlobalHotkey.DEFAULT
	private val screenHeights = mutableListOf<ScreenHeightEntry>()

	init {
		loadFromStorage()
	}

	val opacity: Float
		get() = synchronized(lock) { _opacity }

	val screenMode: ScreenMode
		get() = synchronized(lock) { _screenMode }

	val cursorVisibleBehavior: CursorVisibleBehavior
		get() = synchronized(lock) { _cursorVisibleBehavior }

	val chosenScreenFallback: ChosenScreenFallback
		get() = synchronized(lock) { _chosenScreenFallback }

	val chosenScreen: ScreenFingerprint?
		get() = synchronized(lock) { _chosenScreen }

	val globalHotkey: GlobalHotkey
		get() = synchronized(lock) { _globalHotkey }

	fun addChangeListener(listener: () -> Unit): AutoCloseable {
		changeListeners.add(listener)
		return AutoCloseable { changeListeners.remove(listener) }
	}

	fun setOpacity(value: Float): Boolean {
		val clamped = clampOpacity(value)
		val changed = synchronized(lock) {
			if (_opacity == clamped) return false
			_opacity = clamped
			writeToStorageRootLocked()
			true
		}
		if (changed) {
			flushStorage()
			notifyListeners()
		}
		return changed
	}

	fun setScreenMode(mode: ScreenMode): Boolean {
		val changed = synchronized(lock) {
			if (_screenMode == mode) return false
			_screenMode = mode
			writeToStorageRootLocked()
			true
		}
		if (changed) {
			flushStorage()
			notifyListeners()
		}
		return changed
	}

	fun setCursorVisibleBehavior(behavior: CursorVisibleBehavior): Boolean {
		val changed = synchronized(lock) {
			if (_cursorVisibleBehavior == behavior) return false
			_cursorVisibleBehavior = behavior
			writeToStorageRootLocked()
			true
		}
		if (changed) {
			flushStorage()
			notifyListeners()
		}
		return changed
	}

	fun setChosenScreenFallback(fallback: ChosenScreenFallback): Boolean {
		val changed = synchronized(lock) {
			if (_chosenScreenFallback == fallback) return false
			_chosenScreenFallback = fallback
			writeToStorageRootLocked()
			true
		}
		if (changed) {
			flushStorage()
			notifyListeners()
		}
		return changed
	}

	fun setChosenScreen(screen: ScreenFingerprint?): Boolean {
		val changed = synchronized(lock) {
			if (_chosenScreen == screen) return false
			_chosenScreen = screen
			writeToStorageRootLocked()
			true
		}
		if (changed) {
			flushStorage()
			notifyListeners()
		}
		return changed
	}

	fun setGlobalHotkey(hotkey: GlobalHotkey): Boolean {
		if (!hotkey.isValid()) return false
		val changed = synchronized(lock) {
			if (_globalHotkey == hotkey) return false
			_globalHotkey = hotkey
			writeToStorageRootLocked()
			true
		}
		if (changed) {
			flushStorage()
			notifyListeners()
		}
		return changed
	}

	private fun findHeightEntryIndexLocked(fp: ScreenFingerprint): Int {
		// 1. Exact ID + bounds match
		val exactIdx = screenHeights.indexOfFirst { it.screen == fp }
		if (exactIdx >= 0) return exactIdx

		// 2. Exact bounds match (e.g., Windows display renumbering)
		val boundsIdx = screenHeights.indexOfFirst { ScreenMatcher.matchesSameMonitor(it.screen, fp) }
		if (boundsIdx >= 0) return boundsIdx

		// 3. Unique non-generic ID match with compatible geometry (survives resolution/scaling tweaks
		// without leaking across shared X11 ":0.0" IDs or matching an unrelated display)
		if (!ScreenMatcher.isGenericDisplayId(fp.id)) {
			val idIndices = screenHeights.indices.filter { screenHeights[it].screen.id == fp.id }
			if (idIndices.size == 1 && ScreenMatcher.hasCompatibleGeometry(screenHeights[idIndices[0]].screen, fp)) {
				return idIndices[0]
			}
		}
		return -1
	}

	fun getHeightRatio(screen: ScreenInfo): Double = synchronized(lock) {
		val idx = findHeightEntryIndexLocked(screen.fingerprint)
		if (idx >= 0) screenHeights[idx].heightRatio else ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO
	}

	fun setHeightRatio(screen: ScreenInfo, ratio: Double): Boolean {
		val clamped = ScreenLayoutCalculator.clampHeightRatio(ratio)
		val fp = screen.fingerprint
		val changed = synchronized(lock) {
			val existingIndex = findHeightEntryIndexLocked(fp)
			if (existingIndex >= 0) {
				val existing = screenHeights[existingIndex]
				if (existing.screen == fp && kotlin.math.abs(existing.heightRatio - clamped) < 1e-4) {
					return false
				}
				screenHeights[existingIndex] = ScreenHeightEntry(fp, clamped)
			} else {
				screenHeights.add(ScreenHeightEntry(fp, clamped))
			}
			writeToStorageRootLocked()
			true
		}
		if (changed) {
			flushStorage()
			notifyListeners()
		}
		return changed
	}

	fun resetHeightRatio(screen: ScreenInfo): Boolean {
		val fp = screen.fingerprint
		val changed = synchronized(lock) {
			val existingIndex = findHeightEntryIndexLocked(fp)
			if (existingIndex < 0) return false
			screenHeights.removeAt(existingIndex)
			writeToStorageRootLocked()
			true
		}
		if (changed) {
			flushStorage()
			notifyListeners()
		}
		return changed
	}

	fun resetDefaults() {
		synchronized(lock) {
			_opacity = DEFAULT_OPACITY
			_screenMode = DEFAULT_SCREEN_MODE
			_cursorVisibleBehavior = DEFAULT_CURSOR_VISIBLE_BEHAVIOR
			_chosenScreenFallback = DEFAULT_CHOSEN_SCREEN_FALLBACK
			_chosenScreen = null
			_globalHotkey = GlobalHotkey.DEFAULT
			screenHeights.clear()
			writeToStorageRootLocked()
		}
		flushStorage()
		notifyListeners()
	}

	private inline fun safeParseField(block: () -> Unit) {
		try {
			block()
		} catch (_: RuntimeException) {
			// Keep safe default for this field without aborting remaining fields
		}
	}

	private fun loadFromStorage() {
		val section = storage ?: return
		synchronized(lock) {
			section.withRootLocked { root ->
				safeParseField {
					root.get(OPACITY_KEY)?.let { value ->
						when {
							value.isNumber -> _opacity = clampOpacity(value.asFloat())
							value.isString -> value.asString().trim().toFloatOrNull()?.let { _opacity = clampOpacity(it) }
						}
					}
				}

				safeParseField {
					root.get(SCREEN_MODE_KEY)?.takeIf { it.isString }?.asString()?.let { key ->
						ScreenMode.fromKey(key)?.let { _screenMode = it }
					}
				}

				safeParseField {
					root.get(CURSOR_VISIBLE_BEHAVIOR_KEY)?.takeIf { it.isString }?.asString()?.let { key ->
						CursorVisibleBehavior.fromKey(key)?.let { _cursorVisibleBehavior = it }
					}
				}

				safeParseField {
					root.get(CHOSEN_SCREEN_FALLBACK_KEY)?.takeIf { it.isString }?.asString()?.let { key ->
						ChosenScreenFallback.fromKey(key)?.let { _chosenScreenFallback = it }
					}
				}

				safeParseField {
					root.get(CHOSEN_SCREEN_KEY)?.takeIf { it.isObject }?.asObject()?.let { obj ->
						_chosenScreen = ScreenFingerprint.fromJson(obj)
					}
				}

				safeParseField {
					root.get(GLOBAL_HOTKEY_KEY)?.takeIf { it.isObject }?.asObject()?.let { obj ->
						GlobalHotkey.fromJson(obj)?.let { _globalHotkey = it }
					}
				}

				screenHeights.clear()
				safeParseField {
					root.get(SCREEN_HEIGHTS_KEY)?.takeIf { it.isArray }?.asArray()?.forEach { item ->
						safeParseField {
							if (item.isObject) {
								val obj = item.asObject()
								val fp = ScreenFingerprint.fromJson(obj.get("screen")?.takeIf { it.isObject }?.asObject())
								val ratioVal = obj.get("heightRatio")
								if (fp != null && ratioVal != null && ratioVal.isNumber) {
									screenHeights.add(
										ScreenHeightEntry(
											screen = fp,
											heightRatio = ScreenLayoutCalculator.clampHeightRatio(ratioVal.asDouble()),
										)
									)
								}
							}
						}
					}
				}
			}
		}
	}

	private fun writeToStorageRootLocked() {
		val section = storage ?: return
		val heightsArr = Json.array()
		for (entry in screenHeights) {
			heightsArr.add(
				Json.`object`()
					.add("screen", entry.screen.toJson())
					.add("heightRatio", entry.heightRatio)
			)
		}
		val chosenJson = _chosenScreen?.toJson()
		val hotkeyJson = _globalHotkey.toJson()
		val opacityVal = _opacity
		val screenModeKey = _screenMode.key
		val cursorBehaviorKey = _cursorVisibleBehavior.key
		val fallbackKey = _chosenScreenFallback.key

		section.withRootLocked { root ->
			root.set(OPACITY_KEY, opacityVal)
			root.set(SCREEN_MODE_KEY, screenModeKey)
			root.set(CURSOR_VISIBLE_BEHAVIOR_KEY, cursorBehaviorKey)
			root.set(CHOSEN_SCREEN_FALLBACK_KEY, fallbackKey)
			if (chosenJson != null) {
				root.set(CHOSEN_SCREEN_KEY, chosenJson)
			} else {
				root.remove(CHOSEN_SCREEN_KEY)
			}
			root.set(GLOBAL_HOTKEY_KEY, hotkeyJson)
			root.set(SCREEN_HEIGHTS_KEY, heightsArr)
		}
	}

	private fun flushStorage() {
		storage?.save()
	}

	private fun notifyListeners() {
		changeListeners.forEach { listener ->
			try {
				listener()
			} catch (_: Exception) {
			}
		}
	}

	companion object {
		const val WINDOW_SECTION_KEY = "window"
		const val OPACITY_KEY = "opacity"
		const val SCREEN_MODE_KEY = "screenMode"
		const val CURSOR_VISIBLE_BEHAVIOR_KEY = "cursorVisibleBehavior"
		const val CHOSEN_SCREEN_FALLBACK_KEY = "chosenScreenFallback"
		const val CHOSEN_SCREEN_KEY = "chosenScreen"
		const val SCREEN_HEIGHTS_KEY = "screenHeights"
		const val GLOBAL_HOTKEY_KEY = "globalHotkey"

		const val DEFAULT_OPACITY = 0.85f
		const val MIN_OPACITY = 0.20f
		const val MAX_OPACITY = 1.00f

		val DEFAULT_SCREEN_MODE = ScreenMode.CURSOR
		val DEFAULT_CURSOR_VISIBLE_BEHAVIOR = CursorVisibleBehavior.STRICT_TOGGLE
		val DEFAULT_CHOSEN_SCREEN_FALLBACK = ChosenScreenFallback.PRIMARY

		fun clampOpacity(opacity: Float): Float {
			if (opacity.isNaN() || opacity.isInfinite()) return DEFAULT_OPACITY
			return opacity.coerceIn(MIN_OPACITY, MAX_OPACITY)
		}
	}
}
