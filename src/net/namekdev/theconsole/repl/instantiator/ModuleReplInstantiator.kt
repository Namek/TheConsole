package net.namekdev.theconsole.repl.instantiator

import net.namekdev.theconsole.modules.Module
import net.namekdev.theconsole.repl.ModuleRepl
import net.namekdev.theconsole.repl.api.IReplInstantiator
import net.namekdev.theconsole.state.api.IConsoleContext

class ModuleReplInstantiator(
	private val module: Module,
) : IReplInstantiator {
	override val name: String
		get() = module.name

	override fun instantiate(context: IConsoleContext): ModuleRepl = ModuleRepl(module, context)
}
