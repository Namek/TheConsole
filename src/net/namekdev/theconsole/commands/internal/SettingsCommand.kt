package net.namekdev.theconsole.commands.internal

import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.OpenSettingsEvent
import net.namekdev.theconsole.state.api.IConsoleContext

class SettingsCommand : ICommand {
	override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
		Events.post(OpenSettingsEvent())
		return null
	}

	override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> =
		emptyArray()
}
