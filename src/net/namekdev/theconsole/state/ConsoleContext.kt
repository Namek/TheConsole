package net.namekdev.theconsole.state

import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.api.ICommandLineService
import net.namekdev.theconsole.scripts.ConsoleProxy
import net.namekdev.theconsole.scripts.execution.JavaScriptEnvironment
import net.namekdev.theconsole.scripts.execution.JsUtilsProvider
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextManager
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsolePromptInput
import net.namekdev.theconsole.view.api.IWindowController

/**
 * Provides everything for a tab.
 * Instantiated by [IConsoleContextManager].
 */
class ConsoleContext(
	windowController: IWindowController,
	override val input: IConsolePromptInput,
	override val output: IConsoleOutput,
) : IConsoleContext {
	override val proxy: ConsoleProxy = ConsoleProxy(output, windowController)
	override val jsUtils: JsUtilsProvider = JsUtilsProvider(this)
	override val jsEnv: JavaScriptEnvironment = createJsEnvironment()
	override lateinit var commandLineService: ICommandLineService
		internal set

	// TODO add database here! (or don't because problem down below...)
	// BUT note a new problem: scripts like 'pwd', 'ls', 'cat', 'cd'
	// should have separate configs between tabs.
	// Currently, they're going to be shared. That sux!

	private fun createJsEnvironment(): JavaScriptEnvironment {
		val env = JavaScriptEnvironment()
		env.bindObject("Utils", jsUtils)
		env.bindObject("console", proxy)

		env.eval(
			"""
			function assert(condition, error) {
				Utils.assertError(Boolean(condition), error === undefined || error === null ? "" : String(error));
			}
			function assertInfo(condition, text) {
				Utils.assertInfo(Boolean(condition), text === undefined || text === null ? "" : String(text));
			}
			""".trimIndent()
		)

		return env
	}

	/**
	 * Run JavaScript code in new scope within given context.
	 */
	override fun runJs(code: String, args: Array<out Any?>?, context: Any?): Any? =
		jsEnv.withTempArgs(args = args, context = context) {
			eval(wrapScopedJs(code))
		}

	/**
	 * Run JavaScript code in new scope within given context and convert the result to a plain
	 * `Array<String>` while still holding `jsEnv`'s context lock.
	 */
	override fun runJsToStringArray(code: String, args: Array<out Any?>?, context: Any?): Array<String> =
		jsEnv.withTempArgs(args = args, context = context) {
			evalToStringArray(wrapScopedJs(code))
		}

	private fun wrapScopedJs(code: String): String =
		"(function(args, Storage, argToComplete) {\n" +
			code +
			"\n})(TemporaryArgs.args ? Java.from(TemporaryArgs.args) : null, TemporaryArgs.context.Storage, TemporaryArgs.context.argToComplete)"

	/**
	 * Run JavaScript code without creating any scope and getting any additional context.
	 */
	override fun runUnscopedJs(code: String): Any? = jsEnv.eval(code)

	fun dispose() {
		if (::commandLineService.isInitialized) {
			(commandLineService as? CommandLineService)?.dispose()
		}
		jsUtils.dispose()
		jsEnv.close()
	}
}
