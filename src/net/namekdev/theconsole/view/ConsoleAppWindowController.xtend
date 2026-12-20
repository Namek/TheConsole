package net.namekdev.theconsole.view

import java.awt.Desktop
import java.awt.EventQueue
import java.awt.MouseInfo
import java.awt.Robot
import java.awt.event.InputEvent
import javax.swing.JFrame
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.api.IWindowController

package class ConsoleAppWindowController implements IWindowController {
	val JFrame window
	val Robot robot


	new(JFrame window) {
		this.window = window
		this.robot = createWindowsFocusRobot()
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

	override setVisible(boolean visible) {
		EventQueue.invokeLater [
			window.visible = visible

			if (visible) {
				if (PathUtils.IS_MAC) {
					try {
						if (Desktop.isDesktopSupported) {
							Desktop.desktop.requestForeground(true)
						}
					}
					catch (Exception ignored) { }
				}

				window.toFront()
				window.requestFocus()

				if (robot !== null) {
					// Windows workaround to reliably steal focus when toggled from another app
					try {
						val oldMouseLocation = MouseInfo.getPointerInfo().getLocation()
						robot.mouseMove(window.getX() + 10, window.getY() + window.getHeight() - 10)
						robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
						robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
						robot.mouseMove(oldMouseLocation.getX() as int, oldMouseLocation.getY() as int)
					}
					catch (Exception ex) { }
				}
			}
		]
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
