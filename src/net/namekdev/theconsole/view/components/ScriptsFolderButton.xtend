package net.namekdev.theconsole.view.components

import javafx.scene.Cursor
import javafx.scene.control.Tooltip
import javafx.scene.input.MouseEvent
import javafx.scene.layout.StackPane
import javafx.scene.paint.Color
import javafx.scene.shape.SVGPath

class ScriptsFolderButton extends StackPane {
	static val Color BTN_COLOR = Color.web("#3F51B5")       // Material Indigo 500
	static val Color BTN_CLICK_COLOR = Color.web("#5C6BC0") // Material Indigo 400
	static val Color BTN_HOVER_COLOR = Color.web("#C5CAE9") // Material Indigo 100

	// Material Design "folder-download" icon path (24x24 viewBox)
	static val String FOLDER_DOWNLOAD_SVG =
		"M20,6H12L10,4H4C2.89,4 2,4.89 2,6V18A2,2 0 0,0 4,20H20A2,2 0 0,0 22,18V8C22,6.89 21.1,6 20,6M19,14L15,18L11,14H14V10H16V14H19Z"

	val SVGPath icon

	new() {
		icon = new SVGPath()
		icon.content = FOLDER_DOWNLOAD_SVG
		icon.fill = BTN_COLOR

		prefWidth = 24
		prefHeight = 24
		cursor = Cursor.HAND
		children.add(icon)

		hoverProperty.addListener [
			icon.fill = if (hover) BTN_HOVER_COLOR else BTN_COLOR
		]
		addEventHandler(MouseEvent.MOUSE_PRESSED, [evt |
			icon.fill = BTN_CLICK_COLOR
		])
		addEventHandler(MouseEvent.MOUSE_RELEASED, [evt |
			icon.fill = if (hover) BTN_HOVER_COLOR else BTN_COLOR
		])

		val tooltip = new Tooltip("open scripts")
		tooltip.setStyle("-fx-font-size: 14")
		Tooltip.install(this, tooltip)
	}
}
