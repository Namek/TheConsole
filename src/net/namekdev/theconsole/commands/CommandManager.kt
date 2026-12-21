package net.namekdev.theconsole.commands

import java.util.concurrent.ConcurrentSkipListMap
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.commands.internal.AliasCommand
import net.namekdev.theconsole.commands.internal.ExecCommand
import net.namekdev.theconsole.utils.api.IDatabase

/**
 * Handles all commands and command aliasing.
 */
class CommandManager(storage: IDatabase) {
	private val writeLock = Any()
	private val commands = ConcurrentSkipListMap<String, ICommand>()

	@JvmField
	val aliases: AliasManager

	init {
		val aliasStorage = storage.aliasesSection
		aliases = AliasManager(aliasStorage)
		put("alias", AliasCommand(aliases, aliasStorage))
		put("exec", ExecCommand())
	}

	fun get(name: String): ICommand? = commands[name]

	fun put(name: String, command: ICommand) {
		synchronized(writeLock) {
			commands[name] = command
		}
	}

	fun remove(name: String) {
		synchronized(writeLock) {
			commands.remove(name)
		}
	}

	fun remove(name: String, expected: ICommand): Boolean =
		synchronized(writeLock) {
			if (commands[name] !== expected) {
				false
			} else {
				commands.remove(name)
				true
			}
		}

	val commandCount: Int
		get() = commands.size

	val allScriptNames: List<String>
		get() = ArrayList(commands.keys)

	fun findCommandNamesStartingWith(namePart: String, outNames: MutableList<String>) {
		if (namePart.isEmpty()) return

		for (scriptName in commands.tailMap(namePart, true).keys) {
			if (scriptName.startsWith(namePart)) {
				outNames.add(scriptName)
			} else {
				break
			}
		}
	}
}
