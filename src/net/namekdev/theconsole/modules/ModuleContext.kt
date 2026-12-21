package net.namekdev.theconsole.modules

import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

class ModuleContext(module: Module) {
	@JvmField
	val Storage: ISectionAccessor = module.storage
}
