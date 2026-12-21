package net.namekdev.theconsole.commands

import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class CommandLineTokenizationTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun preservesShellCharactersFlagsUrlsTildeNegativeNumbersAndQuotes() {
		withHarness { h ->
			val captured = ArrayList<Array<String>>()
			val captureCmd = object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
					captured.add(args)
					return null
				}

				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			}
			h.cmdManager.put("cd", captureCmd)
			h.cmdManager.put("random", captureCmd)
			h.cmdManager.put("www", captureCmd)
			h.cmdManager.put("echo", captureCmd)

			h.exec("cd ~")
			assertArrayEquals(arrayOf("~"), captured.last())

			h.exec("random -10 10")
			assertArrayEquals(arrayOf("-10", "10"), captured.last())

			h.exec("www https://example.com/?a=1&b=2#top")
			assertArrayEquals(arrayOf("https://example.com/?a=1&b=2#top"), captured.last())

			h.exec("echo --flag=value -v user@host 100% a+b")
			assertArrayEquals(arrayOf("--flag=value", "-v", "user@host", "100%", "a+b"), captured.last())

			h.exec("""echo "hello world" 'single arg' `backtick arg` "" '' ``""")
			assertArrayEquals(arrayOf("hello world", "single arg", "backtick arg", "", "", ""), captured.last())
		}
	}

	@Test
	fun preservesMidWordApostrophesAndQuotesWithoutSwallowingSubsequentArgs() {
		withHarness { h ->
			val captured = ArrayList<Array<String>>()
			val captureCmd = object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
					captured.add(args)
					return null
				}

				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			}
			h.cmdManager.put("cd", captureCmd)
			h.cmdManager.put("echo", captureCmd)
			h.cmdManager.put("wikipedia", captureCmd)

			h.exec("cd C:/Users/user's/docs")
			assertArrayEquals(arrayOf("C:/Users/user's/docs"), captured.last())

			h.exec("""echo user's "hello world"""")
			assertArrayEquals(arrayOf("user's", "hello world"), captured.last())

			h.exec("wikipedia don't stop")
			assertArrayEquals(arrayOf("don't", "stop"), captured.last())

			h.exec("echo it's a 'nice' day")
			assertArrayEquals(arrayOf("it's", "a", "nice", "day"), captured.last())
		}
	}

	@Test
	fun hyphenatedAliasCreateExpandAndRemoveWorkCleanly() {
		withHarness { h ->
			val captured = ArrayList<Array<String>>()
			h.cmdManager.put("echo", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
					captured.add(args)
					return args.joinToString("|")
				}

				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			})

			h.exec("alias my-alias echo --flag=value -v")
			assertTrue("Alias creation should not error: ${h.output.errors}", h.output.errors.isEmpty())
			assertEquals("echo --flag=value -v", h.cmdManager.aliases.get("my-alias"))

			h.output.reset()
			h.exec("""my-alias -10 "spaced arg"""")
			assertTrue("Alias execution should not error: ${h.output.errors}", h.output.errors.isEmpty())
			assertArrayEquals(arrayOf("--flag=value", "-v", "-10", "spaced arg"), captured.last())

			h.output.reset()
			h.exec("alias remove my-alias")
			assertTrue("Alias removal should not error: ${h.output.errors}", h.output.errors.isEmpty())
			assertNull("Alias 'my-alias' should be removed", h.cmdManager.aliases.get("my-alias"))
		}
	}

	@Test
	fun jsExpressionFallbackWorksWhenFirstTokenIsNotCommandOrAlias() {
		withHarness { h ->
			h.cmdManager.put("hello", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any = "CMD_HELLO"
				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			})

			h.output.reset()
			h.exec("1 + 2")
			assertEquals(listOf("3"), h.output.texts)
			assertTrue(h.output.errors.isEmpty())

			h.output.reset()
			h.exec("1+2")
			assertEquals(listOf("3"), h.output.texts)
			assertTrue(h.output.errors.isEmpty())

			h.output.reset()
			h.exec("[10, 20].map(x => x * 2).join(',')")
			assertEquals(listOf("20,40"), h.output.texts)
			assertTrue(h.output.errors.isEmpty())

			// Quoted JS string matching a registered command name falls back to JS instead of running the command
			h.output.reset()
			h.exec("\"hello\" + '!'")
			assertEquals(listOf("hello!"), h.output.texts)
			assertTrue(h.output.errors.isEmpty())
		}
	}

	private fun withHarness(block: (Harness) -> Unit) {
		val dbFile = tempFolder.newFile()
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			block(Harness(output, ctx, cmdManager, cls))
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	private class Harness(
		val output: RecordingConsoleOutput,
		val ctx: ConsoleContext,
		val cmdManager: CommandManager,
		val cls: CommandLineService,
	) {
		fun exec(line: String) {
			cls.handler.handleExecution(line, cls, ctx)
		}
	}
}
