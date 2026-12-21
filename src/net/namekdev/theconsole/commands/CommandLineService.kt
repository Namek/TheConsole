package net.namekdev.theconsole.commands

import javafx.event.EventHandler
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineService
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.view.api.IConsoleOutputEntry

class CommandLineService(
	private val consoleContext: IConsoleContext,
	commandManager: CommandManager,
) : ICommandLineService, ICommandLineUtils, EventHandler<KeyEvent> {
	private val basicHandler: ICommandLineHandler = CommandLineHandler(commandManager)
	private var currentHandler: ICommandLineHandler? = null

	private var lastAddedEntry: IConsoleOutputEntry? = null
	private val history = CommandHistory()
	private var temporaryCommandName: String? = null

	init {
		consoleContext.input.setKeyPressHandler(this)
		resetHandler()
	}

	override var handler: ICommandLineHandler
		get() = currentHandler ?: basicHandler
		set(value) {
			val prev = currentHandler
			if (value != prev && prev != basicHandler && prev != null) {
				prev.dispose()
			}

			currentHandler = value
			value.init(consoleContext, this)
		}

	override fun resetHandler() {
		handler = basicHandler
	}

	fun dispose() {
		consoleContext.input.setKeyPressHandler(null)
		currentHandler?.dispose()

		if (basicHandler != currentHandler) {
			basicHandler.dispose()
		}
	}

	override fun setInputEntry(text: String?) {
		if (text == null) {
			lastAddedEntry = null
			return
		}

		val existing = lastAddedEntry
		if (existing != null && !existing.isValid) {
			lastAddedEntry = null
		}

		val current = lastAddedEntry
		// don't add the same output second time
		if (current == null || current.type != IConsoleOutputEntry.INPUT) {
			val entry = consoleContext.output.addTextEntry(text)
			entry.type = IConsoleOutputEntry.INPUT
			lastAddedEntry = entry
		} else {
			// modify existing text entry
			current.text = text
		}
	}

	override fun setInput(text: String?) {
		setInput(text, -1)
	}

	override fun setInput(text: String?, caretPos: Int) {
		val safeText = text ?: ""
		consoleContext.input.text = safeText
		consoleContext.input.cursorPosition = if (caretPos >= 0) caretPos else safeText.length
	}

	override fun getInput(): String = consoleContext.input.text ?: ""

	override val inputCursorPosition: Int
		get() = consoleContext.input.cursorPosition

	override fun countSpacesInInput(): Int = getInput().count { it == ' ' }

	override fun handle(evt: KeyEvent) {
		when (evt.code) {
			KeyCode.TAB -> {
				handler.handleCompletion()
				evt.consume()
			}

			KeyCode.ENTER -> {
				val input = getInput()
				if (handler.handleExecution(input, this, consoleContext)) {
					setInput("")
					history.save(input)
					lastAddedEntry = null
					temporaryCommandName = null
					history.resetPointer()
				}
			}

			KeyCode.ESCAPE -> {
				setInput("")
				lastAddedEntry = null

				if (temporaryCommandName == null) {
					history.resetPointer()
				} else {
					temporaryCommandName = null
				}
			}

			KeyCode.BACK_SPACE,
			KeyCode.DELETE -> {
				if (getInput().isEmpty()) {
					// forget old entry
					lastAddedEntry = null
				}
			}

			KeyCode.UP -> {
				if (history.hasAny()) {
					val input = getInput()
					if (input == history.current) {
						history.morePast()
					} else {
						temporaryCommandName = input
					}
					setInput(history.current)
				}
			}

			KeyCode.DOWN -> {
				if (history.hasAny()) {
					if (history.lessPast()) {
						setInput(temporaryCommandName ?: "")
					} else {
						setInput(history.current)
					}
				}
			}

			else -> {}
		}
	}
}
