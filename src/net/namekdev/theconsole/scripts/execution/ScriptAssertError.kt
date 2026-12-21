package net.namekdev.theconsole.scripts.execution

class ScriptAssertError(
	@JvmField val text: String,
	@JvmField val isError: Boolean,
) : Error()
