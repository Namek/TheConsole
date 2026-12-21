package net.namekdev.theconsole.commands.internal

import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.utils.PathUtils

class ExecCommand : ICommand {
	override fun run(executionContext: IConsoleContext, args: Array<String>): Any {
		val utils = executionContext.jsUtils
		utils.assertInfo(args.isNotEmpty(), "Usage: exec <command_name/app_path + arguments>")

		val filepath = utils.argsToString(args)
		utils.execAsync(filepath)

		return filepath
	}

	override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> =
		PathUtils.suggestPathCompletion(testArgument)
}
