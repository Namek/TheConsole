package net.namekdev.theconsole.commands.internal

import com.eclipsesource.json.Json
import net.namekdev.theconsole.commands.AliasManager
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

class AliasCommand(
	protected val aliasManager: AliasManager,
	protected val storage: ISectionAccessor,
) : ICommand {
	private val tmpArray = ArrayList<String>()

	override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
		val utils = executionContext.jsUtils
		val console = executionContext.proxy

		utils.assertInfo(args.isNotEmpty(), USAGE_INFO)

		val aliases = storage.root.asObject() ?: Json.`object`()
		var shouldSave = true

		when (args[0]) {
			"remove" -> {
				utils.assertError(args.size == 2, "Usage: alias remove <name>")
				aliases.remove(args[1])
				aliasManager.remove(args[1])
			}

			"list" -> {
				utils.assertInfo(aliases.size() > 0, "There is no even a single alias!")
				shouldSave = false

				tmpArray.clear()
				tmpArray.ensureCapacity(aliases.size())
				tmpArray.addAll(aliases.names())
				tmpArray.sort()

				val text = tmpArray.joinToString("\n") { name ->
					"$name: ${aliases.get(name).asString()}"
				}
				console.log(text)
			}

			else -> {
				utils.assertInfo(args.size >= 2, USAGE_INFO)

				val aliasName = args[0]
				val aliasValue = utils.argsToString(args, 1)

				aliases.set(aliasName, aliasValue)
				aliasManager.put(aliasName, aliasValue)
			}
		}

		if (shouldSave) {
			storage.root = aliases
			storage.save()
		}

		return null
	}

	override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> {
		if (testArgument == "-noargs") {
			return SUBCOMMANDS.copyOf()
		}

		val candidates = LinkedHashSet<String>()
		SUBCOMMANDS.filterTo(candidates) { it.startsWith(testArgument) }
		aliasManager.allAliasNames.filterTo(candidates) { it.startsWith(testArgument) }
		return candidates.toTypedArray()
	}

	companion object {
		private val SUBCOMMANDS = arrayOf("list", "remove")
		private val USAGE_INFO = """
			Usage:
			 - alias list
			 - alias remove <alias>
			 - alias <alias> <command> [param, [param, [...]]]
		""".trimIndent()
	}
}
