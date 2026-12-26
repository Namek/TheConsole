package net.namekdev.theconsole.commands.internal

import kotlin.math.roundToInt
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.screen.ChosenScreenFallback
import net.namekdev.theconsole.view.screen.CursorVisibleBehavior
import net.namekdev.theconsole.view.screen.ScreenLayoutCalculator
import net.namekdev.theconsole.view.screen.ScreenMatcher
import net.namekdev.theconsole.view.screen.ScreenMode
import net.namekdev.theconsole.view.utils.WindowSettingsController

class ScreenCommand(
	private val windowController: IWindowController,
	private val windowSettings: WindowSettingsController? = null,
) : ICommand {
	override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
		if (args.isEmpty()) {
			return formatStatus()
		}

		return when (args[0].lowercase()) {
			"status" -> formatStatus()
			"list" -> formatList()
			"next" -> {
				if (windowController.moveToNextScreen()) {
					val current = windowController.currentScreen
					executionContext.output.addTextEntry("Moved to ${current?.displayLabel() ?: "next screen"}", SOMEHOW_GREEN)
				} else {
					executionContext.output.addTextEntry("Only one screen available.")
				}
				null
			}

			"prev", "previous" -> {
				if (windowController.moveToPreviousScreen()) {
					val current = windowController.currentScreen
					executionContext.output.addTextEntry("Moved to ${current?.displayLabel() ?: "previous screen"}", SOMEHOW_GREEN)
				} else {
					executionContext.output.addTextEntry("Only one screen available.")
				}
				null
			}

			"set" -> {
				executionContext.jsUtils.assertInfo(args.size > 1, USAGE)
				val target = args[1]
				when (target.lowercase()) {
					"primary" -> {
						windowController.moveToPrimaryScreen()
						executionContext.output.addTextEntry("Moved to primary screen.", SOMEHOW_GREEN)
					}

					"cursor" -> {
						windowController.moveToCursorScreen()
						executionContext.output.addTextEntry("Moved to cursor screen.", SOMEHOW_GREEN)
					}

					else -> {
						val idx = target.toIntOrNull()
						val moved = if (idx != null) {
							windowController.setScreen(idx)
						} else {
							windowController.setScreen(target)
						}
						executionContext.jsUtils.assertError(moved, "Unknown screen: $target")
						executionContext.output.addTextEntry("Moved to screen $target.", SOMEHOW_GREEN)
					}
				}
				null
			}

			"mode" -> {
				if (args.size == 1) {
					val currentMode = windowSettings?.screenMode?.key ?: windowController.screenMode
					return "Screen mode: $currentMode"
				}
				val parsed = ScreenMode.fromKey(args[1])
				executionContext.jsUtils.assertError(parsed != null, "Invalid screen mode '${args[1]}'. Expected: cursor, primary, chosen")
				if (windowSettings != null) {
					windowSettings.setScreenMode(parsed!!)
				} else {
					windowController.screenMode = parsed!!.key
				}
				executionContext.output.addTextEntry("Screen mode set to: ${parsed.key}", SOMEHOW_GREEN)
				null
			}

			"toggle-mode" -> {
				if (args.size == 1) {
					val currentBehavior = windowSettings?.cursorVisibleBehavior?.key ?: windowController.cursorVisibleBehavior
					return "Cursor visible behavior: $currentBehavior"
				}
				val parsed = CursorVisibleBehavior.fromKey(args[1])
				executionContext.jsUtils.assertError(parsed != null, "Invalid toggle-mode '${args[1]}'. Expected: strict-toggle, summon-or-hide")
				if (windowSettings != null) {
					windowSettings.setCursorVisibleBehavior(parsed!!)
				} else {
					windowController.cursorVisibleBehavior = parsed!!.key
				}
				executionContext.output.addTextEntry("Cursor visible behavior set to: ${parsed.key}", SOMEHOW_GREEN)
				null
			}

			"fallback" -> {
				if (args.size == 1) {
					val currentFallback = windowSettings?.chosenScreenFallback?.key ?: windowController.chosenScreenFallback
					return "Chosen screen fallback: $currentFallback"
				}
				val parsed = ChosenScreenFallback.fromKey(args[1])
				executionContext.jsUtils.assertError(parsed != null, "Invalid fallback '${args[1]}'. Expected: primary, cursor")
				if (windowSettings != null) {
					windowSettings.setChosenScreenFallback(parsed!!)
				} else {
					windowController.chosenScreenFallback = parsed!!.key
				}
				executionContext.output.addTextEntry("Chosen screen fallback set to: ${parsed.key}", SOMEHOW_GREEN)
				null
			}

			"pin" -> {
				val pinned = if (args.size == 1 || args[1].equals("current", ignoreCase = true)) {
					windowController.pinCurrentScreen()
				} else {
					val idx = args[1].toIntOrNull()
					if (idx != null) {
						windowController.pinScreen(idx)
					} else {
						val match = windowController.screens.firstOrNull { it.id.equals(args[1], ignoreCase = true) }
						if (match != null) windowController.pinScreen(match.index) else false
					}
				}
				executionContext.jsUtils.assertError(pinned, "Could not pin screen.")
				executionContext.output.addTextEntry("Pinned screen and switched mode to 'chosen'.", SOMEHOW_GREEN)
				null
			}

			"height" -> {
				if (args.size == 1) {
					val pct = (windowController.getHeightRatioForCurrentScreen() * 100.0).roundToInt()
					return "Current screen height: $pct%"
				}
				if (args[1].equals("reset", ignoreCase = true)) {
					windowController.resetHeightForCurrentScreen()
					executionContext.output.addTextEntry(
						"Reset current screen height to ${(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO * 100).roundToInt()}%.",
						SOMEHOW_GREEN,
					)
					return null
				}
				val arg = args[1].trim()
				val hasPercent = arg.endsWith("%")
				val raw = (if (hasPercent) arg.removeSuffix("%") else arg).toDoubleOrNull()
				executionContext.jsUtils.assertError(
					raw != null && raw.isFinite() && raw > 0.0,
					"Invalid height '${args[1]}'. Example: screen height 45",
				)
				val ratio = if (hasPercent || raw!! > 1.0) raw!! / 100.0 else raw
				windowController.setHeightRatioForCurrentScreen(ratio)
				val appliedPct = (ScreenLayoutCalculator.clampHeightRatio(ratio) * 100.0).roundToInt()
				executionContext.output.addTextEntry("Set current screen height to $appliedPct%.", SOMEHOW_GREEN)
				null
			}

			else -> {
				executionContext.jsUtils.assertInfo(false, USAGE)
				null
			}
		}
	}

	private fun formatStatus(): String {
		val screens = windowController.screens
		val current = windowController.currentScreen
		val modeKey = windowSettings?.screenMode?.key ?: windowController.screenMode
		val toggleModeKey = windowSettings?.cursorVisibleBehavior?.key ?: windowController.cursorVisibleBehavior
		val fallbackKey = windowSettings?.chosenScreenFallback?.key ?: windowController.chosenScreenFallback
		val lines = mutableListOf<String>()
		lines.add("Mode: $modeKey")
		lines.add("Cursor toggle behavior: $toggleModeKey")
		lines.add("Chosen screen fallback: $fallbackKey")
		if (current != null) {
			val pct = (windowController.getHeightRatioForCurrentScreen() * 100.0).roundToInt()
			lines.add("Current screen: ${current.summaryLine(isActive = true, heightRatio = pct / 100.0)}")
		} else {
			lines.add("Current screen: none")
		}
		val chosenFp = windowSettings?.chosenScreen
		if (chosenFp != null) {
			val matched = ScreenMatcher.findMatch(chosenFp, screens)
			if (matched != null) {
				lines.add("Chosen screen: #${matched.index} ${matched.id} (connected)")
			} else {
				lines.add("Chosen screen: ${chosenFp.describe()} (disconnected — using fallback '$fallbackKey')")
			}
		}
		lines.add("Connected screens: ${screens.size}")
		return lines.joinToString("\n")
	}

	private fun formatList(): String {
		val screens = windowController.screens
		if (screens.isEmpty()) {
			return "No screens detected."
		}
		val current = windowController.currentScreen
		val chosenMatched = ScreenMatcher.findMatch(windowSettings?.chosenScreen, screens)
		return screens.joinToString("\n") { screen ->
			val ratio = windowSettings?.getHeightRatio(screen)
			screen.summaryLine(
				isActive = current != null && screen.index == current.index,
				isChosen = chosenMatched != null && screen.index == chosenMatched.index,
				heightRatio = ratio,
			)
		}
	}

	override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> {
		val prefix = if (testArgument == "-noargs") "" else testArgument
		return SUBCOMMANDS.filter { it.startsWith(prefix) }.toTypedArray()
	}

	override fun completeArgument(
		executionContext: IConsoleContext,
		argsBeforeCurrent: List<String>,
		testArgument: String,
	): Array<String> {
		val prefix = if (testArgument == "-noargs") "" else testArgument
		if (argsBeforeCurrent.isEmpty()) {
			return SUBCOMMANDS.filter { it.startsWith(prefix) }.toTypedArray()
		}
		if (argsBeforeCurrent.size == 1) {
			val options = when (argsBeforeCurrent[0].lowercase()) {
				"mode" -> listOf("cursor", "primary", "chosen")
				"toggle-mode" -> listOf("strict-toggle", "summon-or-hide")
				"fallback" -> listOf("primary", "cursor")
				"set" -> listOf("primary", "cursor") + windowController.screens.map { it.index.toString() }
				"pin" -> listOf("current") + windowController.screens.map { it.index.toString() }
				"height" -> listOf("reset", "40", "50", "60")
				else -> emptyList()
			}
			return options.filter { it.startsWith(prefix) }.toTypedArray()
		}
		return emptyArray()
	}

	companion object {
		private val SUBCOMMANDS = arrayOf("status", "list", "set", "next", "prev", "mode", "toggle-mode", "fallback", "pin", "height")
		private const val SOMEHOW_GREEN = ReplCommand.SOMEHOW_GREEN
		private val USAGE = """
			Usage:
			 * screen [status]
			 * screen list
			 * screen set <index|id|primary|cursor>
			 * screen next | prev
			 * screen mode [cursor|primary|chosen]
			 * screen toggle-mode [strict-toggle|summon-or-hide]
			 * screen fallback [primary|cursor]
			 * screen pin [index|id|current]
			 * screen height [percent|reset]
		""".trimIndent()
	}
}
