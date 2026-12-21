package net.namekdev.theconsole.view.api

interface IConsoleOutputEntry {
	val isValid: Boolean
	var text: String?
	var type: Int

	companion object {
		const val INPUT = 1
		const val OUTPUT = 2
		const val OUTPUT_ERROR = 3
	}
}
