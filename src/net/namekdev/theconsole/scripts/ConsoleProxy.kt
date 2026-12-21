package net.namekdev.theconsole.scripts

import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IWindowController

class ConsoleProxy(
	private val consoleOutput: IConsoleOutput,
	@JvmField val window: IWindowController,
) {
	fun log(text: Any?) {
		consoleOutput.addTextEntry(text.toString())
	}

	/**
	 * @param text
	 * @param colorHex Hex in format 0xRRGGBB, example red: 0xFF0000.
	 */
	fun log(text: Any?, colorHex: Int) {
		consoleOutput.addTextEntry(text.toString(), colorHex)
	}

	fun error(text: Any?) {
		consoleOutput.addErrorEntry(text.toString())
	}

	fun clear() {
		consoleOutput.clear()
	}

	fun hide() {
		window.isVisible = false
	}
}
