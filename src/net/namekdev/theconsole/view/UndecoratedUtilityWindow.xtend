package net.namekdev.theconsole.view

import javafx.embed.swing.JFXPanel
import javafx.scene.Scene
import javafx.stage.Screen
import javax.swing.JFrame

class UndecoratedUtilityWindow extends JFrame {
	val JFXPanel fxContainer

	new(Scene scene) {
		fxContainer = new JFXPanel()
		fxContainer.setScene(scene)
		getContentPane().add(fxContainer)

		val visualBounds = Screen.primary.visualBounds
		val width = visualBounds.width as int
		val height = (visualBounds.height / 2) as int
		setLocation(visualBounds.minX as int, visualBounds.minY as int)
		setSize(width, height)

		type = Type.UTILITY
		undecorated = true
		alwaysOnTop = true
		defaultCloseOperation = EXIT_ON_CLOSE
	}

	def JFXPanel getFxContainer() {
		return fxContainer
	}
}
