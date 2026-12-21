package net.namekdev.theconsole.commands.internal

import kotlin.math.floor
import kotlin.math.log10
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.state.api.IConsoleContext

class ReplCommand(
	private val repls: ReplManager,
) : ICommand {
	override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
		executionContext.jsUtils.assertInfo(args.isNotEmpty(), USAGE)

		val replTypeNames = repls.listAvailableReplNames()
		val command = args[0]

		when (command) {
			"list" -> {
				val digitsCount = if (replTypeNames.isEmpty()) 1 else floor(log10(replTypeNames.size.toDouble())).toInt() + 1
				return replTypeNames.indices.joinToString("\n") { i ->
					val s = "#$i: ${replTypeNames[i]}"
					String.format("%1$${digitsCount + 1}s", s)
				}
			}

			"set" -> {
				executionContext.jsUtils.assertInfo(args.size > 1, USAGE)
				val arg = args[1]

				var index = replTypeNames.indexOf(arg)
				if (index < 0) {
					val parsedIndex = arg.toIntOrNull()
					executionContext.jsUtils.assertError(
						parsedIndex != null,
						"unknown REPL or invalid index: $arg",
					)
					val nonNullIndex = parsedIndex!!
					executionContext.jsUtils.assertError(
						nonNullIndex in replTypeNames.indices,
						"invalid REPL index $nonNullIndex: there are only ${replTypeNames.size} REPLs!",
					)
					index = nonNullIndex
				}

				val newReplName = replTypeNames[index]
				repls.setRepl(executionContext, newReplName)

				executionContext.output.addTextEntry("REPL changed to: $newReplName", SOMEHOW_GREEN)
				return null
			}

			"reset" -> {
				repls.resetRepl(executionContext)
				executionContext.output.addTextEntry("REPL reset to default CommandLineHandler", SOMEHOW_GREEN)
				return null
			}

			else -> {
				executionContext.output.addErrorEntry("invalid arguments")
				return null
			}
		}
	}

	override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> {
		if (testArgument == "-noargs") {
			return COMMANDS.copyOf()
		}
		if (testArgument.startsWith("set ")) {
			// complete repl type name
			val maybeReplName = testArgument.substring(4).trimStart()
			return repls.listAvailableReplNames()
				.filter { it.startsWith(maybeReplName) }
				.toTypedArray()
		}
		return COMMANDS.filter { it.startsWith(testArgument) }.toTypedArray()
	}

	override fun completeArgument(
		executionContext: IConsoleContext,
		argsBeforeCurrent: List<String>,
		testArgument: String,
	): Array<String> {
		val prefix = if (testArgument == "-noargs") "" else testArgument
		if (argsBeforeCurrent.isEmpty()) {
			return COMMANDS.filter { it.startsWith(prefix) }.toTypedArray()
		}
		if (argsBeforeCurrent.size == 1 && argsBeforeCurrent[0] == "set") {
			return repls.listAvailableReplNames()
				.filter { it.startsWith(prefix) }
				.toTypedArray()
		}
		return emptyArray()
	}

	companion object {
		private val USAGE = """
			Usage:
			 * repl list
			 * repl set <repl_name>
			 * repl set <repl_index>
			 * repl reset
		""".trimIndent()

		private val COMMANDS = arrayOf("list", "set", "reset")
		const val SOMEHOW_GREEN = 0x00FF10
	}
}
