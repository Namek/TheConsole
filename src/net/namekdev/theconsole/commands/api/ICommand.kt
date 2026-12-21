package net.namekdev.theconsole.commands.api

import net.namekdev.theconsole.state.api.IConsoleContext

interface ICommand {
	fun run(executionContext: IConsoleContext, args: Array<String>): Any?
	fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>?
	fun completeArgument(
		executionContext: IConsoleContext,
		argsBeforeCurrent: List<String>,
		testArgument: String,
	): Array<String>? = null
}
