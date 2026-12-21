package net.namekdev.theconsole.view.api

interface IConsoleOutput {
	fun addTextEntry(text: String?): IConsoleOutputEntry
	fun addTextEntry(text: String?, colorHex: Int): IConsoleOutputEntry
	fun addErrorEntry(text: String?): IConsoleOutputEntry
	fun addInputEntry(text: String?): IConsoleOutputEntry
	fun clear()
}
