package net.namekdev.theconsole.repl

import java.util.concurrent.atomic.AtomicBoolean
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.modules.Module
import net.namekdev.theconsole.scripts.execution.ScriptAssertError
import net.namekdev.theconsole.state.api.IConsoleContext
import org.graalvm.polyglot.Source

class ModuleRepl(
	private val module: Module,
	private val context: IConsoleContext,
) : ICommandLineHandler {
	@Volatile
	private var utils: ICommandLineUtils? = null
	private val disposed = AtomicBoolean(false)

	override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
		this.utils = utils

		try {
			val ret = invokeInit(context, utils)
			if (ret is Throwable) {
				context.output.addErrorEntry(ret.toString())
			}
		} catch (assertion: ScriptAssertError) {
			renderAssertion(context, assertion)
		} catch (exc: Exception) {
			context.output.addErrorEntry(exc.toString())
		}
	}

	override val name: String
		get() = module.name

	override fun handleCompletion() {
		val currentUtils = utils ?: return
		try {
			context.jsEnv.executeFunction(REPL_COMPLETION_SOURCE, module.variableName, currentUtils.getInput())
		} catch (assertion: ScriptAssertError) {
			renderAssertion(context, assertion)
		} catch (_: Exception) {
		}
	}

	override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean {
		try {
			val ret = invokeExecution(input, utils, context)
			if (ret is Throwable) {
				context.output.addErrorEntry(ret.toString())
				return true
			}

			if (ret == null) {
				return true
			}
		} catch (assertion: ScriptAssertError) {
			renderAssertion(context, assertion)
			return true
		} catch (_: Exception) {
		}

		return false
	}

	override fun dispose() {
		if (!disposed.compareAndSet(false, true)) return
		try {
			context.jsEnv.executeFunction(REPL_DISPOSE_SOURCE, module.variableName)
		} catch (assertion: ScriptAssertError) {
			renderAssertion(context, assertion)
		} catch (_: Exception) {
		}
	}

	private fun renderAssertion(targetContext: IConsoleContext, assertion: ScriptAssertError) {
		if (assertion.isError) {
			targetContext.output.addErrorEntry(assertion.text)
		} else {
			targetContext.output.addTextEntry(assertion.text)
		}
	}

	private fun invokeInit(context: IConsoleContext, utils: ICommandLineUtils): Any? =
		context.jsEnv.executeFunction(REPL_INIT_SOURCE, module.variableName, context, utils)

	private fun invokeExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Any? =
		context.jsEnv.executeFunction(REPL_EXECUTION_SOURCE, module.variableName, input, utils, context)

	companion object {
		private val REPL_INIT_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar, consoleContext, utils) {
				var mod = globalThis[moduleVar];
				var clh = mod && mod.commandLineHandler;
				if (!clh) return null;
				clh.context = consoleContext;
				clh.utils = utils;
				if (typeof clh.init === 'function') {
					clh.init.apply(clh);
				}
				return null;
			})
			""".trimIndent(),
			"theconsole-module-repl-init.js",
		).buildLiteral()

		private val REPL_COMPLETION_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar, inputText) {
				var mod = globalThis[moduleVar];
				var clh = mod && mod.commandLineHandler;
				if (!clh || typeof clh.handleCompletion !== 'function') return null;
				return clh.handleCompletion.apply(clh, [inputText]);
			})
			""".trimIndent(),
			"theconsole-module-repl-completion.js",
		).buildLiteral()

		private val REPL_EXECUTION_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar, inputText, utils, consoleContext) {
				var mod = globalThis[moduleVar];
				var clh = mod && mod.commandLineHandler;
				if (!clh || typeof clh.handleExecution !== 'function') return null;
				clh.handleExecution.apply(clh, [inputText, utils, consoleContext]);
				return null;
			})
			""".trimIndent(),
			"theconsole-module-repl-execution.js",
		).buildLiteral()

		private val REPL_DISPOSE_SOURCE: Source = Source.newBuilder(
			"js",
			"""
			(function(moduleVar) {
				var mod = globalThis[moduleVar];
				var clh = mod && mod.commandLineHandler;
				if (!clh || typeof clh.dispose !== 'function') return null;
				return clh.dispose.apply(clh);
			})
			""".trimIndent(),
			"theconsole-module-repl-dispose.js",
		).buildLiteral()
	}
}
