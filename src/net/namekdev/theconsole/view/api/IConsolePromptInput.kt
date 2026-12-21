package net.namekdev.theconsole.view.api

import javafx.event.EventHandler
import javafx.scene.input.KeyEvent

interface IConsolePromptInput {
	var text: String?
	var cursorPosition: Int
	fun setKeyPressHandler(handler: EventHandler<KeyEvent>?)
}
