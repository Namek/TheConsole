package net.namekdev.theconsole.state.api

interface ConsoleContextListener {
	fun onNewContextCreated(context: IConsoleContext)
	fun onContextDestroying(context: IConsoleContext)
}
