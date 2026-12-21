package net.namekdev.theconsole.commands.internal

import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.modules.Module
import net.namekdev.theconsole.scripts.execution.ScriptAssertError
import net.namekdev.theconsole.state.api.IConsoleContext
import org.graalvm.polyglot.Source

class ModuleCommand(
	private val module: Module,
	private val commandName: String,
) : ICommand {
	override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
		return try {
			executionContext.jsEnv.executeFunction(
				MODULE_COMMAND_SOURCE,
				module.variableName,
				commandName,
				args,
			)
		} catch (assertion: ScriptAssertError) {
			if (assertion.isError) {
				executionContext.output.addErrorEntry(assertion.text)
			} else {
				executionContext.output.addTextEntry(assertion.text)
			}
			null
		}
	}

	override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> {
		return try {
			executionContext.jsEnv.executeFunctionToStringArray(
				MODULE_COMPLETION_SOURCE,
				module.variableName,
				commandName,
				testArgument,
			)
		} catch (_: Exception) {
			emptyArray()
		}
	}

	companion object {
		private val MODULE_COMMAND_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar, commandName, rawArgs) {
				return globalThis[moduleVar].commands[commandName].apply(null, [Java.from(rawArgs)]);
			})
			""".trimIndent(),
			"theconsole-module-command-invoker.js",
		).buildLiteral()

		private val MODULE_COMPLETION_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar, commandName, testArgument) {
				var mod = globalThis[moduleVar];
				if (!mod) return null;
				var cmd = mod.commands && mod.commands[commandName];
				var complFunc = cmd && cmd._completeArgument;
				if (complFunc) {
					return complFunc.apply(null, [testArgument]);
				}
				if (mod.completeArgument) {
					return mod.completeArgument.apply(null, [testArgument]);
				}
				return null;
			})
			""".trimIndent(),
			"theconsole-module-completion-invoker.js",
		).buildLiteral()
	}
}
