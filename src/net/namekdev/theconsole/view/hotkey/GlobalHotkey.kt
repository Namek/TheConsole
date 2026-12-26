package net.namekdev.theconsole.view.hotkey

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.utils.PathUtils

data class GlobalHotkey(
	val keyCode: Int,
	val ctrl: Boolean,
	val alt: Boolean,
	val shift: Boolean,
	val meta: Boolean,
) {
	fun matches(evt: NativeKeyEvent): Boolean {
		if (evt.keyCode != keyCode) {
			return false
		}
		val mods = evt.modifiers
		val hasCtrl = (mods and NativeKeyEvent.CTRL_MASK) != 0
		val hasAlt = (mods and NativeKeyEvent.ALT_MASK) != 0
		val hasShift = (mods and NativeKeyEvent.SHIFT_MASK) != 0
		val hasMeta = (mods and NativeKeyEvent.META_MASK) != 0
		return hasCtrl == ctrl && hasAlt == alt && hasShift == shift && hasMeta == meta
	}

	fun displayString(isMac: Boolean = PathUtils.IS_MAC): String {
		val parts = mutableListOf<String>()
		if (ctrl) parts.add("Ctrl")
		if (alt) parts.add(if (isMac) "Option" else "Alt")
		if (shift) parts.add("Shift")
		if (meta) parts.add(if (isMac) "Cmd" else "Super")
		parts.add(HotkeyKeyMapper.nativeKeyName(keyCode))
		return parts.joinToString("+")
	}

	fun isValid(): Boolean {
		if (!HotkeyKeyMapper.isSupportedNativeKey(keyCode)) {
			return false
		}
		val hasModifier = ctrl || alt || shift || meta
		return hasModifier || HotkeyKeyMapper.isFunctionKey(keyCode)
	}

	fun toJson(): JsonObject = Json.`object`()
		.add("keyCode", keyCode)
		.add("ctrl", ctrl)
		.add("alt", alt)
		.add("shift", shift)
		.add("meta", meta)

	companion object {
		val DEFAULT = GlobalHotkey(
			keyCode = NativeKeyEvent.VC_BACKQUOTE,
			ctrl = true,
			alt = false,
			shift = false,
			meta = false,
		)

		fun fromJson(obj: JsonObject?): GlobalHotkey? {
			if (obj == null) return null
			val keyCodeVal = obj.get("keyCode") ?: return null
			if (!keyCodeVal.isNumber) return null
			val keyCode = try {
				keyCodeVal.asInt()
			} catch (_: NumberFormatException) {
				return null
			} catch (_: UnsupportedOperationException) {
				return null
			}
			val ctrl = obj.get("ctrl")?.takeIf { it.isBoolean }?.asBoolean() ?: false
			val alt = obj.get("alt")?.takeIf { it.isBoolean }?.asBoolean() ?: false
			val shift = obj.get("shift")?.takeIf { it.isBoolean }?.asBoolean() ?: false
			val meta = obj.get("meta")?.takeIf { it.isBoolean }?.asBoolean() ?: false
			val candidate = GlobalHotkey(keyCode, ctrl, alt, shift, meta)
			return if (candidate.isValid()) candidate else null
		}
	}
}

object HotkeyKeyMapper {
	private data class KeyMapping(
		val fxCode: KeyCode,
		val nativeCode: Int,
		val label: String,
		val isFunction: Boolean = false,
	)

