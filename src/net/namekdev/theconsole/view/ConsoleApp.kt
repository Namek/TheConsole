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

class ConsoleApp(visible: Boolean) : NativeKeyListener {
	private val appStateManager: AppStateManager
	private val hostWindow: UndecoratedUtilityWindow
	private val consoleView: ConsoleView
	private val windowController: ConsoleAppWindowController
	private var nativeHookRegistered = false

	init {
		consoleView = ConsoleView()
		hostWindow = UndecoratedUtilityWindow(Scene(consoleView))
		windowController = ConsoleAppWindowController(hostWindow) { consoleView.focusInput() }
		appStateManager = AppStateManager(windowController)
		consoleView.init(appStateManager, appStateManager.viewSettings)
		consoleView.createTab()

		// TODO to be removed in the future when default settings will be available
		windowController.opacity = 0.85f
		windowController.isVisible = visible

		registerGlobalHotkey()
	}

	private fun registerGlobalHotkey() {
		try {
			val nativeHookLogger = Logger.getLogger(GlobalScreen::class.java.packageName)
			nativeHookLogger.level = Level.WARNING
			nativeHookLogger.useParentHandlers = false
			GlobalScreen.registerNativeHook()
			GlobalScreen.addNativeKeyListener(this)
			nativeHookRegistered = true
		} catch (exc: NativeHookException) {
			reportHotkeyUnavailable(exc)
		} catch (exc: UnsatisfiedLinkError) {
			reportHotkeyUnavailable(exc)
		}
	}

	private fun reportHotkeyUnavailable(exc: Throwable) {
		val hint = if (PathUtils.IS_MAC) {
			" (macOS: grant Accessibility permission in System Settings > Privacy & Security > Accessibility)"
		} else {
			""
		}
		appStateManager.generalLogs.error("Global hotkey (Ctrl+`) unavailable: ${exc.message}$hint")
	}

	fun dispose() {
		consoleView.dispose()
		appStateManager.dispose()
		windowController.dispose()
		if (nativeHookRegistered) {
			nativeHookRegistered = false
			try {
				GlobalScreen.removeNativeKeyListener(this)
				if (GlobalScreen.isNativeHookRegistered()) {
					GlobalScreen.unregisterNativeHook()
				}
			} catch (_: NativeHookException) {
			}
		}
	}

	fun show() {
		windowController.isVisible = true
	}

	override fun nativeKeyPressed(evt: NativeKeyEvent) {
		if (isConsoleToggleEvent(evt)) {
			val show = !windowController.isVisible
			windowController.isVisible = show
			consumeEvent(evt)
		}
	}

	override fun nativeKeyReleased(evt: NativeKeyEvent) {
		if (isConsoleToggleEvent(evt)) {
			consumeEvent(evt)
		}
	}

	override fun nativeKeyTyped(evt: NativeKeyEvent) {
	}

	private fun isConsoleToggleEvent(evt: NativeKeyEvent): Boolean {
		if (evt.keyCode != NativeKeyEvent.VC_BACKQUOTE) {
			return false
		}
		val mods = evt.modifiers
		val ctrlDown = (mods and NativeKeyEvent.CTRL_MASK) != 0
		val forbiddenMods = NativeKeyEvent.ALT_MASK or NativeKeyEvent.META_MASK or NativeKeyEvent.SHIFT_MASK
		return ctrlDown && (mods and forbiddenMods) == 0
	}

	private fun consumeEvent(evt: NativeKeyEvent) {
		try {
			val f = NativeInputEvent::class.java.getDeclaredField("reserved")
			f.isAccessible = true
			f.setShort(evt, 0x01.toShort())
		} catch (_: Exception) {
		}
	}
}
