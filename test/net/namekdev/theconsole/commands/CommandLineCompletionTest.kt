package net.namekdev.theconsole.commands

import java.nio.file.Files
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class CommandLineCompletionTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun tabCompletionOnAliasCommandCompletesSubcommandsAndAliasesWithoutThrowing() {
		val dbFile = tempFolder.newFile("alias-completion.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			cmdManager.aliases.put("ll", "ls")
			cmdManager.aliases.put("greet", "echo hi")

			// `alias ` -> displays list/remove suggestions without throwing
			input.setLine("alias ")
			cls.handler.handleCompletion()
			assertEquals("alias ", input.text)
			assertTrue(output.texts.any { it.contains("list") && it.contains("remove") })

			// `alias rem` -> completes to `alias remove`
			output.texts.clear()
			input.setLine("alias rem")
			cls.handler.handleCompletion()
			assertEquals("alias remove", input.text)

			// `alias remove gr` -> completes existing alias name `greet`
			input.setLine("alias remove gr")
			cls.handler.handleCompletion()
			assertEquals("alias remove greet", input.text)

			// `alias unknownprefix` -> safe no-op
			input.setLine("alias unknownprefix")
			cls.handler.handleCompletion()
			assertEquals("alias unknownprefix", input.text)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun tabCompletionOnSpacedPathAtStartOfPromptDoesNotThrow() {
		val dbFile = tempFolder.newFile("path-completion.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val root = tempFolder.newFolder("My Folder").toPath()
		val targetDir = Files.createDirectory(root.resolve("Target Subdir"))

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val partialPath = "${PathUtils.normalize(root.toAbsolutePath())}/Tar"
			val expectedPath = PathUtils.normalize(targetDir.toAbsolutePath())

			// Starts at pos 0 with a space inside the path (command == null, token.pos == 0, currentLine == "")
			input.setLine(partialPath)
			cls.handler.handleCompletion()

			assertEquals("`$expectedPath`", input.text)
			assertEquals(expectedPath.length + 1, input.cursorPosition)

			// Unclosed double quote after a command completes cleanly inside matching quotes
			input.setLine("""cd "$partialPath""")
			cls.handler.handleCompletion()
			assertEquals("""cd "$expectedPath"""", input.text)
			assertEquals("""cd "$expectedPath""".length, input.cursorPosition)

			// Unclosed backtick after a command completes cleanly inside matching backticks
			input.setLine("cd `$partialPath")
			cls.handler.handleCompletion()
			assertEquals("cd `$expectedPath`", input.text)
			assertEquals("cd `$expectedPath".length, input.cursorPosition)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun tabCompletionWithEmptyCommonPrefixPreservesInputAndShowsSuggestions() {
		val dbFile = tempFolder.newFile("empty-prefix-completion.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			cmdManager.put("mycmd", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? = null
				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> =
					arrayOf("alpha", "beta")
			})

			// Multiple suggestions with no common prefix must not erase typed partial argument
			input.setLine("mycmd xyz")
			cls.handler.handleCompletion()
			assertEquals("mycmd xyz", input.text)
			assertEquals("mycmd xyz".length, input.cursorPosition)
			assertTrue(output.texts.any { it == "alpha\nbeta" })

			// Unclosed quote with multiple non-prefix-sharing suggestions must not turn `alias "` into `alias ""`
			output.texts.clear()
			input.setLine("alias \"")
			cls.handler.handleCompletion()
			assertEquals("alias \"", input.text)
			assertEquals("alias \"".length, input.cursorPosition)
			assertTrue(output.texts.any { it.contains("list") && it.contains("remove") })
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun tabCompletionMidLineAfterCommandNameDoesNotDuplicateTrailingText() {
		val dbFile = tempFolder.newFile("midline-completion.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			cmdManager.put("mycmd", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? = null
				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> =
					if (testArgument == "-noargs") arrayOf("arg1") else emptyArray()
			})
			cmdManager.put("multi", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? = null
				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> =
					if (testArgument == "-noargs") arrayOf("alpha1", "alpha2") else emptyArray()
			})

			// Single suggestion mid-line after command name inserts cleanly without duplicating trailing text
			input.text = "mycmd  tail"
			input.cursorPosition = 6
			cls.handler.handleCompletion()
			assertEquals("mycmd arg1 tail", input.text)
			assertEquals(10, input.cursorPosition)

			// Multiple suggestions with common prefix mid-line insert common prefix without duplicating trailing text
			output.texts.clear()
			input.text = "multi  tail"
			input.cursorPosition = 6
			cls.handler.handleCompletion()
			assertEquals("multi alpha tail", input.text)
			assertEquals(11, input.cursorPosition)
			assertTrue(output.texts.any { it == "alpha1\nalpha2" })

			// Multiple suggestions with empty common prefix mid-line preserve line and cursor without duplicating tail
			output.texts.clear()
			input.text = "alias  foo"
			input.cursorPosition = 6
			cls.handler.handleCompletion()
			assertEquals("alias  foo", input.text)
			assertEquals(6, input.cursorPosition)
			assertTrue(output.texts.any { it.contains("list") && it.contains("remove") })
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}
}
