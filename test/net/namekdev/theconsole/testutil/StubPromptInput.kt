package net.namekdev.theconsole.testutil

import javafx.event.EventHandler
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.view.api.IConsolePromptInput

class StubPromptInput : IConsolePromptInput {
	override var text: String? = ""
		set(value) {
			field = value ?: ""
		}

	override var cursorPosition: Int = 0

	var keyPressHandler: EventHandler<KeyEvent>? = null
		private set

	override fun setKeyPressHandler(handler: EventHandler<KeyEvent>?) {
		keyPressHandler = handler
	}

	fun setLine(line: String) {
		text = line
		cursorPosition = line.length
	}
}
