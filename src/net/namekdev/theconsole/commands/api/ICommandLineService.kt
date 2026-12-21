package net.namekdev.theconsole.commands.api

interface ICommandLineService {
	/**
	 * Gets or sets the current command line handler.
	 */
	var handler: ICommandLineHandler

	/**
	 * Reset to basic command line handler that operates on CommandManager.
	 */
	fun resetHandler()
}