	private val mappings: List<KeyMapping> = listOf(
		KeyMapping(KeyCode.BACK_QUOTE, NativeKeyEvent.VC_BACKQUOTE, "`"),
		KeyMapping(KeyCode.SPACE, NativeKeyEvent.VC_SPACE, "Space"),
		KeyMapping(KeyCode.TAB, NativeKeyEvent.VC_TAB, "Tab"),
		KeyMapping(KeyCode.ENTER, NativeKeyEvent.VC_ENTER, "Enter"),
		KeyMapping(KeyCode.BACK_SPACE, NativeKeyEvent.VC_BACKSPACE, "Backspace"),
		KeyMapping(KeyCode.INSERT, NativeKeyEvent.VC_INSERT, "Insert"),
		KeyMapping(KeyCode.DELETE, NativeKeyEvent.VC_DELETE, "Delete"),
		KeyMapping(KeyCode.HOME, NativeKeyEvent.VC_HOME, "Home"),
		KeyMapping(KeyCode.END, NativeKeyEvent.VC_END, "End"),
		KeyMapping(KeyCode.PAGE_UP, NativeKeyEvent.VC_PAGE_UP, "PageUp"),
		KeyMapping(KeyCode.PAGE_DOWN, NativeKeyEvent.VC_PAGE_DOWN, "PageDown"),
		KeyMapping(KeyCode.UP, NativeKeyEvent.VC_UP, "Up"),
		KeyMapping(KeyCode.DOWN, NativeKeyEvent.VC_DOWN, "Down"),
		KeyMapping(KeyCode.LEFT, NativeKeyEvent.VC_LEFT, "Left"),
		KeyMapping(KeyCode.RIGHT, NativeKeyEvent.VC_RIGHT, "Right"),

		KeyMapping(KeyCode.MINUS, NativeKeyEvent.VC_MINUS, "-"),
		KeyMapping(KeyCode.EQUALS, NativeKeyEvent.VC_EQUALS, "="),
		KeyMapping(KeyCode.OPEN_BRACKET, NativeKeyEvent.VC_OPEN_BRACKET, "["),
		KeyMapping(KeyCode.CLOSE_BRACKET, NativeKeyEvent.VC_CLOSE_BRACKET, "]"),
		KeyMapping(KeyCode.BACK_SLASH, NativeKeyEvent.VC_BACK_SLASH, "\\"),
		KeyMapping(KeyCode.SEMICOLON, NativeKeyEvent.VC_SEMICOLON, ";"),
		KeyMapping(KeyCode.QUOTE, NativeKeyEvent.VC_QUOTE, "'"),
		KeyMapping(KeyCode.COMMA, NativeKeyEvent.VC_COMMA, ","),
		KeyMapping(KeyCode.PERIOD, NativeKeyEvent.VC_PERIOD, "."),
		KeyMapping(KeyCode.SLASH, NativeKeyEvent.VC_SLASH, "/"),

		KeyMapping(KeyCode.DIGIT0, NativeKeyEvent.VC_0, "0"),
		KeyMapping(KeyCode.DIGIT1, NativeKeyEvent.VC_1, "1"),
		KeyMapping(KeyCode.DIGIT2, NativeKeyEvent.VC_2, "2"),
		KeyMapping(KeyCode.DIGIT3, NativeKeyEvent.VC_3, "3"),
		KeyMapping(KeyCode.DIGIT4, NativeKeyEvent.VC_4, "4"),
		KeyMapping(KeyCode.DIGIT5, NativeKeyEvent.VC_5, "5"),
		KeyMapping(KeyCode.DIGIT6, NativeKeyEvent.VC_6, "6"),
		KeyMapping(KeyCode.DIGIT7, NativeKeyEvent.VC_7, "7"),
		KeyMapping(KeyCode.DIGIT8, NativeKeyEvent.VC_8, "8"),
		KeyMapping(KeyCode.DIGIT9, NativeKeyEvent.VC_9, "9"),

		KeyMapping(KeyCode.A, NativeKeyEvent.VC_A, "A"),
		KeyMapping(KeyCode.B, NativeKeyEvent.VC_B, "B"),
		KeyMapping(KeyCode.C, NativeKeyEvent.VC_C, "C"),
		KeyMapping(KeyCode.D, NativeKeyEvent.VC_D, "D"),
		KeyMapping(KeyCode.E, NativeKeyEvent.VC_E, "E"),
		KeyMapping(KeyCode.F, NativeKeyEvent.VC_F, "F"),
		KeyMapping(KeyCode.G, NativeKeyEvent.VC_G, "G"),
		KeyMapping(KeyCode.H, NativeKeyEvent.VC_H, "H"),
		KeyMapping(KeyCode.I, NativeKeyEvent.VC_I, "I"),
		KeyMapping(KeyCode.J, NativeKeyEvent.VC_J, "J"),
		KeyMapping(KeyCode.K, NativeKeyEvent.VC_K, "K"),
		KeyMapping(KeyCode.L, NativeKeyEvent.VC_L, "L"),
		KeyMapping(KeyCode.M, NativeKeyEvent.VC_M, "M"),
		KeyMapping(KeyCode.N, NativeKeyEvent.VC_N, "N"),
		KeyMapping(KeyCode.O, NativeKeyEvent.VC_O, "O"),
		KeyMapping(KeyCode.P, NativeKeyEvent.VC_P, "P"),
		KeyMapping(KeyCode.Q, NativeKeyEvent.VC_Q, "Q"),
		KeyMapping(KeyCode.R, NativeKeyEvent.VC_R, "R"),
		KeyMapping(KeyCode.S, NativeKeyEvent.VC_S, "S"),
		KeyMapping(KeyCode.T, NativeKeyEvent.VC_T, "T"),
		KeyMapping(KeyCode.U, NativeKeyEvent.VC_U, "U"),
		KeyMapping(KeyCode.V, NativeKeyEvent.VC_V, "V"),
		KeyMapping(KeyCode.W, NativeKeyEvent.VC_W, "W"),
		KeyMapping(KeyCode.X, NativeKeyEvent.VC_X, "X"),
		KeyMapping(KeyCode.Y, NativeKeyEvent.VC_Y, "Y"),
		KeyMapping(KeyCode.Z, NativeKeyEvent.VC_Z, "Z"),

		KeyMapping(KeyCode.F1, NativeKeyEvent.VC_F1, "F1", true),
		KeyMapping(KeyCode.F2, NativeKeyEvent.VC_F2, "F2", true),
		KeyMapping(KeyCode.F3, NativeKeyEvent.VC_F3, "F3", true),
		KeyMapping(KeyCode.F4, NativeKeyEvent.VC_F4, "F4", true),
		KeyMapping(KeyCode.F5, NativeKeyEvent.VC_F5, "F5", true),
		KeyMapping(KeyCode.F6, NativeKeyEvent.VC_F6, "F6", true),
		KeyMapping(KeyCode.F7, NativeKeyEvent.VC_F7, "F7", true),
		KeyMapping(KeyCode.F8, NativeKeyEvent.VC_F8, "F8", true),
		KeyMapping(KeyCode.F9, NativeKeyEvent.VC_F9, "F9", true),
		KeyMapping(KeyCode.F10, NativeKeyEvent.VC_F10, "F10", true),
		KeyMapping(KeyCode.F11, NativeKeyEvent.VC_F11, "F11", true),
		KeyMapping(KeyCode.F12, NativeKeyEvent.VC_F12, "F12", true),
	)

