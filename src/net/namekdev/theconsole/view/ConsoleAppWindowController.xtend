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

package class ConsoleAppWindowController implements IWindowController {
	static val int WINDOWS_FOCUS_FALLBACK_DELAY_MS = 50

	val JFrame window
	val Component fxContainer
	val Runnable onFocusInput
	val Robot robot
	val WindowAdapter windowFocusListener
	var Timer windowsFocusFallbackTimer


	new(UndecoratedUtilityWindow window, Runnable onFocusInput) {
		this(window, window.fxContainer, onFocusInput, createWindowsFocusRobot())
	}

	package new(JFrame window, Component fxContainer, Runnable onFocusInput, Robot robot) {
		this.window = window
		this.fxContainer = fxContainer
		this.onFocusInput = onFocusInput
		this.robot = robot

		this.windowFocusListener = new WindowAdapter() {
			override windowGainedFocus(WindowEvent e) {
				cancelWindowsFocusFallback()
				focusFxContent()
			}
		}
		this.window.addWindowFocusListener(windowFocusListener)
	}

	def private static Robot createWindowsFocusRobot() {
		if (!PathUtils.IS_WINDOWS) {
			return null
		}
		try {
			return new Robot()
		}
		catch (Exception exc) {
			return null
		}
	}

	def void dispose() {
		EventQueue.invokeLater [
			cancelWindowsFocusFallback()
			window.removeWindowFocusListener(windowFocusListener)
		]
	}

	override setVisible(boolean visible) {
		EventQueue.invokeLater [
			cancelWindowsFocusFallback()

			if (visible && PathUtils.IS_MAC) {
				requestMacForeground()
			}

			window.visible = visible

			if (visible) {
				window.toFront()
				focusFxContent()
				scheduleWindowsFocusFallbackIfNeeded()
			}
		]
	}

	def private void requestMacForeground() {
		try {
			if (Desktop.isDesktopSupported) {
				Desktop.desktop.requestForeground(true)
			}
		}
		catch (Exception ignored) { }
	}

	def private void focusFxContent() {
		if (fxContainer !== null) {
			if (window.isFocused) {
				fxContainer.requestFocusInWindow()
			}
			else {
				fxContainer.requestFocus()
			}
		}

		if (onFocusInput !== null) {
			onFocusInput.run()
		}
	}

	def private void scheduleWindowsFocusFallbackIfNeeded() {
		if (robot === null || window.isFocused) {
			return
		}

		windowsFocusFallbackTimer = new Timer(WINDOWS_FOCUS_FALLBACK_DELAY_MS, [evt |
			windowsFocusFallbackTimer = null
			if (!window.isVisible || window.isFocused) {
				return
			}

			stealFocusWithRobotClick()
			EventQueue.invokeLater [
				if (window.isVisible) {
					focusFxContent()
				}
			]
		])
		windowsFocusFallbackTimer.repeats = false
		windowsFocusFallbackTimer.start()
	}

	def private void cancelWindowsFocusFallback() {
		if (windowsFocusFallbackTimer !== null) {
			windowsFocusFallbackTimer.stop()
			windowsFocusFallbackTimer = null
		}
	}

	def private void stealFocusWithRobotClick() {
		if (robot === null || window.width <= 0 || window.height <= 0) {
			return
		}

		// Windows workaround to reliably steal focus when toggled from another app
		try {
			val pointerInfo = MouseInfo.getPointerInfo()
			val oldMouseLocation = if (pointerInfo !== null) pointerInfo.location else null
			val clickX = window.x + Math.min(10, window.width - 1)
			val clickY = window.y + Math.max(0, window.height - Math.min(10, window.height))
			robot.mouseMove(clickX, clickY)
			robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
			robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
			if (oldMouseLocation !== null) {
				robot.mouseMove(oldMouseLocation.x, oldMouseLocation.y)
			}
		}
		catch (Exception ignored) { }
	}

	override isVisible() {
		return window.visible
	}

	override setPosition(int x, int y) {
		EventQueue.invokeLater [ window.setLocation(x, y) ]
	}

	override getX() {
		return window.x
	}

	override getY() {
		return window.y
	}

	override setSize(int width, int height) {
		EventQueue.invokeLater [ window.setSize(width, height) ]
	}

	override getWidth() {
		return window.width
	}

	override getHeight() {
		return window.height
	}

	override getOpacity() {
		return window.opacity
	}

	override setOpacity(float opacity) {
		EventQueue.invokeLater [
			try {
				window.opacity = opacity
			}
			catch (UnsupportedOperationException ignored) { }
		]
	}

}
