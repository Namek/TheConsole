package net.namekdev.theconsole.repl

import java.util.concurrent.ConcurrentSkipListMap
import net.namekdev.theconsole.commands.CommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.repl.api.IReplInstantiator
import net.namekdev.theconsole.state.api.IConsoleContext
import org.reflections.Reflections

/**
 * REPL stands for Read-Eval-Print Loop.
 *
 * Single `ReplManager` instance manages REPL registrations across contexts.
 */
class ReplManager {
	private val refl = Reflections(ReplManager::class.java.packageName)
	private val builtinReplTypes: Map<String, Class<out ICommandLineHandler>>
	private val builtinReplTypeNames: List<String>
	private val dynamicRepls = ConcurrentSkipListMap<String, IReplInstantiator>()

	init {
		builtinReplTypes = refl.getSubTypesOf(ICommandLineHandler::class.java)
			.filter { it.constructors.size == 1 && it.constructors[0].parameterCount == 0 }
			.associateBy { it.name }

		builtinReplTypeNames = builtinReplTypes.keys.toList()
	}

	fun removeDynamicRepl(name: String): IReplInstantiator? = dynamicRepls.remove(name)

	fun removeDynamicRepl(repl: IReplInstantiator): IReplInstantiator? = removeDynamicRepl(repl.name)

	fun putDynamicRepl(repl: IReplInstantiator): IReplInstantiator? = dynamicRepls.put(repl.name, repl)

	fun getDynamicRepl(name: String): IReplInstantiator? = dynamicRepls[name]

	fun listAvailableReplNames(): List<String> = builtinReplTypeNames + ArrayList(dynamicRepls.keys)

	fun getCurrentRepl(context: IConsoleContext): ICommandLineHandler = context.commandLineService.handler

	fun setRepl(context: IConsoleContext, replName: String) {
		// is this basic command line handler?
		// it's constructed in a special way (having command manager instance),
		// so we're not going to instantiate a new one
		if (replName == BASIC_REPL_NAME) {
			resetRepl(context)
			return
		}

		// any other command line handler should be instantiated dynamically
		val repl = instantiateDynamicRepl(context, replName)
		if (repl != null) {
			context.commandLineService.handler = repl
		} else {
			context.output.addErrorEntry("REPL not found: $replName")
		}
	}

	fun resetRepl(context: IConsoleContext) {
		context.commandLineService.resetHandler()
	}

	private fun instantiateDynamicRepl(context: IConsoleContext, replName: String): ICommandLineHandler? {
		// first try to instantiate dynamic REPL
		dynamicRepls[replName]?.let { return it.instantiate(context) }

		// if not succeeded, then instantiate a built-in REPL
		val builtinType = builtinReplTypes[replName] ?: return null
		return builtinType.constructors[0].newInstance() as ICommandLineHandler
	}

	companion object {
		private val BASIC_REPL_NAME = CommandLineHandler::class.java.name
	}
}
