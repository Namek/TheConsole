package net.namekdev.theconsole.state.logging

class AppLog @JvmOverloads constructor(
	@JvmField val text: String,
	@JvmField val isError: Boolean = false,
)
