package net.namekdev.theconsole.view.api

import javafx.event.EventHandler
import javafx.scene.input.KeyEvent

interface IConsolePromptInput {
	var text: String?
	var cursorPosition: Int
	fun setKeyPressHandler(handler: EventHandler<KeyEvent>?)
}

/**
 * Optional extension for prompt inputs that can report direct text/caret edits
 * (including mouse caret moves or context-menu pastes) to invalidate in-flight completions.
 */
interface IObservablePromptInput : IConsolePromptInput {
	fun setInputChangeListener(listener: Runnable?)
}
