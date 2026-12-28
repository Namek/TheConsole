package net.namekdev.theconsole.commands

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

	@Test
	fun disposeAndContextDisposeShutDownExecutionAndCompletionExecutors() {
		val dbFile = tempFolder.newFile("executors-dispose.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val input = StubPromptInput()
		val output = RecordingConsoleOutput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val executedLatch = CountDownLatch(1)
		val completedLatch = CountDownLatch(1)

		cmdManager.put("ping", object : ICommand {
			override fun run(executionContext: IConsoleContext, args: Array<String>): Any {
				executedLatch.countDown()
				return "pong"
			}
			override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> {
				completedLatch.countDown()
				return arrayOf("arg1")
			}
		})

		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			input.setLine("ping ")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.TAB, false, false, false, false))
			assertTrue(completedLatch.await(5, TimeUnit.SECONDS))

			input.setLine("ping")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertTrue(executedLatch.await(5, TimeUnit.SECONDS))

			val exec = FxTestSupport.getPrivateField(cls, "executionExecutor") as? ExecutorService
			val comp = FxTestSupport.getPrivateField(cls, "completionExecutor") as? ExecutorService
			assertNotNull("Expected executionExecutor to exist after ENTER", exec)
			assertNotNull("Expected completionExecutor to exist after TAB", comp)

			// Calling ctx.dispose() must also dispose CommandLineService and shut down both executors
			ctx.dispose()

			assertTrue("executionExecutor must be shut down on dispose()", exec!!.isShutdown)
			assertTrue("completionExecutor must be shut down on dispose()", comp!!.isShutdown)
			assertNull(FxTestSupport.getPrivateField(cls, "executionExecutor"))
			assertNull(FxTestSupport.getPrivateField(cls, "completionExecutor"))
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun submittingCommandOnEnterCancelsInFlightStaleTabCompletion() {
		val dbFile = tempFolder.newFile("enter-cancels-tab.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val input = StubPromptInput()
		val output = RecordingConsoleOutput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		val compStarted = CountDownLatch(1)
		val compRelease = CountDownLatch(1)
		val compDone = CountDownLatch(1)
		val cmdRan = CountDownLatch(1)

		cmdManager.put("work", object : ICommand {
			override fun run(executionContext: IConsoleContext, args: Array<String>): Any {
				cmdRan.countDown()
				return "done"
			}
			override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> {
				compStarted.countDown()
				compRelease.await(5, TimeUnit.SECONDS)
				return arrayOf("stale-suggestion").also { compDone.countDown() }
			}
		})

		try {
			input.setLine("work x")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.TAB, false, false, false, false))
			assertTrue(compStarted.await(5, TimeUnit.SECONDS))

			// User submits command with ENTER before TAB completion finishes
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertEquals("", input.text)
			assertTrue(cmdRan.await(5, TimeUnit.SECONDS))

			compRelease.countDown()
			assertTrue(compDone.await(5, TimeUnit.SECONDS))
			Thread.sleep(50)

			assertEquals("Stale TAB completion must not repopulate prompt after ENTER", "", input.text)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun emptyInputEnterAndIdempotentResetHandlerCancelInFlightTabCompletion() {
		// Case 1: Empty-input ENTER invalidates an in-flight TAB completion
		withService { cls, ctx ->
			val input = ctx.input as StubPromptInput
			val output = ctx.output as RecordingConsoleOutput
			val compStarted = CountDownLatch(1)
			val compRelease = CountDownLatch(1)
			val compDone = CountDownLatch(1)

			cls.handler = object : ICommandLineHandler {
				override val name: String = "empty-tab-handler"
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {}
				override fun handleCompletion() {
					compStarted.countDown()
					compRelease.await(5, TimeUnit.SECONDS)
					cls.setInput("stale-from-empty-tab")
					cls.setInputEntry("stale-empty-list")
					compDone.countDown()
				}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean = true
				override fun dispose() {}
			}

			input.setLine("")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.TAB, false, false, false, false))
			assertTrue(compStarted.await(5, TimeUnit.SECONDS))

			// Press ENTER with empty prompt before TAB completion finishes
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))

			compRelease.countDown()
			assertTrue(compDone.await(5, TimeUnit.SECONDS))
			Thread.sleep(50)

			assertEquals("Empty-input ENTER must discard stale TAB input update", "", input.text)
			assertEquals("Empty-input ENTER must discard stale TAB output entry", emptyList<String>(), output.snapshotOrderedEntries())
		}

		// Case 2: Idempotent resetHandler() when already on basicHandler invalidates an in-flight TAB completion
		val dbFile = tempFolder.newFile("idempotent-reset-cancels-tab.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val input = StubPromptInput()
		val output = RecordingConsoleOutput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		val compStarted = CountDownLatch(1)
		val compRelease = CountDownLatch(1)
		val compDone = CountDownLatch(1)
		cmdManager.put("slowcomp", object : ICommand {
			override fun run(executionContext: IConsoleContext, args: Array<String>): Any? = null
			override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> {
				compStarted.countDown()
				compRelease.await(5, TimeUnit.SECONDS)
				return arrayOf("x-stale-reset").also { compDone.countDown() }
			}
		})

		try {
			input.setLine("slowcomp x")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.TAB, false, false, false, false))
			assertTrue(compStarted.await(5, TimeUnit.SECONDS))

			// Handler is already basicHandler; calling resetHandler() must still cancel pending TAB completion
			cls.resetHandler()

			compRelease.countDown()
			assertTrue(compDone.await(5, TimeUnit.SECONDS))
			Thread.sleep(50)

			assertEquals("Idempotent resetHandler() must discard stale TAB completion", "slowcomp x", input.text)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun submitActionExceptionRendersErrorInsideReservedSlotBeforeSubsequentCommand() {
		val dbFile = tempFolder.newFile("submit-action-error-slot.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val input = StubPromptInput()
		val output = RecordingConsoleOutput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		val actionStarted = CountDownLatch(1)
		val releaseAction = CountDownLatch(1)
		val nextCmdFinished = CountDownLatch(1)

		cmdManager.put("after", object : ICommand {
			override fun run(executionContext: IConsoleContext, args: Array<String>): Any {
				nextCmdFinished.countDown()
				return "after-ok"
			}
			override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
		})

		try {
			// Submit an action that blocks briefly, then throws an exception
			assertTrue(
				cls.submitAction {
					actionStarted.countDown()
					assertTrue(releaseAction.await(5, TimeUnit.SECONDS))
					throw IllegalStateException("action-boom")
				}
			)
			assertTrue(actionStarted.await(5, TimeUnit.SECONDS))

			// While the action is still running, submit a subsequent command via ENTER
			input.setLine("after")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))

			releaseAction.countDown()
			assertTrue(nextCmdFinished.await(5, TimeUnit.SECONDS))

			// Wait briefly for after's return value to be added to output
			val deadline = System.currentTimeMillis() + 5_000
			while (System.currentTimeMillis() < deadline && !output.snapshotOrderedEntries().contains("after-ok")) {
				Thread.sleep(10)
			}

			assertEquals(
				"Error thrown by submitAction must stay in the action's reserved slot before subsequent command prompt",
				listOf(
					"ERR:java.lang.IllegalStateException: action-boom",
					"> after",
					"after-ok",
				),
				output.snapshotOrderedEntries(),
			)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun concurrentDisposeBeforeAndDuringHandlerInitNeverLeavesHandlerInitializedOrDoubleDisposed() {
		// Case 1: dispose() runs while previous handler is disposing (before new handler's init() starts)
		withService { cls, _ ->
			val prevDisposing = CountDownLatch(1)
			val releasePrevDispose = CountDownLatch(1)
			val prevDisposeCount = AtomicInteger(0)
			val nextInitCount = AtomicInteger(0)
			val nextDisposeCount = AtomicInteger(0)

			val first = object : ICommandLineHandler {
				override val name: String = "first"
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {}
				override fun handleCompletion() {}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean = true
				override fun dispose() {
					prevDisposeCount.incrementAndGet()
					prevDisposing.countDown()
					releasePrevDispose.await(5, TimeUnit.SECONDS)
				}
			}
			val second = object : ICommandLineHandler {
				override val name: String = "second"
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
					nextInitCount.incrementAndGet()
				}
				override fun handleCompletion() {}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean = true
				override fun dispose() {
					nextDisposeCount.incrementAndGet()
				}
			}

			cls.handler = first

			val switchThread = Thread { cls.handler = second }
			switchThread.start()
			assertTrue(prevDisposing.await(5, TimeUnit.SECONDS))

			// Dispose service while switchThread is in first.dispose() (before second.init())
			cls.dispose()
			releasePrevDispose.countDown()
			switchThread.join(5_000)

			assertEquals("Previous handler should be disposed exactly once", 1, prevDisposeCount.get())
			assertEquals("New handler init() must be skipped when service was disposed beforehand", 0, nextInitCount.get())
			assertEquals("Uninitialized new handler must not be disposed", 0, nextDisposeCount.get())
		}

		// Case 2: dispose() runs while new handler's init() is actively executing
		withService { cls, _ ->
			val initEntered = CountDownLatch(1)
			val releaseInit = CountDownLatch(1)
			val events = java.util.Collections.synchronizedList(ArrayList<String>())
			val disposeCount = AtomicInteger(0)

			val slowInitHandler = object : ICommandLineHandler {
				override val name: String = "slow-init"
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
					events.add("init-start")
					initEntered.countDown()
					releaseInit.await(5, TimeUnit.SECONDS)
					events.add("init-end")
				}
				override fun handleCompletion() {}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean = true
				override fun dispose() {
					disposeCount.incrementAndGet()
					events.add("dispose")
				}
			}

			val switchThread = Thread { cls.handler = slowInitHandler }
			switchThread.start()
			assertTrue(initEntered.await(5, TimeUnit.SECONDS))

			// Dispose service mid-init: must defer disposing slowInitHandler until init() returns
			cls.dispose()
			assertEquals("dispose() must not run while init() is still executing", 0, disposeCount.get())

			releaseInit.countDown()
			switchThread.join(5_000)

			assertEquals("Handler must be disposed exactly once after init() finishes", 1, disposeCount.get())
			assertEquals(listOf("init-start", "init-end", "dispose"), events)
		}
	}

	@Test
	fun beginCancelForDisposePreventsHandlerInitAndAvoidsDoubleDisposeWhenCalledMidInit() {
		// Case 1: handler = ... after beginCancelForDispose() must skip init()
		withService { cls, _ ->
			val initCount = AtomicInteger(0)
			val disposeCount = AtomicInteger(0)
			val rejected = object : ICommandLineHandler {
				override val name: String = "rejected-during-cancel"
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
					initCount.incrementAndGet()
				}
				override fun handleCompletion() {}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean = true
				override fun dispose() {
					disposeCount.incrementAndGet()
				}
			}

			cls.beginCancelForDispose()
			cls.handler = rejected
			cls.dispose()

			assertEquals("handler = ... after beginCancelForDispose() must not call init()", 0, initCount.get())
			assertEquals("Uninitialized handler must not be disposed", 0, disposeCount.get())
		}

		// Case 2: beginCancelForDispose() mid-init(), followed by dispose() after init() returns -> dispose() called once
		withService { cls, _ ->
			val initEntered = CountDownLatch(1)
			val releaseInit = CountDownLatch(1)
			val disposeCount = AtomicInteger(0)
			val events = java.util.Collections.synchronizedList(ArrayList<String>())

			val midInitHandler = object : ICommandLineHandler {
				override val name: String = "mid-init-cancel"
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {
					events.add("init-start")
					initEntered.countDown()
					releaseInit.await(5, TimeUnit.SECONDS)
					events.add("init-end")
				}
				override fun handleCompletion() {}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean = true
				override fun dispose() {
					disposeCount.incrementAndGet()
					events.add("dispose")
				}
			}

			val switchThread = Thread { cls.handler = midInitHandler }
			switchThread.start()
			assertTrue(initEntered.await(5, TimeUnit.SECONDS))

			cls.beginCancelForDispose()
			assertEquals("dispose() must not run while init() is still executing", 0, disposeCount.get())

			releaseInit.countDown()
			switchThread.join(5_000)
			assertEquals("Handler must be disposed once when init() finishes after beginCancelForDispose()", 1, disposeCount.get())

			// Subsequent dispose() must not dispose the handler a second time
			cls.dispose()
			assertEquals("Subsequent dispose() must not double-dispose handler", 1, disposeCount.get())
			assertEquals(listOf("init-start", "init-end", "dispose"), events)
		}
	}

	@Test
	fun submitCommandDoesNotDoubleEchoPromptOnPlainNonSlottedConsoleOutput() {
		val dbFile = tempFolder.newFile("plain-output-single-echo.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val recordedInputs = java.util.Collections.synchronizedList(ArrayList<String>())
		val recordedTexts = java.util.Collections.synchronizedList(ArrayList<String>())
		val doneLatch = CountDownLatch(1)

		// Plain IConsoleOutput that does NOT implement ISlottedConsoleOutput
		val plainOutput = object : IConsoleOutput {
			private fun entry(initial: String) = object : IConsoleOutputEntry {
				override val isValid: Boolean = true
				override var text: String? = initial
				override var type: Int = 0
			}

			override fun addTextEntry(text: String?): IConsoleOutputEntry {
				val value = text ?: ""
				recordedTexts.add(value)
				if (value == "plain-result") {
					doneLatch.countDown()
				}
				return entry(value)
			}

			override fun addTextEntry(text: String?, colorHex: Int): IConsoleOutputEntry = addTextEntry(text)
			override fun addErrorEntry(text: String?): IConsoleOutputEntry = entry(text ?: "")
			override fun addInputEntry(text: String?): IConsoleOutputEntry {
				val value = text ?: ""
				recordedInputs.add(value)
				return entry(value)
			}

			override fun clear() {}
		}

		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, plainOutput)
		val cmdManager = CommandManager(db)
		cmdManager.put("plaincmd", object : ICommand {
			override fun run(executionContext: IConsoleContext, args: Array<String>): Any = "plain-result"
			override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
		})
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			input.setLine("plaincmd")
			cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))
			assertTrue("Timed out waiting for plaincmd result", doneLatch.await(5, TimeUnit.SECONDS))

			assertEquals("Plain non-slotted IConsoleOutput must receive addInputEntry exactly once", listOf("plaincmd"), recordedInputs)
			assertEquals(listOf("plain-result"), recordedTexts)
		} finally {
			cls.dispose()
			ctx.dispose()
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
