package net.namekdev.theconsole.state.api

import net.namekdev.theconsole.commands.api.ICommandLineService
import net.namekdev.theconsole.scripts.ConsoleProxy
import net.namekdev.theconsole.scripts.execution.JavaScriptEnvironment
import net.namekdev.theconsole.scripts.execution.JsUtilsProvider
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsolePromptInput

interface IConsoleContext {
	val input: IConsolePromptInput
	val output: IConsoleOutput
	val proxy: ConsoleProxy
	val jsUtils: JsUtilsProvider
	val jsEnv: JavaScriptEnvironment
	val commandLineService: ICommandLineService

	fun runJs(code: String, args: Array<out Any?>?, context: Any?): Any?
	fun runJsToStringArray(code: String, args: Array<out Any?>?, context: Any?): Array<String> =
		JavaScriptEnvironment.toStringArray(runJs(code, args, context))
	fun runUnscopedJs(code: String): Any?
}
