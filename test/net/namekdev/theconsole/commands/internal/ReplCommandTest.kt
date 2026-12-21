package net.namekdev.theconsole.commands.internal

import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.repl.api.IReplInstantiator
import net.namekdev.theconsole.repl.builtin.JsCommandLineHandler
import net.namekdev.theconsole.scripts.execution.ScriptAssertError
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class ReplCommandTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun replSetReportsAssertErrorsForInvalidNamesAndIndicesAndAcceptsValidOnes() {
		val dbFile = tempFolder.newFile("repl-cmd.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val replManager = ReplManager()
		val replCommand = ReplCommand(replManager)
		val cmdManager = CommandManager(db)
		cmdManager.put("repl", replCommand)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			// Direct ReplCommand.run throws ScriptAssertError (not NumberFormatException) for invalid inputs
			for (badArg in listOf("nonexistent", "-1", "999", "99999999999999999999")) {
				try {
					replCommand.run(ctx, arrayOf("set", badArg))
					fail("Expected ScriptAssertError for 'repl set $badArg'")
				} catch (err: ScriptAssertError) {
					assertTrue("Expected error assertion for '$badArg'", err.isError)
					assertTrue("Expected non-empty error text for '$badArg'", err.text.isNotEmpty())
				}
			}

			// Executing through CommandLineHandler renders errors to output without throwing
			for (badArg in listOf("nonexistent", "-1", "999")) {
				output.reset()
				cls.handler.handleExecution("repl set $badArg", cls, ctx)
				assertEquals("Expected single error entry for 'repl set $badArg'", 1, output.errors.size)
			}

			// Valid set by exact name succeeds
			val jsReplName = JsCommandLineHandler::class.java.name
			output.reset()
			cls.handler.handleExecution("repl set $jsReplName", cls, ctx)
			assertTrue("Expected no errors, got: ${output.errors}", output.errors.isEmpty())
			assertEquals(jsReplName, replManager.getCurrentRepl(ctx).name)

			// Reset back to basic handler, then set by valid index 0
			replManager.resetRepl(ctx)
			output.reset()
			cls.handler.handleExecution("repl set 0", cls, ctx)
			assertTrue("Expected no errors, got: ${output.errors}", output.errors.isEmpty())
			assertEquals(replManager.listAvailableReplNames()[0], replManager.getCurrentRepl(ctx).name)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun replSetTabCompletionDoesNotWrapSetInBackticksAndQuotesOnlySpacedReplNames() {
		val dbFile = tempFolder.newFile("repl-tab.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val replManager = ReplManager()
		val replCommand = ReplCommand(replManager)
		val cmdManager = CommandManager(db)
		cmdManager.put("repl", replCommand)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val jsReplName = JsCommandLineHandler::class.java.name

			// 1) `repl ` lists subcommands without modifying `repl `
			output.reset()
			input.setLine("repl ")
			cls.handler.handleCompletion()
			assertEquals("repl ", input.text)
			assertTrue(output.texts.any { it.contains("list") && it.contains("set") && it.contains("reset") })

			// 2) `repl set ` with single available REPL completes cleanly without backticks around `set`
			output.reset()
			input.setLine("repl set ")
			cls.handler.handleCompletion()
			assertEquals("repl set $jsReplName", input.text)

			// Executing the completed line switches cleanly to JsCommandLineHandler
			cls.handler.handleExecution(input.text!!, cls, ctx)
			assertTrue("Expected no errors, got: ${output.errors}", output.errors.isEmpty())
			assertEquals(jsReplName, replManager.getCurrentRepl(ctx).name)
			replManager.resetRepl(ctx)

			// 3) `repl set net` completes cleanly without backticks around `set`
			output.reset()
			input.setLine("repl set net")
			cls.handler.handleCompletion()
			assertEquals("repl set $jsReplName", input.text)

			// 4) Spaced REPL name wraps ONLY the REPL name in backticks, and executing it switches cleanly
			val spacedReplName = "user's scripts/my mod"
			val spacedHandler = stubReplHandler(spacedReplName)
			replManager.putDynamicRepl(object : IReplInstantiator {
				override val name: String = spacedReplName
				override fun instantiate(context: IConsoleContext): ICommandLineHandler = spacedHandler
			})

			output.reset()
			input.setLine("repl set user")
			cls.handler.handleCompletion()
			assertEquals("repl set `$spacedReplName`", input.text)

			cls.handler.handleExecution(input.text!!, cls, ctx)
			assertTrue("Executing completed spaced REPL command must not error, got: ${output.errors}", output.errors.isEmpty())
			assertEquals(spacedReplName, replManager.getCurrentRepl(ctx).name)
			replManager.resetRepl(ctx)

			// 5) Multiple REPLs sharing a prefix display suggestions and complete common prefix without backticks around `set`
			replManager.putDynamicRepl(object : IReplInstantiator {
				override val name: String = "scripts/demo_a"
				override fun instantiate(context: IConsoleContext): ICommandLineHandler = stubReplHandler(name)
			})
			replManager.putDynamicRepl(object : IReplInstantiator {
				override val name: String = "scripts/demo_b"
				override fun instantiate(context: IConsoleContext): ICommandLineHandler = stubReplHandler(name)
			})

			output.reset()
			input.setLine("repl set scripts/")
			cls.handler.handleCompletion()
			assertEquals("repl set scripts/demo_", input.text)
			assertTrue(output.texts.any { it.contains("scripts/demo_a") && it.contains("scripts/demo_b") })

			// `repl set ` with multiple distinct REPLs displays suggestions without wrapping `set` in backticks
			output.reset()
			input.setLine("repl set ")
			cls.handler.handleCompletion()
			assertEquals("repl set ", input.text)
			assertTrue(output.texts.any { it.contains(jsReplName) && it.contains("scripts/demo_a") && it.contains(spacedReplName) })
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	private fun stubReplHandler(replName: String): ICommandLineHandler = object : ICommandLineHandler {
		override val name: String = replName
		override fun init(context: IConsoleContext, utils: ICommandLineUtils) {}
		override fun handleCompletion() {}
		override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean = true
		override fun dispose() {}
	}
}
