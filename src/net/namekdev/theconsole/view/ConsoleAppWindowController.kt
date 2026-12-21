package net.namekdev.theconsole.view

import java.awt.Component
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.MouseInfo
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JFrame
import javax.swing.Timer
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.api.IWindowController

internal class ConsoleAppWindowController internal constructor(
	private val window: JFrame,
	private val fxContainer: Component?,
	private val onFocusInput: Runnable?,
	private val robot: Robot?,
) : IWindowController {
	private var windowsFocusFallbackTimer: Timer? = null

	private val windowFocusListener = object : WindowAdapter() {
		override fun windowGainedFocus(e: WindowEvent) {
			cancelWindowsFocusFallback()
			focusFxContent()
		}
	}

	constructor(window: UndecoratedUtilityWindow, onFocusInput: Runnable?) : this(
		window,
		window.fxContainer,
		onFocusInput,
		createWindowsFocusRobot(),
	)

	init {
		window.addWindowFocusListener(windowFocusListener)
	}

	fun dispose() {
		EventQueue.invokeLater {
			cancelWindowsFocusFallback()
			window.removeWindowFocusListener(windowFocusListener)
		}
	}

	override var isVisible: Boolean
		get() = window.isVisible
		set(visible) {
			EventQueue.invokeLater {
				cancelWindowsFocusFallback()

				if (visible && PathUtils.IS_MAC) {
					requestMacForeground()
				}

				window.isVisible = visible

				if (visible) {
					window.toFront()
					focusFxContent()
					scheduleWindowsFocusFallbackIfNeeded()
				}
			}
		}

	private fun requestMacForeground() {
		try {
			if (Desktop.isDesktopSupported()) {
				Desktop.getDesktop().requestForeground(true)
			}
		} catch (_: Exception) {
		}
	}

	private fun focusFxContent() {
		if (fxContainer != null) {
			if (window.isFocused) {
				fxContainer.requestFocusInWindow()
			} else {
				fxContainer.requestFocus()
			}
		}

		onFocusInput?.run()
	}

	private fun scheduleWindowsFocusFallbackIfNeeded() {
		if (robot == null || window.isFocused) {
			return
		}

		windowsFocusFallbackTimer = Timer(WINDOWS_FOCUS_FALLBACK_DELAY_MS) {
			windowsFocusFallbackTimer = null
			if (!window.isVisible || window.isFocused) {
				return@Timer
			}

			stealFocusWithRobotClick()
			EventQueue.invokeLater {
				if (window.isVisible) {
					focusFxContent()
				}
			}
		}.apply {
			isRepeats = false
			start()
		}
	}

	private fun cancelWindowsFocusFallback() {
		windowsFocusFallbackTimer?.stop()
		windowsFocusFallbackTimer = null
	}

	private fun stealFocusWithRobotClick() {
		if (robot == null || window.width <= 0 || window.height <= 0) {
			return
		}

		// Windows workaround to reliably steal focus when toggled from another app
		try {
			val pointerInfo = MouseInfo.getPointerInfo()
			val oldMouseLocation = pointerInfo?.location
			val clickX = window.x + minOf(10, window.width - 1)
			val clickY = window.y + maxOf(0, window.height - minOf(10, window.height))
			robot.mouseMove(clickX, clickY)
			robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
			robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
			if (oldMouseLocation != null) {
				robot.mouseMove(oldMouseLocation.x, oldMouseLocation.y)
			}
		} catch (_: Exception) {
		}
	}

	override fun setPosition(x: Int, y: Int) {
		EventQueue.invokeLater { window.setLocation(x, y) }
	}

	override val x: Int
		get() = window.x

	override val y: Int
		get() = window.y

	override fun setSize(width: Int, height: Int) {
		EventQueue.invokeLater { window.setSize(width, height) }
	}

	override val width: Int
		get() = window.width

	override val height: Int
		get() = window.height

	override var opacity: Float
		get() = window.opacity
		set(value) {
			EventQueue.invokeLater {
				try {
					window.opacity = value
				} catch (_: UnsupportedOperationException) {
				}
			}
		}

	companion object {
		private const val WINDOWS_FOCUS_FALLBACK_DELAY_MS = 50

		private fun createWindowsFocusRobot(): Robot? {
			if (!PathUtils.IS_WINDOWS) {
				return null
			}
			return try {
				Robot()
			} catch (_: Exception) {
				null
			}
		}
	}
}
