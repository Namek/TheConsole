package net.namekdev.theconsole.view

import com.github.kwhat.jnativehook.GlobalScreen
import com.github.kwhat.jnativehook.NativeHookException
import com.github.kwhat.jnativehook.NativeInputEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener
import java.util.logging.Level
import java.util.logging.Logger
import javafx.scene.Scene
import net.namekdev.theconsole.state.AppStateManager
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.components.ConsoleView

class ConsoleApp implements NativeKeyListener {
	val AppStateManager appStateManager
	val UndecoratedUtilityWindow hostWindow
	val ConsoleView consoleView
	val ConsoleAppWindowController windowController
	var boolean nativeHookRegistered = false


	new(boolean visible) {
		consoleView = new ConsoleView
		hostWindow = new UndecoratedUtilityWindow(new Scene(consoleView))
		windowController = new ConsoleAppWindowController(hostWindow, [ consoleView.focusInput() ])
		appStateManager = new AppStateManager(windowController)
		consoleView.init(appStateManager, appStateManager.viewSettings)
		consoleView.createTab()


		// TODO to be removed in the future when default settings will be available
		windowController.setOpacity(0.85f)
		windowController.visible = visible

		registerGlobalHotkey()
	}

	def private void registerGlobalHotkey() {
		try {
			val nativeHookLogger = Logger.getLogger(typeof(GlobalScreen).getPackage().getName())
			nativeHookLogger.setLevel(Level.WARNING)
			nativeHookLogger.setUseParentHandlers(false)
			GlobalScreen.registerNativeHook()
			GlobalScreen.addNativeKeyListener(this)
			nativeHookRegistered = true
		}
		catch (NativeHookException | UnsatisfiedLinkError exc) {
			val hint = if (PathUtils.IS_MAC)
				" (macOS: grant Accessibility permission in System Settings > Privacy & Security > Accessibility)"
				else ""
			appStateManager.generalLogs.error("Global hotkey (Ctrl+`) unavailable: " + exc.message + hint)
		}
	}

	def void dispose() {
		windowController.dispose()
		if (nativeHookRegistered) {
			nativeHookRegistered = false
			try {
				GlobalScreen.removeNativeKeyListener(this)
				if (GlobalScreen.isNativeHookRegistered) {
					GlobalScreen.unregisterNativeHook()
				}
			}
			catch (NativeHookException exc) { }
		}
	}

	def void show() {
		windowController.visible = true
	}

	override nativeKeyPressed(NativeKeyEvent evt) {
		if (isConsoleToggleEvent(evt)) {
			val show = !windowController.isVisible()

			windowController.setVisible(show)
			consumeEvent(evt)
		}
	}

	override nativeKeyReleased(NativeKeyEvent evt) {
		if (isConsoleToggleEvent(evt)) {
			consumeEvent(evt)
		}
	}

	override nativeKeyTyped(NativeKeyEvent evt) {
	}

	def private boolean isConsoleToggleEvent(NativeKeyEvent evt) {
		if (evt.getKeyCode() != NativeKeyEvent.VC_BACKQUOTE) {
			return false
		}
		val mods = evt.getModifiers()
		val ctrlDown = mods.bitwiseAnd(NativeKeyEvent.CTRL_MASK) != 0
		val forbiddenMods = NativeKeyEvent.ALT_MASK.bitwiseOr(NativeKeyEvent.META_MASK).bitwiseOr(NativeKeyEvent.SHIFT_MASK)
		return ctrlDown && mods.bitwiseAnd(forbiddenMods) == 0
	}

	def private void consumeEvent(NativeKeyEvent evt) {
		try {
			val f = typeof(NativeInputEvent).getDeclaredField("reserved")
			f.setAccessible(true)
			f.setShort(evt, 0x01 as short)
		}
		catch (Exception e) { }
	}
}
