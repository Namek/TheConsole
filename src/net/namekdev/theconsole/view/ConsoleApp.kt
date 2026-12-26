package net.namekdev.theconsole.view

import com.github.kwhat.jnativehook.GlobalScreen
import com.github.kwhat.jnativehook.NativeHookException
import com.github.kwhat.jnativehook.NativeInputEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener
import java.awt.EventQueue
import java.util.logging.Level
import java.util.logging.Logger
import javafx.scene.Scene
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.OpenSettingsEvent
import net.namekdev.theconsole.state.AppStateManager
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.components.ConsoleView
import net.namekdev.theconsole.view.hotkey.GlobalHotkeyGate
import net.namekdev.theconsole.view.settings.SettingsWindow
import net.namekdev.theconsole.view.utils.WindowSettingsController

class ConsoleApp(visible: Boolean) : NativeKeyListener {
	private val appStateManager: AppStateManager
	private val hostWindow: UndecoratedUtilityWindow
	private val consoleView: ConsoleView
	private val windowController: ConsoleAppWindowController
	private val windowSettings: WindowSettingsController
	private val settingsWindow: SettingsWindow
	private val eventSubscriptions: List<AutoCloseable>

	private val hotkeyGate = GlobalHotkeyGate()
	private var nativeHookRegistered = false

	init {
		consoleView = ConsoleView()
		hostWindow = UndecoratedUtilityWindow(Scene(consoleView))
		windowController = ConsoleAppWindowController(hostWindow, Runnable { consoleView.focusInput() })
		appStateManager = AppStateManager(windowController)
		windowSettings = appStateManager.windowSettings
		hotkeyGate.updateHotkey(windowSettings.globalHotkey)
		windowController.attachSettings(windowSettings)

		settingsWindow = SettingsWindow(
			windowSettings = windowSettings,
			windowController = windowController,
			onShowingChanged = { showing -> windowController.setFocusStealSuppressed(showing) },
			onHotkeyCaptureChanged = { capturing -> hotkeyGate.setCaptureActive(capturing) },
		)

		eventSubscriptions = listOf(
			windowSettings.addChangeListener {
				hotkeyGate.updateHotkey(windowSettings.globalHotkey)
			},
			Events.subscribe<OpenSettingsEvent> {
				settingsWindow.show()
			},
		)

		consoleView.init(appStateManager, appStateManager.viewSettings, windowController)
		consoleView.createTab()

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
		appStateManager.generalLogs.error(
			"Global hotkey (${hotkeyGate.currentHotkey.displayString()}) unavailable: ${exc.message}$hint"
		)
	}

	fun dispose() {
		eventSubscriptions.forEach { subscription ->
			try {
				subscription.close()
			} catch (_: Exception) {
			}
		}
		settingsWindow.dispose()
		consoleView.dispose()
		appStateManager.dispose()
		windowController.dispose()
		EventQueue.invokeLater { hostWindow.dispose() }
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
		when (hotkeyGate.onNativeKeyPressed(evt)) {
			GlobalHotkeyGate.PressDecision.TOGGLE_AND_CONSUME -> {
				windowController.toggleVisible()
				consumeEvent(evt)
			}

			GlobalHotkeyGate.PressDecision.CONSUME_ONLY -> {
				consumeEvent(evt)
			}

			GlobalHotkeyGate.PressDecision.IGNORE -> {}
		}
	}

	override fun nativeKeyReleased(evt: NativeKeyEvent) {
		if (hotkeyGate.onNativeKeyReleased(evt)) {
			consumeEvent(evt)
		}
	}

	override fun nativeKeyTyped(evt: NativeKeyEvent) {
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
