package net.namekdev.theconsole.commands

import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class CommandLineServiceTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun resetHandlerCalledInsideInitLeavesBasicHandlerActive() {
		withService { cls, _ ->
			val basicHandler = cls.handler
			assertTrue(basicHandler is CommandLineHandler)

			val events = ArrayList<String>()
			val failingRepl = object : ICommandLineHandler {
				override val name: String = "failing-repl"

				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
					events.add("failing:init")
					context.commandLineService.resetHandler()
				}

				override fun handleCompletion() {}

				override fun handleExecution(
					input: String,
					utils: ICommandLineUtils,
					context: IConsoleContext,
				): Boolean = true

				override fun dispose() {
					events.add("failing:dispose")
				}
			}

			cls.handler = failingRepl

			assertSame(
				"Calling resetHandler() inside init() must leave basicHandler active",
				basicHandler,
				cls.handler,
			)
			assertEquals(listOf("failing:init", "failing:dispose"), events)
		}
	}

	@Test
	fun switchingBetweenCustomHandlersDisposesPreviousBeforeInitializingNext() {
		withService { cls, _ ->
			val events = ArrayList<String>()

			fun recordingHandler(tag: String, resetInInit: Boolean = false): ICommandLineHandler =
				object : ICommandLineHandler {
					override val name: String = tag

					override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
						events.add("$tag:init")
						if (resetInInit) {
							context.commandLineService.resetHandler()
						}
					}

					override fun handleCompletion() {}

					override fun handleExecution(
						input: String,
						utils: ICommandLineUtils,
						context: IConsoleContext,
					): Boolean = true

					override fun dispose() {
						events.add("$tag:dispose")
					}
				}

			val basicHandler = cls.handler
			val first = recordingHandler("first")
			val second = recordingHandler("second")
			val thirdFailing = recordingHandler("third", resetInInit = true)

			cls.handler = first
			assertSame(first, cls.handler)

			cls.handler = second
			assertSame(second, cls.handler)

			// Switching from a custom handler to a failing handler disposes second, initializes third,
			// and third's resetHandler() disposes third and restores basicHandler.
			cls.handler = thirdFailing
			assertSame(basicHandler, cls.handler)

			assertEquals(
				listOf(
					"first:init",
					"first:dispose",
					"second:init",
					"second:dispose",
					"third:init",
					"third:dispose",
				),
				events,
			)
		}
	}

	@Test
	fun graalJsNullAndUndefinedSetInputAndPromptSetTextClearInputWithoutNpe() {
		withService { cls, ctx ->
			ctx.jsEnv.bindObject("utils", cls)
			ctx.jsEnv.bindObject("context", ctx)

			cls.setInput("initial text", 5)
			assertEquals("initial text", cls.getInput())
			assertEquals(5, cls.inputCursorPosition)

			assertEquals("ok", ctx.jsEnv.eval("utils.setInput(null); 'ok'"))
			assertEquals("", cls.getInput())
			assertEquals(0, cls.inputCursorPosition)

			cls.setInput("something")
			assertEquals("ok", ctx.jsEnv.eval("utils.setInput(undefined, 0); 'ok'"))
			assertEquals("", cls.getInput())
			assertEquals(0, cls.inputCursorPosition)

			cls.setInput("non-empty")
			assertEquals("ok", ctx.jsEnv.eval("context.input.setText(null); 'ok'"))
			assertEquals("", cls.getInput())

			cls.setInput("non-empty-2")
			assertEquals("ok", ctx.jsEnv.eval("context.input.setText(undefined); 'ok'"))
			assertEquals("", cls.getInput())
		}
	}

	private fun withService(block: (CommandLineService, ConsoleContext) -> Unit) {
		val dbFile = tempFolder.newFile()
		val db = Database()
		db.load(dbFile.absolutePath)

		val ctx = ConsoleContext(mock(IWindowController::class.java), StubPromptInput(), RecordingConsoleOutput())
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			block(cls, ctx)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}
}
