package net.namekdev.theconsole.view.components

import javafx.scene.Cursor
import javafx.scene.control.Tooltip
import javafx.scene.input.MouseEvent
import javafx.scene.layout.StackPane
import javafx.scene.paint.Color
import javafx.scene.shape.SVGPath

open class HeaderIconButton(
	svgPath: String,
	tooltipText: String,
) : StackPane() {
	private val icon = SVGPath().apply {
		content = svgPath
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

		val tooltip = Tooltip(tooltipText).apply {
			style = "-fx-font-size: 14"
		}
		Tooltip.install(this, tooltip)
	}

	companion object {
		private val BTN_COLOR: Color = Color.web("#3F51B5")       // Material Indigo 500
		private val BTN_CLICK_COLOR: Color = Color.web("#5C6BC0") // Material Indigo 400
		private val BTN_HOVER_COLOR: Color = Color.web("#C5CAE9") // Material Indigo 100
	}
}
