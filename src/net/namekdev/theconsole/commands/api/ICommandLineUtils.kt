package net.namekdev.theconsole.commands.api

interface ICommandLineUtils {
	fun setInputEntry(text: String?)
	fun setInput(text: String?)
	fun setInput(text: String?, caretPos: Int)
	fun getInput(): String
	val inputCursorPosition: Int
	fun countSpacesInInput(): Int
}
