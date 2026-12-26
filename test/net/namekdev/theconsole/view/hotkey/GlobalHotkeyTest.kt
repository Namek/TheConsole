package net.namekdev.theconsole.view.hotkey

import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalHotkeyTest {
	private fun nativeEvent(keyCode: Int, modifiers: Int, id: Int = NativeKeyEvent.NATIVE_KEY_PRESSED): NativeKeyEvent =
		NativeKeyEvent(
			id,
			modifiers,
			0,
			keyCode,
			NativeKeyEvent.CHAR_UNDEFINED,
		)

	private fun fxKeyEvent(
		code: KeyCode,
		ctrl: Boolean = false,
		alt: Boolean = false,
		shift: Boolean = false,
		meta: Boolean = false,
	): KeyEvent = KeyEvent(
		KeyEvent.KEY_PRESSED,
		"",
		"",
		code,
		shift,
		ctrl,
		alt,
		meta,
	)

	@Test
	fun defaultHotkeyMatchesOnlyCtrlBackquote() {
		val hotkey = GlobalHotkey.DEFAULT
		assertEquals("Ctrl+`", hotkey.displayString(isMac = false))
		assertTrue(hotkey.matches(nativeEvent(NativeKeyEvent.VC_BACKQUOTE, NativeKeyEvent.CTRL_MASK)))
		assertFalse(hotkey.matches(nativeEvent(NativeKeyEvent.VC_BACKQUOTE, NativeKeyEvent.CTRL_MASK or NativeKeyEvent.SHIFT_MASK)))
		assertFalse(hotkey.matches(nativeEvent(NativeKeyEvent.VC_BACKQUOTE, NativeKeyEvent.ALT_MASK)))
		assertFalse(hotkey.matches(nativeEvent(NativeKeyEvent.VC_A, NativeKeyEvent.CTRL_MASK)))
	}

	@Test
	fun displayStringAdaptsForMacAndWindowsLinux() {
		val combo = GlobalHotkey(NativeKeyEvent.VC_SPACE, ctrl = false, alt = true, shift = true, meta = true)
		assertEquals("Alt+Shift+Super+Space", combo.displayString(isMac = false))
		assertEquals("Option+Shift+Cmd+Space", combo.displayString(isMac = true))
	}

	@Test
	fun mapsAndValidatesJavaFxKeyEvents() {
		// Modifier + key accepted
		val ctrlSpace = HotkeyKeyMapper.fromFxKeyEvent(fxKeyEvent(KeyCode.SPACE, ctrl = true))
		assertNotNull(ctrlSpace)
		assertEquals(NativeKeyEvent.VC_SPACE, ctrlSpace!!.keyCode)
		assertTrue(ctrlSpace.ctrl)

		// Bare function key accepted
		val f12 = HotkeyKeyMapper.fromFxKeyEvent(fxKeyEvent(KeyCode.F12))
		assertNotNull(f12)
		assertEquals(NativeKeyEvent.VC_F12, f12!!.keyCode)

		// Bare non-function key rejected
		assertNull(HotkeyKeyMapper.fromFxKeyEvent(fxKeyEvent(KeyCode.A)))
		assertNull(HotkeyKeyMapper.fromFxKeyEvent(fxKeyEvent(KeyCode.SPACE)))

		// Modifier-only and ESCAPE rejected
		assertNull(HotkeyKeyMapper.fromFxKeyEvent(fxKeyEvent(KeyCode.CONTROL, ctrl = true)))
		assertNull(HotkeyKeyMapper.fromFxKeyEvent(fxKeyEvent(KeyCode.SHIFT, shift = true)))
		assertNull(HotkeyKeyMapper.fromFxKeyEvent(fxKeyEvent(KeyCode.ESCAPE, ctrl = true)))
	}

	@Test
	fun jsonRoundTripAndValidation() {
		val custom = GlobalHotkey(NativeKeyEvent.VC_F2, ctrl = false, alt = true, shift = false, meta = false)
		val parsed = GlobalHotkey.fromJson(custom.toJson())
		assertEquals(custom, parsed)

		// Invalid bare letter in JSON rejected
		val invalid = GlobalHotkey(NativeKeyEvent.VC_A, ctrl = false, alt = false, shift = false, meta = false)
		assertFalse(invalid.isValid())
		assertNull(GlobalHotkey.fromJson(invalid.toJson()))
	}

	@Test
	fun hotkeyGateSuppressesDelayedNativePressAfterCaptureAndRepeatsUntilRelease() {
		var nowNanos = 1_000_000_000L
		val gate = GlobalHotkeyGate(
			initialHotkey = GlobalHotkey.DEFAULT,
			clockNanos = { nowNanos },
			captureCooldownNanos = 300_000_000L,
		)
		val captured = GlobalHotkey(NativeKeyEvent.VC_SPACE, ctrl = true, alt = true, shift = false, meta = false)
		val mods = NativeKeyEvent.CTRL_MASK or NativeKeyEvent.ALT_MASK

		// Simulate SettingsWindow recording Ctrl+Alt+Space and immediately ending capture
		gate.setCaptureActive(true)
		gate.updateHotkey(captured)
		gate.setCaptureActive(false)

		// Delayed JNativeHook nativeKeyPressed arriving 10 ms after capture ends must NOT toggle
		nowNanos += 10_000_000L
		assertEquals(
			GlobalHotkeyGate.PressDecision.CONSUME_ONLY,
			gate.onNativeKeyPressed(nativeEvent(NativeKeyEvent.VC_SPACE, mods)),
		)

		// Held key auto-repeat arriving past the 300 ms cooldown must STILL not toggle until released
		nowNanos += 400_000_000L
		assertEquals(
			GlobalHotkeyGate.PressDecision.CONSUME_ONLY,
			gate.onNativeKeyPressed(nativeEvent(NativeKeyEvent.VC_SPACE, mods)),
		)

		// Releasing the key clears suppression so the next press toggles normally
		assertTrue(
			gate.onNativeKeyReleased(
				nativeEvent(NativeKeyEvent.VC_SPACE, mods, NativeKeyEvent.NATIVE_KEY_RELEASED)
			)
		)
		assertEquals(
			GlobalHotkeyGate.PressDecision.TOGGLE_AND_CONSUME,
			gate.onNativeKeyPressed(nativeEvent(NativeKeyEvent.VC_SPACE, mods)),
		)
		gate.onNativeKeyReleased(nativeEvent(NativeKeyEvent.VC_SPACE, 0, NativeKeyEvent.NATIVE_KEY_RELEASED))

		// Cancelling capture without pressing the hotkey must not swallow the first press after cooldown
		gate.setCaptureActive(true)
		gate.setCaptureActive(false)
		nowNanos += 350_000_000L
		assertEquals(
			GlobalHotkeyGate.PressDecision.TOGGLE_AND_CONSUME,
			gate.onNativeKeyPressed(nativeEvent(NativeKeyEvent.VC_SPACE, mods)),
		)
	}

	@Test
	fun hotkeyGateIgnoresHeldKeyAutoRepeatUntilRelease() {
		var nowNanos = 1_000_000_000L
		val gate = GlobalHotkeyGate(
			initialHotkey = GlobalHotkey.DEFAULT,
			clockNanos = { nowNanos },
		)
		val press = nativeEvent(NativeKeyEvent.VC_BACKQUOTE, NativeKeyEvent.CTRL_MASK)

		assertEquals(GlobalHotkeyGate.PressDecision.TOGGLE_AND_CONSUME, gate.onNativeKeyPressed(press))
		assertEquals(GlobalHotkeyGate.PressDecision.CONSUME_ONLY, gate.onNativeKeyPressed(press))
		assertEquals(GlobalHotkeyGate.PressDecision.CONSUME_ONLY, gate.onNativeKeyPressed(press))

		// Even if Ctrl was released first (modifiers == 0), releasing backquote re-arms the hotkey
		assertTrue(
			gate.onNativeKeyReleased(
				nativeEvent(NativeKeyEvent.VC_BACKQUOTE, 0, NativeKeyEvent.NATIVE_KEY_RELEASED)
			)
		)
		assertEquals(GlobalHotkeyGate.PressDecision.TOGGLE_AND_CONSUME, gate.onNativeKeyPressed(press))
	}
}
