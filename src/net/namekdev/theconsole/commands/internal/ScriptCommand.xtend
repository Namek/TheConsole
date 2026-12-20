package net.namekdev.theconsole.commands.internal

import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.scripts.ScriptContext
import net.namekdev.theconsole.scripts.execution.JavaScriptEnvironment
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

class ScriptCommand implements ICommand {
	val String name
	val ScriptContext context

	var String[] features
	var boolean supportsArgumentCompletion
	var String code



	new(String name, ISectionAccessor scriptStorage) {
		this.name = name
		context = new ScriptContext(scriptStorage)
	}

	override run(IConsoleContext executionContext, String[] args) {
		return executionContext.runJs(this.code, args, context)
	}

	override completeArgument(IConsoleContext executionContext, String testArgument) {
		if (!supportsArgumentCompletion)
			return null

		val code = code

		try {
			context.argToComplete = testArgument
			val ret = executionContext.runJs(code, null, context)

			val arr = JavaScriptEnvironment.toStringArray(ret)
			return if (arr.length > 0) arr else null
		}
		catch (Exception exc) { }
		finally {
			context.argToComplete = null
		}

		return null
	}

	def void setup(String code, String[] features) {
		this.code = code
		this.features = features
		supportsArgumentCompletion = features.contains('argumentCompletion')
	}
}