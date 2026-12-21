package net.namekdev.theconsole.repl.api

import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.state.api.IConsoleContext

interface IReplInstantiator {
	val name: String
	fun instantiate(context: IConsoleContext): ICommandLineHandler
}
