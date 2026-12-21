package net.namekdev.theconsole.repl.builtin

import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.state.api.IConsoleContext

/**
 * REPL which executes command always as JavaScript code.
 * This REPL doesn't create custom JavaScript context, current tab's context is used.
 */
class JsCommandLineHandler : ICommandLineHandler {
	override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
	}

	override val name: String
		get() = javaClass.name

	override fun handleCompletion() {
	}

	override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean {
		if (input.isEmpty()) {
			return false
		}

		context.output.addInputEntry(input)
		val result = context.runUnscopedJs(input)

		if (result is Exception) {
			context.output.addErrorEntry(result.toString())
		} else {
			context.output.addTextEntry(result.toString())
		}

		return true
	}

	override fun dispose() {
	}
}
