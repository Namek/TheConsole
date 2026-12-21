package net.namekdev.theconsole.testutil

import java.util.concurrent.CopyOnWriteArrayList
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsoleOutputEntry

class RecordingConsoleOutput : IConsoleOutput {
	val texts = CopyOnWriteArrayList<String>()
	val errors = CopyOnWriteArrayList<String>()
	val inputs = CopyOnWriteArrayList<String>()

	fun reset() {
		texts.clear()
		errors.clear()
		inputs.clear()
	}

	override fun addTextEntry(text: String?): IConsoleOutputEntry {
		val value = text ?: ""
		texts.add(value)
		return recordingEntry(value, texts)
	}

	override fun addTextEntry(text: String?, colorHex: Int): IConsoleOutputEntry =
		addTextEntry(text)

	override fun addErrorEntry(text: String?): IConsoleOutputEntry {
		val value = text ?: ""
		errors.add(value)
		return recordingEntry(value, errors)
	}

	override fun addInputEntry(text: String?): IConsoleOutputEntry {
		val value = text ?: ""
		inputs.add(value)
		return recordingEntry(value, inputs)
	}

	override fun clear() {
		reset()
	}

	private fun recordingEntry(initialText: String, target: CopyOnWriteArrayList<String>): IConsoleOutputEntry =
		object : IConsoleOutputEntry {
			@Volatile
			private var currentText: String = initialText

			override val isValid: Boolean = true
			override var type: Int = 0
			override var text: String?
				get() = currentText
				set(value) {
					val safe = value ?: ""
					currentText = safe
					target.add(safe)
				}
		}
}
