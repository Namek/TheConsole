package net.namekdev.theconsole.view.components

import javafx.scene.Cursor
import javafx.scene.control.Tooltip
import javafx.scene.input.MouseEvent
import javafx.scene.layout.StackPane
import javafx.scene.paint.Color
import javafx.scene.shape.SVGPath

class ScriptsFolderButton : StackPane() {
	private val icon = SVGPath().apply {
		content = FOLDER_DOWNLOAD_SVG
		fill = BTN_COLOR
	}

	init {
		prefWidth = 24.0
		prefHeight = 24.0
		cursor = Cursor.HAND
		children.add(icon)

		hoverProperty().addListener { _ ->
			icon.fill = if (isHover) BTN_HOVER_COLOR else BTN_COLOR
		}
		addEventHandler(MouseEvent.MOUSE_PRESSED) {
			icon.fill = BTN_CLICK_COLOR
		}
		addEventHandler(MouseEvent.MOUSE_RELEASED) {
			icon.fill = if (isHover) BTN_HOVER_COLOR else BTN_COLOR
		}

		val tooltip = Tooltip("open scripts").apply {
			style = "-fx-font-size: 14"
		}
		Tooltip.install(this, tooltip)
	}

	companion object {
		private val BTN_COLOR: Color = Color.web("#3F51B5")       // Material Indigo 500
		private val BTN_CLICK_COLOR: Color = Color.web("#5C6BC0") // Material Indigo 400
		private val BTN_HOVER_COLOR: Color = Color.web("#C5CAE9") // Material Indigo 100

		// Material Design "folder-download" icon path (24x24 viewBox)
		private const val FOLDER_DOWNLOAD_SVG =
			"M20,6H12L10,4H4C2.89,4 2,4.89 2,6V18A2,2 0 0,0 4,20H20A2,2 0 0,0 22,18V8C22,6.89 21.1,6 20,6M19,14L15,18L11,14H14V10H16V14H19Z"
	}
}
