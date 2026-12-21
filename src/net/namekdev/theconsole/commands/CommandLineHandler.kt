package net.namekdev.theconsole.commands

import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.scripts.execution.ScriptAssertError
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.api.IConsoleOutput

class CommandLineHandler(
	private val commandManager: CommandManager,
) : ICommandLineHandler {
	private val aliasManager: AliasManager = commandManager.aliases

	private var consoleContext: IConsoleContext? = null
	private var consoleOutput: IConsoleOutput? = null
	private var utils: ICommandLineUtils? = null

	private val commandNames = ArrayList<String>()

	override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
		this.consoleContext = context
		this.consoleOutput = context.output
		this.utils = utils
	}

	override val name: String
		get() = javaClass.name

	override fun handleCompletion() {
		val currentUtils = utils ?: return
		var enableArgumentCompletion = false

		if (currentUtils.countSpacesInInput() == 0) {
			val completions = tryCompleteCommandName()
			if (completions.size == 1) {
				// add space
				currentUtils.setInput("${completions[0]} ")
			}
		} else {
			enableArgumentCompletion = true
		}

		if (enableArgumentCompletion) {
			tryCompleteArgument()
		}
	}

	override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean {
		if (input.isNotEmpty()) {
			context.output.addInputEntry(input)
			tryExecuteCommand(input, false)
			return true
		}
		return false
	}

	override fun dispose() {
		consoleContext = null
		consoleOutput = null
		utils = null
	}

	fun tryCompleteCommandName(): List<String> {
		val currentUtils = utils ?: return emptyList()
		val namePart = currentUtils.getInput()

		// search between true commands and command aliases
		commandNames.clear()
		commandNames.ensureCapacity(commandManager.commandCount + aliasManager.aliasCount)
		commandManager.findCommandNamesStartingWith(namePart, commandNames)
		aliasManager.findAliasesStartingWith(namePart, commandNames)

		when {
			// Complete this command
			commandNames.size == 1 -> {
				val commandName = commandNames[0]
				if (commandName != namePart) {
					currentUtils.setInput(commandName)
					currentUtils.setInputEntry(null)
				}
			}

			// Complete to the common part and show options to continue
			commandNames.size > 1 -> {
				val commonPart = findBiggestCommonPart(commandNames)
				if (commonPart.isNotEmpty() && currentUtils.getInput() != commonPart) {
					currentUtils.setInput(commonPart)
				} else {
					val text = "---\n" + commandNames.joinToString("\n")
					currentUtils.setInputEntry(text)
				}
			}

			// Just present command list
			else -> {
				commandNames.clear()
				commandNames.addAll(commandManager.allScriptNames)
				commandNames.addAll(aliasManager.allAliasNames)
				commandNames.sort()

				val text = "---\n" + commandNames.joinToString("\n")
				currentUtils.setInputEntry(text)
			}
		}

		return commandNames
	}

	private fun tryCompleteArgument() {
		val currentUtils = utils ?: return
		val context = consoleContext ?: return
		val line = currentUtils.getInput()
		val caretPos = currentUtils.inputCursorPosition.coerceIn(0, line.length)

		// we will tokenize and gather everything before caret position
		val allTokens = tokenize(line, caretPos)
		if (allTokens.isEmpty()) return

		// first token is supposed to be a command name but doesn't have to be
		val firstToken = allTokens[0]
		val command = if (!firstToken.quoted) commandManager.get(firstToken.value) else null

		val tokens = if (command != null) {
			allTokens.subList(1, allTokens.size)
		} else {
			allTokens
		}

		val isStartingNewArg = tokens.isEmpty() || (caretPos > tokens.last().end && line[caretPos - 1].isWhitespace())
		var replaceStart = caretPos
		val completions = ArrayList<String>()

		if (isStartingNewArg && command != null) {
			val argsBeforeCurrent = tokens.map { it.value }
			val multiArgSuggestions = command.completeArgument(context, argsBeforeCurrent, "-noargs")
			if (multiArgSuggestions != null) {
				completions.addAll(multiArgSuggestions)
			} else if (tokens.isEmpty()) {
				command.completeArgument(context, "-noargs")?.let(completions::addAll)
			}
		}

		if (completions.isEmpty() && tokens.isNotEmpty()) {
			var lastTokensCount = 1
			while (completions.isEmpty() && lastTokensCount <= tokens.size) {
				val tokenIndex = tokens.size - lastTokensCount
				val token = tokens[tokenIndex]
				val tokenPos = token.completionStart()
				val testArg = line.substring(tokenPos, caretPos)

				if (command != null) {
					// first ask command's owner (a module or script) whether it can complete the argument
					val argsBeforeCurrent = tokens.subList(0, tokenIndex).map { it.value }
					val suggestions = command.completeArgument(context, argsBeforeCurrent, testArg)
						?: command.completeArgument(context, testArg)
					if (suggestions != null) {
						completions.addAll(suggestions)
					}
				}

				if (completions.isEmpty()) {
					// no one could complete this argument, maybe it's just a full path?
					completions.addAll(PathUtils.suggestPathCompletion(testArg))
				}

				if (completions.isNotEmpty()) {
					replaceStart = tokenPos
				}

				lastTokensCount++
			}
		}

		var replaceToApply: String? = null
		if (completions.size == 1) {
			replaceToApply = completions[0]
		} else if (completions.isNotEmpty()) {
			replaceToApply = findBiggestCommonPart(completions)
			currentUtils.setInputEntry(completions.joinToString("\n"))
		}

		// perform console input partial replacement
		if (!replaceToApply.isNullOrEmpty()) {
			val currentLine = line.substring(0, replaceStart)
			val currentLineEnd = currentLine.lastOrNull()
			val openingQuote = if (currentLineEnd == QUOTE || currentLineEnd == QUOTE_DOUBLE || currentLineEnd == BACKQUOTE) {
				currentLineEnd
			} else {
				null
			}
			val isArgInQuotes = replaceToApply.contains(' ')
			val afterArgPart = line.substring(caretPos)

			val sb = StringBuilder(currentLine)

			if (isArgInQuotes && openingQuote == null) {
				sb.append(BACKQUOTE)
			}

			sb.append(replaceToApply)
			val newCaretPos = sb.length

			if (isArgInQuotes || openingQuote != null) {
				val closingQuote = openingQuote ?: BACKQUOTE
				val appendEndQuote = if (afterArgPart.isNotEmpty()) {
					val afterArgBegin = afterArgPart[0]
					afterArgBegin != QUOTE && afterArgBegin != QUOTE_DOUBLE && afterArgBegin != BACKQUOTE
				} else {
					true
				}

				if (appendEndQuote) {
					sb.append(closingQuote)
				}
			}

			sb.append(afterArgPart)
			currentUtils.setInput(sb.toString(), newCaretPos)
		}
	}

	fun tryExecuteCommand(fullCommand: String, ignoreAliases: Boolean) {
		val context = consoleContext ?: return
		val output = consoleOutput ?: return

		var runAsJavaScript = false
		val tokens = tokenize(fullCommand)

		if (tokens.isEmpty() || tokens[0].quoted) {
			// Expression is empty or starts with a quoted literal; try to run it as JS code.
			runAsJavaScript = true
		} else {
			val firstToken = tokens[0]
			val commandName = firstToken.value
			val commandNameEndIndex = firstToken.end

			val args = Array(tokens.size - 1) { idx -> tokens[idx + 1].value }

			// Look for command of such name
			val command = commandManager.get(commandName)

			if (command != null) {
				var result: Any? = null
				try {
					result = command.run(context, args)
				} catch (assertion: ScriptAssertError) {
					if (assertion.isError) {
						output.addErrorEntry(assertion.text)
					} else {
						output.addTextEntry(assertion.text)
					}
					result = null
				}

				if (result != null) {
					if (result is Exception) {
						output.addErrorEntry(result.toString())
					} else {
						output.addTextEntry(result.toString())
					}
				}
			} else if (!ignoreAliases) {
				// There is no script named by `commandName` so look for aliases
				val commandStr = aliasManager.get(commandName)
				if (commandStr != null) {
					val newFullCommand = commandStr + fullCommand.substring(commandNameEndIndex)
					tryExecuteCommand(newFullCommand, true)
				} else {
					runAsJavaScript = true
				}
			} else {
				runAsJavaScript = true
			}
		}

		if (runAsJavaScript) {
			// script was not found, so try to execute it as pure JavaScript!
			val result = context.runUnscopedJs(fullCommand)
			if (result is Exception) {
				output.addErrorEntry(result.toString())
			} else {
				output.addTextEntry(result.toString())
			}
		}
	}

	private fun tokenize(input: String, endIndex: Int = input.length): List<Token> {
		val tokens = ArrayList<Token>()
		val limit = endIndex.coerceIn(0, input.length)
		var i = 0

		while (i < limit) {
			while (i < limit && input[i].isWhitespace()) {
				i++
			}
			if (i >= limit) {
				break
			}

			val start = i
			val ch = input[i]
			if (ch == QUOTE || ch == QUOTE_DOUBLE || ch == BACKQUOTE) {
				val quoteChar = ch
				val contentStart = i + 1
				i++
				while (i < limit && input[i] != quoteChar) {
					i++
				}
				val contentEnd = i
				val closed = i < limit && input[i] == quoteChar
				if (closed) {
					i++
				}
				tokens.add(
					Token(
						value = input.substring(contentStart, contentEnd),
						start = start,
						end = i,
						contentStart = contentStart,
						quoted = true,
						closedQuote = closed,
					)
				)
			} else {
				while (i < limit && !input[i].isWhitespace()) {
					i++
				}
				tokens.add(
					Token(
						value = input.substring(start, i),
						start = start,
						end = i,
					)
				)
			}
		}

		return tokens
	}

	fun findBiggestCommonPart(names: List<String>): String {
		if (names.isEmpty()) return ""
		if (names.size == 1) return names[0]

		val first = names[0]
		var charIndex = 0
		outer@ while (charIndex < first.length) {
			val c = first[charIndex].lowercaseChar()
			for (i in 1 until names.size) {
				val name = names[i]
				if (charIndex >= name.length || name[charIndex].lowercaseChar() != c) {
					break@outer
				}
			}
			charIndex++
		}

		return first.substring(0, charIndex)
	}

	private data class Token(
		val value: String,
		val start: Int,
		val end: Int,
		val contentStart: Int = start,
		val quoted: Boolean = false,
		val closedQuote: Boolean = true,
	) {
		fun completionStart(): Int = if (quoted && !closedQuote) contentStart else start
	}

	companion object {
		private const val QUOTE = '\''
		private const val QUOTE_DOUBLE = '"'
		private const val BACKQUOTE = '`'
	}
}
