package net.namekdev.theconsole.modules

import java.nio.file.Path
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.internal.ModuleCommand
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.repl.instantiator.ModuleReplInstantiator
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

class Module @JvmOverloads constructor(
	@JvmField val name: String,
	entryFile: Path,
	@JvmField val variableName: String,
	@JvmField val storage: ISectionAccessor,
	scriptsDir: Path = PathUtils.scriptsDir,
) {
	@JvmField val entryFile: Path = entryFile.toAbsolutePath().normalize()
	@JvmField val directory: Path = this.entryFile.parent
	@JvmField val relativeEntryFilePath: String
	@JvmField val relativeDirectory: String

	init {
		val normalizedScriptsDir = scriptsDir.toAbsolutePath().normalize()
		relativeEntryFilePath = PathUtils.normalize(normalizedScriptsDir.relativize(this.entryFile))
		relativeDirectory = PathUtils.normalize(normalizedScriptsDir.relativize(directory))
	}

	private val registeredCommands = LinkedHashMap<String, ModuleCommand>()
	@JvmField val context: ModuleContext = ModuleContext(this)

	@Synchronized
	fun refreshCommands(commandManager: CommandManager, commands: List<String>) {
		val desiredCommands = commands.toSet()
		val toUnregister = registeredCommands.keys.filter { it !in desiredCommands }
		val toRegister = commands.distinct().filter { it !in registeredCommands }

		toUnregister.forEach { cmdName ->
			val ownedCommand = registeredCommands.remove(cmdName)
			if (ownedCommand != null) {
				commandManager.remove(cmdName, ownedCommand)
			}
		}

		toRegister.forEach { cmdName ->
			val moduleCommand = ModuleCommand(this, cmdName)
			commandManager.put(cmdName, moduleCommand)
			registeredCommands[cmdName] = moduleCommand
		}
	}

	/**
	 * @return `true` if REPL should be set
	 */
	fun refreshRepl(replManager: ReplManager, replName: String, replExists: Boolean): Boolean {
		if (replExists) {
			val replInstantiator = replManager.getDynamicRepl(replName)

			// if REPL is existing then remove it first because we've just got a new JS object
			if (replInstantiator != null) {
				replManager.removeDynamicRepl(replName)
			}

			val newReplInstantiator = ModuleReplInstantiator(this)
			replManager.putDynamicRepl(newReplInstantiator)
			return true
		} else {
			replManager.removeDynamicRepl(replName)
		}

		return false
	}
}
