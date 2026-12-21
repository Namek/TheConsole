package net.namekdev.theconsole.scripts

import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

/**
 * Variables available for executed script.
 */
class ScriptContext(
	@JvmField val Storage: ISectionAccessor,
) {
	@JvmField
	var argToComplete: String? = null
}
