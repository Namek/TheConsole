package net.namekdev.theconsole.view

import javafx.embed.swing.JFXPanel
import javafx.scene.Scene
import javafx.stage.Screen
import javax.swing.JFrame

class UndecoratedUtilityWindow(scene: Scene) : JFrame() {
	val fxContainer: JFXPanel = JFXPanel()

	init {
		fxContainer.scene = scene
		contentPane.add(fxContainer)

		val visualBounds = Screen.getPrimary().visualBounds
		val width = visualBounds.width.toInt()
		val height = (visualBounds.height / 2).toInt()
		setLocation(visualBounds.minX.toInt(), visualBounds.minY.toInt())
		setSize(width, height)

		type = Type.UTILITY
		isUndecorated = true
		isAlwaysOnTop = true
		defaultCloseOperation = EXIT_ON_CLOSE
	}
}
