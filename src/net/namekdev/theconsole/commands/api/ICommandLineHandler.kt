package net.namekdev.theconsole.commands.api

import net.namekdev.theconsole.state.api.IConsoleContext

interface ICommandLineHandler {
	fun init(context: IConsoleContext, utils: ICommandLineUtils)

	/**
	 * Returns name of command line handler.
	 * In js modules: if it's not implemented, then module's name is returned automatically.
	 */
	val name: String

	/**
	 * Handle argument completion.
	 * Method is called when TAB key is pressed.
	 */
	fun handleCompletion()

	/**
	 * Handles execution of whole command.
	 * Should return `false` when command cannot be executed in any way,
	 * e.g. when it's an empty string.
	 */
	fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean

	/**
	 * Dispose any native streams, connections etc.
	 * Method is called when tab is closed or when command line handler is changed to other type.
	 */
	fun dispose()
}
