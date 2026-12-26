package net.namekdev.theconsole.view

import com.github.kwhat.jnativehook.GlobalScreen
import com.github.kwhat.jnativehook.NativeHookException
import com.github.kwhat.jnativehook.NativeInputEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener
import java.awt.EventQueue
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level
import java.util.logging.Logger
import javafx.scene.Scene
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.OpenSettingsEvent
import net.namekdev.theconsole.events.ScriptsFolderClickEvent
import net.namekdev.theconsole.state.AppStateManager
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.components.ConsoleView
import net.namekdev.theconsole.view.hotkey.GlobalHotkeyGate
import net.namekdev.theconsole.view.settings.SettingsWindow
import net.namekdev.theconsole.view.utils.WindowSettingsController

class ConsoleApp @JvmOverloads constructor(
	visible: Boolean,
	private val onExit: (() -> Unit)? = null,
) : NativeKeyListener {
	private val appStateManager: AppStateManager
	private val hostWindow: UndecoratedUtilityWindow
	private val consoleView: ConsoleView
	private val windowController: ConsoleAppWindowController
	private val windowSettings: WindowSettingsController
	private val settingsWindow: SettingsWindow
	private val trayIcon: ConsoleTrayIcon
	private val eventSubscriptions: List<AutoCloseable>

	private val hotkeyGate = GlobalHotkeyGate()
	private val disposed = AtomicBoolean(false)
	private val exiting = AtomicBoolean(false)
	private var nativeHookRegistered = false

	private val windowCloseListener = object : WindowAdapter() {
		override fun windowClosing(e: WindowEvent) {
			requestExit()
		}
	}

	init {
		AppIcons.applyTaskbarIcon()

		consoleView = ConsoleView()
		hostWindow = UndecoratedUtilityWindow(Scene(consoleView))
		hostWindow.addWindowListener(windowCloseListener)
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

		trayIcon = ConsoleTrayIcon(
			onToggleConsole = { windowController.toggleVisible() },
			onOpenScriptsFolder = { Events.post(ScriptsFolderClickEvent(this)) },
			onOpenSettings = { settingsWindow.show() },
			onExit = { requestExit() },
			initialHotkey = windowSettings.globalHotkey,
			onInstallError = { message, _ -> appStateManager.generalLogs.error(message) },
		)

		eventSubscriptions = listOf(
			windowSettings.addChangeListener {
				val updatedHotkey = windowSettings.globalHotkey
				hotkeyGate.updateHotkey(updatedHotkey)
				trayIcon.updateHotkey(updatedHotkey)
			},
			Events.subscribe<OpenSettingsEvent> {
				settingsWindow.show()
			},
		)

		consoleView.init(appStateManager, appStateManager.viewSettings, windowController)
		consoleView.createTab()

		windowController.isVisible = visible

		registerGlobalHotkey()
		trayIcon.install()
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
		if (!disposed.compareAndSet(false, true)) return
		trayIcon.dispose()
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
		EventQueue.invokeLater {
			hostWindow.removeWindowListener(windowCloseListener)
			hostWindow.dispose()
		}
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

	private fun requestExit() {
		if (!exiting.compareAndSet(false, true)) return
		Thread({
			try {
				dispose()
			} finally {
				val customExit = onExit
				if (customExit != null) {
					customExit.invoke()
				} else {
					System.exit(0)
				}
			}
		}, "TheConsole-Exit").start()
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
