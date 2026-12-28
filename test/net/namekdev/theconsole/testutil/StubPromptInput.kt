package net.namekdev.theconsole.testutil

import javafx.event.EventHandler
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.view.api.IObservablePromptInput

class StubPromptInput : IObservablePromptInput {
	@Volatile
	private var inputChangeListener: Runnable? = null

	@Volatile
	override var text: String? = ""
		set(value) {
			field = value ?: ""
			inputChangeListener?.run()
		}

	@Volatile
	override var cursorPosition: Int = 0
		set(value) {
			field = value
			inputChangeListener?.run()
		}

	@Volatile
	var keyPressHandler: EventHandler<KeyEvent>? = null
		private set

	override fun setKeyPressHandler(handler: EventHandler<KeyEvent>?) {
		keyPressHandler = handler
	}

	override fun setInputChangeListener(listener: Runnable?) {
		inputChangeListener = listener
	}

	fun setLine(line: String) {
		text = line
		cursorPosition = line.length
	}
}
