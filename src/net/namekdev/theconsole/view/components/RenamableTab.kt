package net.namekdev.theconsole.view.components

import javafx.beans.value.ChangeListener
import javafx.event.ActionEvent
import javafx.event.EventHandler
import javafx.scene.control.Label
import javafx.scene.control.Tab
import javafx.scene.control.TextField
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseEvent

open class RenamableTab : Tab() {
	private val label = Label("Default")
	private val textField = TextField()

	private val onMouseClickedLabel = EventHandler<MouseEvent> { evt ->
		if (evt.clickCount == 2) {
			textField.text = label.text
			graphic = textField
			textField.selectAll()
			textField.requestFocus()
		}
	}

	private val onActionTextField = EventHandler<ActionEvent> {
		label.text = textField.text
		graphic = label
	}

	private val onKeyPressedTextField = EventHandler<KeyEvent> { evt ->
		if (evt.code == KeyCode.ESCAPE) {
			textField.text = label.text
			graphic = label
			evt.consume()
		}
	}

	private val onFocusPropertyChangedTextField = ChangeListener<Boolean> { _, _, newVal ->
		if (!newVal) {
			label.text = textField.text
			graphic = label
		}
	}

	init {
		graphic = label
		label.onMouseClicked = onMouseClickedLabel
		textField.onAction = onActionTextField
		textField.onKeyPressed = onKeyPressedTextField
		textField.focusedProperty().addListener(onFocusPropertyChangedTextField)
	}

	var headerText: String
		get() = label.text
		set(value) {
			label.text = value
		}
}
