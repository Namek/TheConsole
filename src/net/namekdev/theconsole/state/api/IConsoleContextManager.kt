package net.namekdev.theconsole.state.api

import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsolePromptInput

/**
 * Console Context Manager handles multiple tabs where
 * every tab consists of console context and command line.
 *
 * User Interface code creates and destroys console contexts
 * along with command line listeners.
 */
interface IConsoleContextManager : IConsoleContextProvider {
	fun createContext(input: IConsolePromptInput, output: IConsoleOutput): IConsoleContext
	fun destroyContext(context: IConsoleContext)
	fun setCurrentTabByContext(context: IConsoleContext)
}
