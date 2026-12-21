package net.namekdev.theconsole.state.api

import net.namekdev.theconsole.state.logging.AppLogs

interface IConsoleContextProvider {
	val contextForCurrentTab: IConsoleContext?
	val contexts: List<IConsoleContext>
	val generalLogs: AppLogs

	fun registerContextListener(listener: ConsoleContextListener)
}
