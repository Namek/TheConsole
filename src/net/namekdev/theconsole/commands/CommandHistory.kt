package net.namekdev.theconsole.commands

import java.util.Stack

class CommandHistory {
	private val commands = Stack<String>()

	/**
	 * Stack position.
	 */
	private var pointer = 0

	fun save(command: String) {
		commands.add(command)
	}

	fun hasAny(): Boolean = commands.isNotEmpty()

	fun morePast() {
		pointer = (pointer + 1).coerceAtMost(commands.size - 1)
	}

	fun lessPast(): Boolean {
		val prevPointer = pointer
		pointer = (pointer - 1).coerceAtLeast(0)
		return prevPointer == 0 && pointer == 0
	}

	fun resetPointer() {
		pointer = 0
	}

	val current: String
		get() = commands[commands.size - pointer - 1]
}