	private val byFxCode: Map<KeyCode, KeyMapping> = mappings.associateBy { it.fxCode }
	private val byNativeCode: Map<Int, KeyMapping> = mappings.associateBy { it.nativeCode }

	private val modifierOnlyCodes = setOf(
		KeyCode.CONTROL,
		KeyCode.SHIFT,
		KeyCode.ALT,
		KeyCode.ALT_GRAPH,
		KeyCode.META,
		KeyCode.COMMAND,
		KeyCode.WINDOWS,
		KeyCode.SHORTCUT,
	)

	fun isModifierOnly(code: KeyCode): Boolean = code in modifierOnlyCodes

	fun isSupportedNativeKey(nativeCode: Int): Boolean = nativeCode in byNativeCode

	fun isFunctionKey(nativeCode: Int): Boolean = byNativeCode[nativeCode]?.isFunction == true

	fun nativeKeyName(nativeCode: Int): String =
		byNativeCode[nativeCode]?.label ?: NativeKeyEvent.getKeyText(nativeCode)

	fun fromFxKeyEvent(evt: KeyEvent): GlobalHotkey? {
		val code = evt.code
		if (code == null || isModifierOnly(code) || code == KeyCode.ESCAPE) {
			return null
		}
		val mapping = byFxCode[code] ?: return null
		val hotkey = GlobalHotkey(
			keyCode = mapping.nativeCode,
			ctrl = evt.isControlDown,
			alt = evt.isAltDown,
			shift = evt.isShiftDown,
			meta = evt.isMetaDown,
		)
		return if (hotkey.isValid()) hotkey else null
	}
}

