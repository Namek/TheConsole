package net.namekdev.theconsole.scripts

import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IWindowController

class ConsoleProxy {
	IConsoleOutput consoleOutput
	public val IWindowController window

	new(IConsoleOutput consoleOutput, IWindowController windowController) {
		this.consoleOutput = consoleOutput
		this.window = windowController
	}

	def void log(Object text) {
		consoleOutput.addTextEntry(String.valueOf(text))
	}

	/**
	 * @param text
	 * @param colorHex Hex in format 0xRRGGBB, example red: 0xFF0000.
	 */
	def void log(Object text, int colorHex) {
		consoleOutput.addTextEntry(String.valueOf(text), colorHex)
	}

	def void error(Object text) {
		consoleOutput.addErrorEntry(String.valueOf(text))
	}

	def void clear() {
		consoleOutput.clear()
	}

	def void hide() {
		window.setVisible(false)
	}
}
