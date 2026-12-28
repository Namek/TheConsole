package net.namekdev.theconsole.commands

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchEvent
import java.util.LinkedList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import javafx.scene.control.TextField
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.web.WebView
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.commands.internal.ReplCommand
import net.namekdev.theconsole.commands.internal.ScriptCommand
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.ResetCommandLineHandlerEvent
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.repl.builtin.JsCommandLineHandler
import net.namekdev.theconsole.scripts.JsFilesManager
import net.namekdev.theconsole.scripts.execution.ScriptAssertError
import net.namekdev.theconsole.state.AppStateManager
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.FxTestSupport.flushFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.getPrivateField
import net.namekdev.theconsole.testutil.FxTestSupport.runOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.runVoidOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.waitForWebViewLoaded
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.utils.RecursiveWatcher
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.components.ConsoleTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class AsyncCommandExecutionFxTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun slowCommandRunsOffFxThreadStreamsLiveOutputAndKeepsFxResponsive() {
		withTabHarness { h ->
			val ranOnFx = AtomicBoolean(true)
			val startedLatch = CountDownLatch(1)
			val releaseLatch = CountDownLatch(1)
			val finishedLatch = CountDownLatch(1)
			val liveEntryRef = AtomicReference<IConsoleOutputEntry?>()

			h.cmdManager.put("slow", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any {
					ranOnFx.set(Platform.isFxApplicationThread())
					val progress = executionContext.output.addTextEntry("progress: 0%")
					liveEntryRef.set(progress)
					executionContext.proxy.log("stream-1")
					startedLatch.countDown()

					assertTrue("Timed out waiting to release slow command", releaseLatch.await(10, TimeUnit.SECONDS))
					progress.text = "progress: 100%"
					executionContext.proxy.log("stream-2")
					finishedLatch.countDown()
					return "done-slow"
				}

				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			})

			// Press ENTER on the FX thread — must return immediately without blocking
			val enterDurationMs = runOnFxThread {
				h.prompt.text = "slow"
				h.prompt.positionCaret(4)
				val start = System.nanoTime()
				h.cls.handle(keyPressed(KeyCode.ENTER))
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
			}
			assertTrue("ENTER handler must not block FX thread (took ${enterDurationMs}ms)", enterDurationMs < 500)
			assertTrue("Slow command should start executing on worker thread", startedLatch.await(5, TimeUnit.SECONDS))
			assertFalse("Command must execute off the JavaFX Application Thread", ranOnFx.get())

			// FX thread must remain responsive AND live incremental output must render BEFORE command completes
			waitUntil(3000) {
				getPreTexts(h.webView).containsAll(listOf("> slow", "progress: 0%", "stream-1"))
			}
			assertEquals("Prompt input should be cleared immediately on ENTER", "", runOnFxThread { h.prompt.text })
			assertEquals(listOf("> slow", "progress: 0%", "stream-1"), getPreTexts(h.webView))

			// Release slow command and verify live entry update + remaining output render directly in place
			releaseLatch.countDown()
			assertTrue("Slow command should finish", finishedLatch.await(5, TimeUnit.SECONDS))
			waitUntil(3000) {
				getPreTexts(h.webView) == listOf("> slow", "progress: 100%", "stream-1", "stream-2", "done-slow")
			}

			assertNotNull(liveEntryRef.get())
			assertEquals(
				"No duplicate prompt entry and exact visual order expected",
				listOf("> slow", "progress: 100%", "stream-1", "stream-2", "done-slow"),
				getPreTexts(h.webView),
			)
			assertEquals("No leftover comment anchors after command finishes", 0, getCommentCount(h.webView))
		}
	}

	@Test
	fun strictFifoOrderAndReservedOutputPlacementWithConcurrentSubmissionAndGeneralLogs() {
		withTabHarness { h ->
			val cmdAStarted = CountDownLatch(1)
			val releaseCmdA = CountDownLatch(1)
			val cmdBStartedBeforeAFinished = AtomicBoolean(false)
			val cmdAFinished = AtomicBoolean(false)
			val cmdBFinished = CountDownLatch(1)
			val executionOrder = ArrayList<String>()

			h.cmdManager.put("cmdA", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any {
					synchronized(executionOrder) { executionOrder.add("A-start") }
					executionContext.proxy.log("A-step-1")
					cmdAStarted.countDown()

					assertTrue(releaseCmdA.await(10, TimeUnit.SECONDS))
					executionContext.proxy.log("A-step-2")
					executionContext.proxy.error("A-err")
					// Also verify Utils.requestUrl invalid-space errorStream routes into A's reserved slot
					executionContext.jsUtils.requestUrl("http://bad url")
					synchronized(executionOrder) { executionOrder.add("A-end") }
					cmdAFinished.set(true)
					return "A-return"
				}

				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			})

			h.cmdManager.put("cmdB", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
					if (!cmdAFinished.get()) {
						cmdBStartedBeforeAFinished.set(true)
					}
					synchronized(executionOrder) { executionOrder.add("B-start") }
					executionContext.proxy.log("B-line-1")
					synchronized(executionOrder) { executionOrder.add("B-end") }
					cmdBFinished.countDown()
					throw ScriptAssertError("B-assert-err", true)
				}

				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			})

			// 1) Submit cmdA
			runVoidOnFxThread {
				h.prompt.text = "cmdA"
				h.cls.handle(keyPressed(KeyCode.ENTER))
			}
			assertTrue(cmdAStarted.await(5, TimeUnit.SECONDS))

			// 2) While cmdA is still running, submit cmdB AND inject an unrelated background log
			runVoidOnFxThread {
				h.prompt.text = "cmdB"
				h.cls.handle(keyPressed(KeyCode.ENTER))
			}
			val bgThread = Thread {
				h.tab.consoleOutput.addTextEntry("general-bg-log")
			}
			bgThread.start()
			bgThread.join(2000)

			// Verify both prompts and the background log are visible while cmdA is still blocked
			waitUntil(3000) {
				getPreTexts(h.webView) == listOf("> cmdA", "A-step-1", "> cmdB", "general-bg-log")
			}

			// 3) Release cmdA and wait for cmdB to complete
			releaseCmdA.countDown()
			assertTrue("cmdB should finish after cmdA", cmdBFinished.await(5, TimeUnit.SECONDS))

			val expectedOrder = listOf(
				"> cmdA",
				"A-step-1",
				"A-step-2",
				"A-err",
				"Utils.requestUrl() received url containing spaces. Use encodeURI() !",
				"A-return",
				"> cmdB",
				"B-line-1",
				"B-assert-err",
				"general-bg-log",
			)
			waitUntil(3000) { getPreTexts(h.webView) == expectedOrder }

			assertFalse("cmdB must never start before cmdA finishes (strict FIFO)", cmdBStartedBeforeAFinished.get())
			assertEquals(listOf("A-start", "A-end", "B-start", "B-end"), executionOrder)
			assertEquals(expectedOrder, getPreTexts(h.webView))
			assertEquals("All reserved slot markers should be removed after completion", 0, getCommentCount(h.webView))
		}
	}

	@Test
	fun staleTabCompletionIsCancelledWhenInputChangesEscapeEnterOrHandlerSwitches() {
		withTabHarness { h ->
			val compStarted = AtomicReference(CountDownLatch(1))
			val compRelease = AtomicReference(CountDownLatch(1))
			val compFinished = AtomicReference(CountDownLatch(1))
			val compRanOnFx = AtomicBoolean(true)
			val suggestionsToReturn = AtomicReference(arrayOf("completed-arg"))

			h.cmdManager.put("slowcomp", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? = "ran:${args.joinToString(",")}"
				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String> {
					compRanOnFx.set(Platform.isFxApplicationThread())
					compStarted.get().countDown()
					compRelease.get().await(10, TimeUnit.SECONDS)
					return suggestionsToReturn.get().also {
						compFinished.get().countDown()
					}
				}
			})

			// Case 1: User edits input while TAB completion is in flight -> stale completion must be discarded
			runVoidOnFxThread {
				h.prompt.text = "slowcomp a"
				h.prompt.positionCaret(10)
				h.cls.handle(keyPressed(KeyCode.TAB))
			}
			assertTrue("Completion should start on background thread", compStarted.get().await(5, TimeUnit.SECONDS))
			assertFalse("TAB completion must run off the FX thread", compRanOnFx.get())

			// User keeps typing before completion finishes
			runVoidOnFxThread {
				h.prompt.text = "slowcomp abc"
				h.prompt.positionCaret(12)
			}
			compRelease.get().countDown()
			assertTrue(compFinished.get().await(5, TimeUnit.SECONDS))
			flushFxThread()
			flushFxThread()

			assertEquals("Stale TAB completion must not overwrite user's edited input", "slowcomp abc", runOnFxThread { h.prompt.text })
			assertEquals(12, runOnFxThread { h.prompt.caretPosition })

			// Case 2: Multiple suggestions (setInputEntry) cancelled by ESCAPE must not emit stale suggestion list
			compStarted.set(CountDownLatch(1))
			compRelease.set(CountDownLatch(1))
			compFinished.set(CountDownLatch(1))
			suggestionsToReturn.set(arrayOf("optOne", "optTwo"))

			runVoidOnFxThread {
				h.prompt.text = "slowcomp o"
				h.prompt.positionCaret(10)
				h.cls.handle(keyPressed(KeyCode.TAB))
			}
			assertTrue(compStarted.get().await(5, TimeUnit.SECONDS))

			runVoidOnFxThread {
				h.cls.handle(keyPressed(KeyCode.ESCAPE))
			}
			compRelease.get().countDown()
			assertTrue(compFinished.get().await(5, TimeUnit.SECONDS))
			flushFxThread()
			flushFxThread()

			assertEquals("", runOnFxThread { h.prompt.text })
			assertTrue("Stale completion after ESCAPE must not write suggestions to output", getPreTexts(h.webView).isEmpty())

			// Case 3: Unmodified input DOES apply async completion cleanly
			compStarted.set(CountDownLatch(1))
			compRelease.set(CountDownLatch(1))
			compFinished.set(CountDownLatch(1))
			suggestionsToReturn.set(arrayOf("matched"))

			runVoidOnFxThread {
				h.prompt.text = "slowcomp m"
				h.prompt.positionCaret(10)
				h.cls.handle(keyPressed(KeyCode.TAB))
			}
			assertTrue(compStarted.get().await(5, TimeUnit.SECONDS))
			compRelease.get().countDown()
			assertTrue(compFinished.get().await(5, TimeUnit.SECONDS))

			waitUntil(3000) { runOnFxThread { h.prompt.text } == "slowcomp matched" }
			assertEquals(16, runOnFxThread { h.prompt.caretPosition })

			// Case 4: Switching handler while completion is in flight discards stale completion
			compStarted.set(CountDownLatch(1))
			compRelease.set(CountDownLatch(1))
			compFinished.set(CountDownLatch(1))
			suggestionsToReturn.set(arrayOf("should-not-apply"))

			runVoidOnFxThread {
				h.prompt.text = "slowcomp s"
				h.prompt.positionCaret(10)
				h.cls.handle(keyPressed(KeyCode.TAB))
			}
			assertTrue(compStarted.get().await(5, TimeUnit.SECONDS))
			h.cls.handler = JsCommandLineHandler()
			compRelease.get().countDown()
			assertTrue(compFinished.get().await(5, TimeUnit.SECONDS))
			flushFxThread()
			flushFxThread()

			assertEquals("Stale completion after handler switch must be discarded", "slowcomp s", runOnFxThread { h.prompt.text })
		}
	}

	@Test
	fun replSwitchCtrlEResetAndBusyTabClosureWorkCleanlyOffFxThread() {
		val settingsDir = tempFolder.newFolder("async-lifecycle-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)

		val tab = runOnFxThread { ConsoleTab() }
		val webView = getPrivateField(tab, "webView") as WebView
		val prompt = getPrivateField(tab, "promptInput") as TextField
		waitForWebViewLoaded(webView)

		val ctx = manager.createContext(tab.consolePromptInput, tab.consoleOutput)
		manager.setCurrentTabByContext(ctx)
		flushFxThread()

		val cls = ctx.commandLineService as CommandLineService
		val cmdManager = getPrivateField(manager, "commandManager") as CommandManager
		val replManager = getPrivateField(manager, "replManager") as ReplManager

		try {
			// 1) Queue `repl set JsCommandLineHandler` immediately followed by JS expression `21 * 2`
			val jsReplName = JsCommandLineHandler::class.java.name
			runVoidOnFxThread {
				prompt.text = "repl set $jsReplName"
				cls.handle(keyPressed(KeyCode.ENTER))
				prompt.text = "21 * 2"
				cls.handle(keyPressed(KeyCode.ENTER))
			}

			waitUntil(3000) {
				getPreTexts(webView).contains("42") && replManager.getCurrentRepl(ctx) is JsCommandLineHandler
			}
			val textsAfterRepl = getPreTexts(webView)
			val setIdx = textsAfterRepl.indexOf("> repl set $jsReplName")
			val changedIdx = textsAfterRepl.indexOf("REPL changed to: $jsReplName")
			val exprIdx = textsAfterRepl.indexOf("> 21 * 2")
			val resultIdx = textsAfterRepl.indexOf("42")
			assertTrue("Expected ordered REPL switch + eval, got: $textsAfterRepl", setIdx in 0 until changedIdx)
			assertTrue("Expected REPL change output before next prompt, got: $textsAfterRepl", changedIdx < exprIdx)
			assertTrue("Expected eval result right after eval prompt, got: $textsAfterRepl", exprIdx < resultIdx)

			// 2) Ctrl+E reset while a slow command is running must not block FX thread and runs in FIFO order
			val blockerStarted = CountDownLatch(1)
			val releaseBlocker = CountDownLatch(1)
			val slowHandler = object : ICommandLineHandler {
				override val name: String = "slow-repl"
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {}
				override fun handleCompletion() {}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean {
					context.output.addInputEntry(input)
					blockerStarted.countDown()
					releaseBlocker.await(10, TimeUnit.SECONDS)
					context.output.addTextEntry("slow-repl-done")
					return true
				}
				override fun dispose() {
					ctx.output.addTextEntry("slow-repl-disposed")
				}
			}
			cls.handler = slowHandler

			runVoidOnFxThread {
				prompt.text = "hold"
				cls.handle(keyPressed(KeyCode.ENTER))
			}
			assertTrue(blockerStarted.await(5, TimeUnit.SECONDS))

			// Trigger Ctrl+E on FX thread while slow-repl is blocked — must return immediately!
			val ctrlEDurationMs = runOnFxThread {
				val start = System.nanoTime()
				Events.post(ResetCommandLineHandlerEvent())
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
			}
			assertTrue("Ctrl+E reset must not block FX thread (took ${ctrlEDurationMs}ms)", ctrlEDurationMs < 500)

			// Submit a command right after Ctrl+E — it must execute on default CommandLineHandler after reset!
			runVoidOnFxThread {
				prompt.text = "10 + 5"
				cls.handle(keyPressed(KeyCode.ENTER))
			}

			releaseBlocker.countDown()

			waitUntil(3000) {
				replManager.getCurrentRepl(ctx) is CommandLineHandler && getPreTexts(webView).contains("15")
			}
			val textsAfterCtrlE = getPreTexts(webView)
			val holdDoneIdx = textsAfterCtrlE.indexOf("slow-repl-done")
			val resetMsgIdx = textsAfterCtrlE.indexOf("REPL reset to default CommandLineHandler")
			val postResetPromptIdx = textsAfterCtrlE.indexOf("> 10 + 5")
			val postResetResultIdx = textsAfterCtrlE.indexOf("15")
			assertTrue("Expected ordered Ctrl+E reset after slow command, got: $textsAfterCtrlE", holdDoneIdx in 0 until resetMsgIdx)
			assertTrue("Expected Ctrl+E message before subsequent command prompt, got: $textsAfterCtrlE", resetMsgIdx < postResetPromptIdx)
			assertTrue("Expected subsequent command result under its prompt, got: $textsAfterCtrlE", postResetPromptIdx < postResetResultIdx)

			// 3) Closing a busy tab from the FX thread must not block FX thread and cancels queued commands
			val sleepStarted = CountDownLatch(1)
			val sleepInterrupted = CountDownLatch(1)
			val queuedCommandRan = AtomicInteger(0)
			cmdManager.put("blockForever", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
					sleepStarted.countDown()
					try {
						Thread.sleep(30_000)
					} catch (_: InterruptedException) {
						sleepInterrupted.countDown()
					}
					return null
				}
				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			})
			cmdManager.put("shouldNotRun", object : ICommand {
				override fun run(executionContext: IConsoleContext, args: Array<String>): Any? {
					queuedCommandRan.incrementAndGet()
					return "oops"
				}
				override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			})

			runVoidOnFxThread {
				prompt.text = "blockForever"
				cls.handle(keyPressed(KeyCode.ENTER))
				prompt.text = "shouldNotRun"
				cls.handle(keyPressed(KeyCode.ENTER))
			}
			assertTrue(sleepStarted.await(5, TimeUnit.SECONDS))

			val destroyDurationMs = runOnFxThread {
				val start = System.nanoTime()
				manager.destroyContext(ctx)
				tab.dispose()
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
			}
			assertTrue("Closing busy tab must not block FX thread (took ${destroyDurationMs}ms)", destroyDurationMs < 500)
			assertTrue("Closing busy tab should interrupt blocked command worker", sleepInterrupted.await(5, TimeUnit.SECONDS))
			waitUntil(3000) { ctx.jsEnv.eval("1 + 1") == null }
			assertEquals("Queued command behind closed tab must never execute", 0, queuedCommandRan.get())
		} finally {
			manager.dispose()
			runVoidOnFxThread { tab.dispose() }
			flushFxThread()
		}
	}

	@Test
	fun consoleTabPromptInputSupportsThreadSafeOffFxReadsAndWrites() {
		val tab = runOnFxThread { ConsoleTab() }
		val prompt = getPrivateField(tab, "promptInput") as TextField
		try {
			runVoidOnFxThread {
				prompt.text = "initial"
				prompt.positionCaret(4)
			}
			flushFxThread()

			val error = AtomicReference<Throwable?>()
			val worker = Thread {
				try {
					assertEquals("initial", tab.consolePromptInput.text)
					assertEquals(4, tab.consolePromptInput.cursorPosition)

					tab.consolePromptInput.text = "from-worker"
					tab.consolePromptInput.cursorPosition = 6
					assertEquals("from-worker", tab.consolePromptInput.text)
					assertEquals(6, tab.consolePromptInput.cursorPosition)

					tab.consolePromptInput.text = "final-value"
					tab.consolePromptInput.cursorPosition = 11
				} catch (t: Throwable) {
					error.set(t)
				}
			}
			worker.start()
			worker.join(5000)
			error.get()?.let { throw AssertionError("Off-FX prompt input access failed", it) }

			flushFxThread()
			flushFxThread()

			assertEquals("final-value", runOnFxThread { prompt.text })
			assertEquals(11, runOnFxThread { prompt.caretPosition })
			assertEquals("final-value", tab.consolePromptInput.text)
			assertEquals(11, tab.consolePromptInput.cursorPosition)
		} finally {
			runVoidOnFxThread { tab.dispose() }
			flushFxThread()
		}
	}

	@Test
	fun consoleTabPromptInputClampsOutOfBoundsCursorPositionForOffFxReaders() {
		val tab = runOnFxThread { ConsoleTab() }
		val prompt = getPrivateField(tab, "promptInput") as TextField
		try {
			// Caret already at 0, then set negative cursorPosition -> JavaFX listener won't fire,
			// but off-FX reader must still observe clamped 0 after FX settles.
			runVoidOnFxThread {
				prompt.text = "hello"
				prompt.positionCaret(0)
			}
			flushFxThread()

			tab.consolePromptInput.cursorPosition = -5
			flushFxThread()
			flushFxThread()

			val belowZeroRead = AtomicInteger(Int.MIN_VALUE)
			val t1 = Thread { belowZeroRead.set(tab.consolePromptInput.cursorPosition) }
			t1.start()
			t1.join(5_000)
			assertEquals("Off-FX reader must observe clamped 0 when caret was already at 0", 0, belowZeroRead.get())
			assertEquals(0, runOnFxThread { prompt.caretPosition })

			// Caret already at text.length (5), then set cursorPosition > length -> off-FX reader
			// must observe clamped 5 after FX settles.
			runVoidOnFxThread {
				prompt.positionCaret(5)
			}
			flushFxThread()

			tab.consolePromptInput.cursorPosition = 999
			flushFxThread()
			flushFxThread()

			val aboveLenRead = AtomicInteger(Int.MIN_VALUE)
			val t2 = Thread { aboveLenRead.set(tab.consolePromptInput.cursorPosition) }
			t2.start()
			t2.join(5_000)
			assertEquals("Off-FX reader must observe clamped text.length when caret was already at end", 5, aboveLenRead.get())
			assertEquals(5, runOnFxThread { prompt.caretPosition })
		} finally {
			runVoidOnFxThread { tab.dispose() }
			flushFxThread()
		}
	}

	@Test
	fun fxTabCloseDoesNotBlockDuringSlowJsTabCompletionOrConcurrentModuleReload() {
		val settingsDir = tempFolder.newFolder("fx-close-nonblocking-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("reloadlockmod"))
		val indexJs = modDir.resolve("index.js")
		Files.writeString(
			indexJs,
			"""
			module.exports = {
				commands: {
					lockCmd: () => "v1"
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		val cmdManager = getPrivateField(manager, "commandManager") as CommandManager
		val jsFilesManager = getPrivateField(manager, "jsFilesManager") as JsFilesManager

		try {
			// Case 1: Closing a tab on FX thread during a slow JS TAB completion (holding jsEnv.contextLock)
			val compInput = StubPromptInput()
			val compCtx = manager.createContext(compInput, RecordingConsoleOutput())
			flushFxThread()

			val compEntered = CountDownLatch(1)
			val compInterrupted = CountDownLatch(1)
			compCtx.jsEnv.bindObject(
				"__blockCompletion",
				Runnable {
					compEntered.countDown()
					try {
						Thread.sleep(30_000)
					} catch (_: InterruptedException) {
						compInterrupted.countDown()
					}
				},
			)
			val slowCompScript = ScriptCommand("slowtab", (getPrivateField(manager, "database") as Database).scriptsSection.getSection("slowtab", true))
			slowCompScript.setup(
				"""
				/// provides: argumentCompletion
				if (argToComplete) {
					__blockCompletion.run();
					return ['done'];
				}
				return 'ok';
				""".trimIndent(),
				listOf("argumentCompletion"),
			)
			cmdManager.put("slowtab", slowCompScript)

			val compCls = compCtx.commandLineService as CommandLineService
			runVoidOnFxThread {
				compInput.setLine("slowtab a")
				compCls.handle(keyPressed(KeyCode.TAB))
			}
			assertTrue("Slow JS TAB completion should start", compEntered.await(5, TimeUnit.SECONDS))

			val compCloseMs = runOnFxThread {
				val start = System.nanoTime()
				manager.destroyContext(compCtx)
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
			}
			assertTrue("FX tab close must not block during slow JS TAB completion (took ${compCloseMs}ms)", compCloseMs < 500)
			assertTrue("Slow JS TAB completion worker should be interrupted on tab close", compInterrupted.await(5, TimeUnit.SECONDS))
			waitUntil(5000) { compCtx.jsEnv.eval("1 + 1") == null }

			// Case 2: Closing an IDLE tab on FX thread while ModuleManager.moduleLock is held by a background reload
			val busyInput = StubPromptInput()
			val busyCtx = manager.createContext(busyInput, RecordingConsoleOutput())
			val idleCtx = manager.createContext(StubPromptInput(), RecordingConsoleOutput())
			flushFxThread()

			val busyEntered = CountDownLatch(1)
			val releaseBusy = CountDownLatch(1)
			busyCtx.jsEnv.bindObject(
				"__holdBusyTab",
				Runnable {
					busyEntered.countDown()
					try {
						releaseBusy.await(15, TimeUnit.SECONDS)
					} catch (_: InterruptedException) {
					}
				},
			)
			val busyCls = busyCtx.commandLineService as CommandLineService
			busyInput.setLine("__holdBusyTab.run()")
			busyCls.handle(keyPressed(KeyCode.ENTER))
			assertTrue(busyEntered.await(5, TimeUnit.SECONDS))

			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						lockCmd: () => "v2"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			val reloadThread = Thread({
				jsFilesManager.handleWatchEvents(
					LinkedList(
						listOf(
							RecursiveWatcher.FileChangeEvent(
								modDir,
								object : WatchEvent<Path> {
									override fun kind(): WatchEvent.Kind<Path> = ENTRY_MODIFY
									override fun count(): Int = 1
									override fun context(): Path = Path.of("index.js")
								},
							)
						)
					)
				)
			}, "Test-ModuleLockHolder").apply { isDaemon = true }
			reloadThread.start()

			waitUntil(5000) { reloadThread.state == Thread.State.BLOCKED }

			try {
				// Idle tab has no running command, yet ModuleManager.moduleLock is held by reloadThread
				val idleCloseMs = runOnFxThread {
					val start = System.nanoTime()
					manager.destroyContext(idleCtx)
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
				}
				assertTrue("FX close of idle tab must not block on ModuleManager.moduleLock (took ${idleCloseMs}ms)", idleCloseMs < 500)
			} finally {
				releaseBusy.countDown()
				reloadThread.join(5_000)
			}
			waitUntil(5000) { idleCtx.jsEnv.eval("1 + 1") == null }
		} finally {
			manager.dispose()
		}
	}

	@Test
	fun closingTabRunningInfiniteJsLoopCancelsJsAndAllowsCreatingNewTabCleanly() {
		val settingsDir = tempFolder.newFolder("infinite-js-close-settings").toPath()
		val scriptsDir = settingsDir.resolve("scripts")
		val modDir = Files.createDirectories(scriptsDir.resolve("loopmod"))
		Files.writeString(
			modDir.resolve("index.js"),
			"""
			module.exports = {
				onload: function() { console.log("loopmod-loaded"); },
				onunload: function() { console.log("loopmod-unloaded"); },
				commands: {
					loopPing: () => "loop-ok"
				}
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val manager = AppStateManager(mock(IWindowController::class.java), settingsDir, scriptsDir)
		try {
			val loopInput = StubPromptInput()
			val loopOutput = RecordingConsoleOutput()
			val loopCtx = manager.createContext(loopInput, loopOutput)
			flushFxThread()

			val loopEntered = CountDownLatch(1)
			loopCtx.jsEnv.bindObject("__loopStarted", Runnable { loopEntered.countDown() })

			// Launch non-interruptible CPU-bound infinite JS loop on the tab's execution worker
			val loopCls = loopCtx.commandLineService as CommandLineService
			runVoidOnFxThread {
				loopInput.setLine("__loopStarted.run(); while (true) {}")
				loopCls.handle(keyPressed(KeyCode.ENTER))
			}
			assertTrue("Infinite JS loop should start executing", loopEntered.await(5, TimeUnit.SECONDS))

			// Close the tab from the FX thread: must return immediately and cancel the infinite loop promptly
			val closeMs = runOnFxThread {
				val start = System.nanoTime()
				manager.destroyContext(loopCtx)
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
			}
			assertTrue("Closing tab running infinite JS must not block FX thread (took ${closeMs}ms)", closeMs < 500)

			// Wait until forced cancellation closes the looping JS environment and finishes teardown
			waitUntil(5000) { loopCtx.jsEnv.eval("1 + 1") == null }

			// Creating a brand-new tab (Ctrl+T -> onNewContextCreated -> ModuleManager.moduleLock) must succeed without stalling
			val newOutput = RecordingConsoleOutput()
			val newCtx = runOnFxThread {
				manager.createContext(StubPromptInput(), newOutput)
			}
			flushFxThread()
			waitUntil(5000) { newOutput.texts.contains("loopmod-loaded") }
			assertEquals(42, newCtx.jsEnv.eval("21 * 2"))
		} finally {
			manager.dispose()
		}
	}

	private fun withTabHarness(block: (TabHarness) -> Unit) {
		val dbFile = tempFolder.newFile()
		val db = Database()
		db.load(dbFile.absolutePath)

		val tab = runOnFxThread { ConsoleTab() }
		val webView = getPrivateField(tab, "webView") as WebView
		val prompt = getPrivateField(tab, "promptInput") as TextField
		waitForWebViewLoaded(webView)

		val ctx = ConsoleContext(mock(IWindowController::class.java), tab.consolePromptInput, tab.consoleOutput)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			block(TabHarness(tab, webView, prompt, ctx, cmdManager, cls))
		} finally {
			cls.dispose()
			ctx.dispose()
			runVoidOnFxThread { tab.dispose() }
			flushFxThread()
		}
	}

	private class TabHarness(
		val tab: ConsoleTab,
		val webView: WebView,
		val prompt: TextField,
		val ctx: ConsoleContext,
		val cmdManager: CommandManager,
		val cls: CommandLineService,
	)

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()

		private fun keyPressed(code: KeyCode): KeyEvent =
			KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false)

		private fun getPreTexts(webView: WebView): List<String> = runOnFxThread {
			val count = (webView.engine.executeScript("document.querySelectorAll('pre').length") as Number).toInt()
			(0 until count).map { idx ->
				webView.engine.executeScript("document.querySelectorAll('pre')[$idx].textContent") as String
			}
		}

		private fun getCommentCount(webView: WebView): Int = runOnFxThread {
			(webView.engine.executeScript(
				"""
				(function() {
					var n = 0;
					var nodes = document.body.childNodes;
					for (var i = 0; i < nodes.length; i++) {
						if (nodes[i].nodeType === 8) n++;
					}
					return n;
				})()
				""".trimIndent()
			) as Number).toInt()
		}

		private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
			val deadline = System.currentTimeMillis() + timeoutMs
			while (System.currentTimeMillis() < deadline) {
				if (condition()) return
				Thread.sleep(20)
			}
			assertTrue("Timed out after ${timeoutMs}ms waiting for condition", condition())
		}
	}
}