internal class GlobalHotkeyGate(
	initialHotkey: GlobalHotkey = GlobalHotkey.DEFAULT,
	private val clockNanos: () -> Long = System::nanoTime,
	private val captureCooldownNanos: Long = DEFAULT_CAPTURE_COOLDOWN_NANOS,
) {
	enum class PressDecision {
		IGNORE,
		CONSUME_ONLY,
		TOGGLE_AND_CONSUME,
	}

	private val lock = Any()
	private var activeHotkey: GlobalHotkey = initialHotkey
	private var captureActive: Boolean = false
	private var cooldownUntilNanos: Long = Long.MIN_VALUE
	private var suppressedKeyCodeUntilRelease: Int? = null
	private var pressedHotkeyKeyCode: Int? = null
	private val heldNativeKeyCodes = HashSet<Int>()

	val currentHotkey: GlobalHotkey
		get() = synchronized(lock) { activeHotkey }

	fun updateHotkey(hotkey: GlobalHotkey) = synchronized(lock) {
		if (activeHotkey != hotkey) {
			activeHotkey = hotkey
			pressedHotkeyKeyCode = null
		}
	}

	fun setCaptureActive(active: Boolean) = synchronized(lock) {
		val wasActive = captureActive
		captureActive = active
		if (active) {
			pressedHotkeyKeyCode = null
			suppressedKeyCodeUntilRelease = null
		} else if (wasActive) {
			cooldownUntilNanos = clockNanos() + captureCooldownNanos
			suppressedKeyCodeUntilRelease = if (activeHotkey.keyCode in heldNativeKeyCodes) {
				activeHotkey.keyCode
			} else {
				null
			}
			pressedHotkeyKeyCode = null
		}
	}

	fun onNativeKeyPressed(evt: NativeKeyEvent): PressDecision = synchronized(lock) {
		heldNativeKeyCodes.add(evt.keyCode)
		if (captureActive) {
			return PressDecision.IGNORE
		}

		val hotkey = activeHotkey
		if (!hotkey.matches(evt)) {
			return PressDecision.IGNORE
		}

		if (clockNanos() < cooldownUntilNanos) {
			suppressedKeyCodeUntilRelease = evt.keyCode
			return PressDecision.CONSUME_ONLY
		}

		if (suppressedKeyCodeUntilRelease == evt.keyCode) {
			return PressDecision.CONSUME_ONLY
		}

		if (pressedHotkeyKeyCode == evt.keyCode) {
			return PressDecision.CONSUME_ONLY
		}

		pressedHotkeyKeyCode = evt.keyCode
		return PressDecision.TOGGLE_AND_CONSUME
	}

	fun onNativeKeyReleased(evt: NativeKeyEvent): Boolean = synchronized(lock) {
		heldNativeKeyCodes.remove(evt.keyCode)

		val releasedSuppressed = suppressedKeyCodeUntilRelease == evt.keyCode
		if (releasedSuppressed) {
			suppressedKeyCodeUntilRelease = null
		}

		val releasedPressed = pressedHotkeyKeyCode == evt.keyCode
		if (releasedPressed) {
			pressedHotkeyKeyCode = null
		}

		if (captureActive) {
			return false
		}
		return releasedPressed || releasedSuppressed || activeHotkey.matches(evt)
	}

	companion object {
		const val DEFAULT_CAPTURE_COOLDOWN_NANOS = 300_000_000L
	}
}
