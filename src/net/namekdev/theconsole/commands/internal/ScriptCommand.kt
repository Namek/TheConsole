package net.namekdev.theconsole.commands.internal

import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.scripts.ScriptContext
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

class ScriptCommand(
	@JvmField val name: String,
	scriptStorage: ISectionAccessor,
) : ICommand {
	private val context = ScriptContext(scriptStorage)

	@Volatile
	private var snapshot = ScriptSnapshot("", false)

	override fun run(executionContext: IConsoleContext, args: Array<String>): Any? =
		executionContext.runJs(snapshot.code, args, context)

	override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? {
		val current = snapshot
		if (!current.supportsArgumentCompletion) return null

		return try {
			val completionContext = ScriptContext(context.Storage).apply {
				argToComplete = testArgument
			}
			val arr = executionContext.runJsToStringArray(current.code, null, completionContext)
			if (arr.isNotEmpty()) arr else null
		} catch (_: Exception) {
			null
		}
	}

	fun setup(code: String, features: Collection<String>) {
		snapshot = ScriptSnapshot(code, features.contains("argumentCompletion"))
	}

	private class ScriptSnapshot(
		val code: String,
		val supportsArgumentCompletion: Boolean,
	)
}
