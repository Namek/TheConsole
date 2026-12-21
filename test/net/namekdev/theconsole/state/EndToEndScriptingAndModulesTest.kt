package net.namekdev.theconsole.state

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.internal.ReplCommand
import net.namekdev.theconsole.commands.internal.ScriptCommand
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.repl.builtin.JsCommandLineHandler
import net.namekdev.theconsole.scripts.ScriptContext
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextProvider
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

/**
 * End-to-end tests covering wiki-documented features on GraalJS:
 * - single-file scripts (args, console.log with numbers & colors, Storage, assert/assertInfo, argumentCompletion)
 * - modules (onload, onunload, commands, _completeArgument, completeArgument, reload)
 * - built-in & module-defined REPLs (init, handleExecution, handleCompletion, dispose)
 * - aliases and JS one-liners
 */
class EndToEndScriptingAndModulesTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun singleFileScriptWithArgsStorageAssertAndCompletion() {
		val dbFile = tempFolder.newFile("script-e2e.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val script = ScriptCommand("calc", db.scriptsSection.getSection("calc", true))
			script.setup(
				"""
				/// provides: argumentCompletion
				if (argToComplete) {
					if (argToComplete === '-noargs') return ['add', 'mul', 'last'];
					return ['add', 'mul', 'last'].filter(op => op.startsWith(argToComplete));
				}
				assertInfo(args && args.length > 0, "Usage: calc <add|mul|last> [a] [b]");
				if (args[0] === 'last') {
					console.log(Storage.get("lastResult"));
					return;
				}
				assert(args.length === 3, "Need 2 numbers");
				const a = Number(args[1]);
				const b = Number(args[2]);
				const res = args[0] === 'add' ? a + b : a * b;
				Storage.set("lastResult", String(res));
				Storage.save();
				console.log(res);
				console.log("colored", 0x00FF00);
				""".trimIndent(),
				listOf("argumentCompletion"),
			)
			cmdManager.put("calc", script)

			// 1) No args -> assertInfo prints white info text (not error)
			cls.handler.handleExecution("calc", cls, ctx)
			assertTrue(output.texts.any { it.contains("Usage: calc") })
			assertTrue(output.errors.isEmpty())

			// 2) Wrong arg count -> assert prints error text
			output.reset()
			cls.handler.handleExecution("calc add 1", cls, ctx)
			assertEquals(listOf("Need 2 numbers"), output.errors)

			// 3) Valid modern ES6 execution + numeric console.log + Storage persistence
			output.reset()
			cls.handler.handleExecution("calc add 19 23", cls, ctx)
			assertEquals(listOf("42", "colored"), output.texts)
			assertTrue(output.errors.isEmpty())

			// 4) Reloaded storage returns saved value
			output.reset()
			cls.handler.handleExecution("calc last", cls, ctx)
			assertEquals(listOf("42"), output.texts)

			// 5) Argument completion returns all matching options (verifying multi-element array)
			assertArrayEquals(arrayOf("add", "mul", "last"), script.completeArgument(ctx, "-noargs"))
			assertArrayEquals(arrayOf("mul"), script.completeArgument(ctx, "m"))

			// 6) Alias + direct JS one-liner + JavaClass compatibility
			output.reset()
			cls.handler.handleExecution("alias sum calc add", cls, ctx)
			cls.handler.handleExecution("sum 5 7", cls, ctx)
			assertTrue(output.texts.contains("12"))

			output.reset()
			cls.handler.handleExecution("JavaClass('java.lang.String').getName()", cls, ctx)
			assertTrue(output.texts.contains("java.lang.String"))

			output.reset()
			cls.handler.handleExecution("[10, 20, 30].map(x => x + 1).join('-')", cls, ctx)
			assertTrue(output.texts.contains("11-21-31"))
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun replManagerDiscoversBuiltinJsReplAndModuleLifecycleWorks() {
		val dbFile = tempFolder.newFile("module-e2e.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val replManager = ReplManager()
		val builtinRepls = replManager.listAvailableReplNames()
		assertTrue(
			"ReplManager should discover JsCommandLineHandler via Reflections 0.10.x, found: $builtinRepls",
			builtinRepls.contains(JsCommandLineHandler::class.java.name),
		)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		cmdManager.put("repl", ReplCommand(replManager))
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		val logs = AppLogs()
		val listeners = ArrayList<ConsoleContextListener>()
		val provider = object : IConsoleContextProvider {
			override val contextForCurrentTab: IConsoleContext get() = ctx
			override val contexts: List<IConsoleContext> get() = listOf(ctx)
			override val generalLogs: AppLogs get() = logs
			override fun registerContextListener(listener: ConsoleContextListener) {
				listeners.add(listener)
			}
		}

		val scriptsDir = tempFolder.newFolder("scripts").toPath()
		val testModDirName = "e2e_test_mod"
		val testModDir = scriptsDir.resolve(testModDirName)
		Files.createDirectories(testModDir)
		val moduleManager = ModuleManager(db, cmdManager, replManager, provider, scriptsDir)

		try {
			val indexJs = testModDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				const state = { loaded: false, unloaded: false, replInited: false, replDisposed: false };
				const greet = (args) => {
					const who = (args && args.length > 0) ? args[0] : 'world';
					return `hi ${'$'}{who}!`;
				};
				greet._completeArgument = (arg) => ['alice', 'alan', 'bob'].filter(x => x.startsWith(arg));

				module.exports = {
					onload: function() {
						state.loaded = true;
						this.Storage.set("seen", "yes");
						console.log("module-loaded");
					},
					onunload: function() {
						state.unloaded = true;
						console.log("module-unloaded");
					},
					commands: {
						greet: greet,
						ping: (args) => 'pong:' + (args ? args.length : 0)
					},
					completeArgument: function(arg) {
						return ['fallback1', 'fallback2'];
					},
					commandLineHandler: {
						init: function() {
							state.replInited = true;
							console.log("repl-init");
						},
						handleCompletion: function(inp) {
							this.utils.setInput(inp + "_completed");
						},
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("echo:" + inp);
						},
						dispose: function() {
							state.replDisposed = true;
							console.log("repl-disposed");
						}
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			listeners.forEach { it.onNewContextCreated(ctx) }
			moduleManager.receiveModulePath(testModDir)

			// Verify onload ran & commands registered
			assertTrue("Expected module-loaded log, got: ${output.texts}", output.texts.contains("module-loaded"))
			assertNotNull("Command 'greet' should be registered", cmdManager.get("greet"))
			assertNotNull("Command 'ping' should be registered", cmdManager.get("ping"))

			// Execute module commands
			output.reset()
			cls.handler.handleExecution("greet GraalJS", cls, ctx)
			assertEquals(listOf("hi GraalJS!"), output.texts)

			output.reset()
			cls.handler.handleExecution("ping a b", cls, ctx)
			assertEquals(listOf("pong:2"), output.texts)

			// Verify per-command completion & module-level fallback completion
			assertArrayEquals(arrayOf("alice", "alan"), cmdManager.get("greet")!!.completeArgument(ctx, "al"))
			assertArrayEquals(arrayOf("fallback1", "fallback2"), cmdManager.get("ping")!!.completeArgument(ctx, "x"))

			// Switch to module REPL, execute, complete, then reset (verifies dispose() fix too!)
			val replName = "scripts/$testModDirName"
			assertTrue("Module REPL should be listed", replManager.listAvailableReplNames().contains(replName))

			output.reset()
			replManager.setRepl(ctx, replName)
			assertTrue("REPL init should run", output.texts.contains("repl-init"))

			cls.handler.handleExecution("hello repl", cls, ctx)
			assertTrue("REPL execution should echo", output.texts.contains("echo:hello repl"))

			input.text = "test"
			cls.handler.handleCompletion()
			assertEquals("test_completed", input.text)

			replManager.resetRepl(ctx)
			assertTrue("REPL dispose should run on reset", output.texts.contains("repl-disposed"))

			// Verify module hot-reload triggers onunload then onload
			output.reset()
			moduleManager.receiveModulePath(testModDir)
			assertTrue(output.texts.contains("module-unloaded"))
			assertTrue(output.texts.contains("module-loaded"))
		} finally {
			cls.dispose()
			moduleManager.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun currencyStyleScriptWithJavaToAndNullArgsAndAppLogsWork() {
		val dbFile = tempFolder.newFile("currency-style.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val script = ScriptCommand("fx", db.scriptsSection.getSection("fx", true))
			script.setup(
				"""
				/// provides: argumentCompletion
				if (argToComplete) {
					if (argToComplete === '-noargs') {
						return Java.to(['USD', 'EUR', 'PLN'], 'java.lang.String[]');
					}
					return null;
				}
				assertInfo(args && args.length >= 2, "Usage: fx <from> <to>");
				Storage.set("lastPair", JSON.stringify({ from: args[0], to: args[1] }));
				Storage.save();
				console.log(args[0].toUpperCase() + "->" + args[1].toUpperCase());
				""".trimIndent(),
				listOf("argumentCompletion"),
			)
			cmdManager.put("fx", script)

			// Completion using Java.to(..., 'java.lang.String[]') when args is null
			assertArrayEquals(arrayOf("USD", "EUR", "PLN"), script.completeArgument(ctx, "-noargs"))

			// Execution with missing args (assertInfo with falsy expression)
			cls.handler.handleExecution("fx", cls, ctx)
			assertEquals(listOf("Usage: fx <from> <to>"), output.texts)
			assertTrue(output.errors.isEmpty())

			// Execution with valid args + JSON Storage
			output.reset()
			cls.handler.handleExecution("fx usd eur", cls, ctx)
			assertEquals(listOf("USD->EUR"), output.texts)
			assertTrue(db.scriptsSection.getSection("fx", false).get("lastPair")!!.contains("usd"))

			// AppLogs replay + live subscription
			val logs = AppLogs()
			logs.log("before")
			val seen = ArrayList<String>()
			val sub = logs.subscribe { entry -> seen.add((if (entry.isError) "E:" else "I:") + entry.text) }
			logs.error("after")
			sub.unsubscribe()
			logs.log("ignored")
			assertEquals(listOf("I:before", "E:after"), seen)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun argumentCompletionDropsNullElementsWithoutErasingInputOrThrowing() {
		val dbFile = tempFolder.newFile("completion-nulls.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val script = ScriptCommand("comp", db.scriptsSection.getSection("comp", true))
			script.setup(
				"""
				/// provides: argumentCompletion
				if (argToComplete === 'onlynull') return [null];
				if (argToComplete === 'mixed') return ['foobar', null, 'foobaz'];
				if (argToComplete === 'jarr') return Java.to(['foo', null], 'java.lang.String[]');
				return null;
				""".trimIndent(),
				listOf("argumentCompletion"),
			)
			cmdManager.put("comp", script)

			// 1) [null] must yield null (no completions) and MUST NOT erase the user's partial argument
			assertArrayEquals(null, script.completeArgument(ctx, "onlynull"))
			input.text = "comp onlynull"
			input.cursorPosition = input.text.orEmpty().length
			cls.handler.handleCompletion()
			assertEquals("comp onlynull", input.text)

			// 2) Mixed JS array with null must drop null and complete common prefix without NPE
			assertArrayEquals(arrayOf("foobar", "foobaz"), script.completeArgument(ctx, "mixed"))
			input.text = "comp mixed"
			input.cursorPosition = input.text.orEmpty().length
			cls.handler.handleCompletion()
			assertEquals("comp fooba", input.text)

			// 3) Java String[] with null must drop null and complete cleanly without NPE
			assertArrayEquals(arrayOf("foo"), script.completeArgument(ctx, "jarr"))
			input.text = "comp jarr"
			input.cursorPosition = input.text.orEmpty().length
			cls.handler.handleCompletion()
			assertEquals("comp foo", input.text)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun repeatedModuleCommandCallsPreserveJsArraysAssertsAndLeakNoGlobalKeys() {
		val dbFile = tempFolder.newFile("module-repeat.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val replManager = ReplManager()
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		val logs = AppLogs()
		val listeners = ArrayList<ConsoleContextListener>()
		val provider = object : IConsoleContextProvider {
			override val contextForCurrentTab: IConsoleContext get() = ctx
			override val contexts: List<IConsoleContext> get() = listOf(ctx)
			override val generalLogs: AppLogs get() = logs
			override fun registerContextListener(listener: ConsoleContextListener) {
				listeners.add(listener)
			}
		}

		val scriptsDir = tempFolder.newFolder("scripts").toPath()
		val modDir = Files.createDirectories(scriptsDir.resolve("repeat_mod"))
		Files.writeString(
			modDir.resolve("index.js"),
			"""
			const echo = (args) => {
				assertInfo(args.length > 0, "usage: echo <value>");
				assert(args[0] !== 'bad', "bad argument");
				return String(Array.isArray(args)) + ":" + args.join(",");
			};
			echo._completeArgument = (arg) => ['alpha', 'alps', 'beta'].filter(x => x.startsWith(arg));

			module.exports = {
				commands: {
					echo: echo,
					fallback: (args) => String(Array.isArray(args)) + ":" + args.length
				},
				completeArgument: (arg) => ['mod1', 'mod2'].filter(x => x.startsWith(arg))
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val moduleManager = ModuleManager(db, cmdManager, replManager, provider, scriptsDir)
		try {
			listeners.forEach { it.onNewContextCreated(ctx) }
			moduleManager.receiveModulePath(modDir)

			val echoCmd = cmdManager.get("echo")!!
			val fallbackCmd = cmdManager.get("fallback")!!
			val globalKeysBefore = ctx.jsEnv.eval("Object.keys(globalThis).sort().join(',')")

			repeat(200) { i ->
				assertEquals("true:a,$i", echoCmd.run(ctx, arrayOf("a", i.toString())))
				assertEquals("true:2", fallbackCmd.run(ctx, arrayOf("x", "y")))
				assertArrayEquals(arrayOf("alpha", "alps"), echoCmd.completeArgument(ctx, "al"))
				assertArrayEquals(arrayOf("mod1", "mod2"), fallbackCmd.completeArgument(ctx, "mod"))
			}

			// Verify ScriptAssertError still unwraps and renders to output
			output.reset()
			echoCmd.run(ctx, emptyArray())
			assertEquals(listOf("usage: echo <value>"), output.texts)
			assertTrue(output.errors.isEmpty())

			output.reset()
			echoCmd.run(ctx, arrayOf("bad"))
			assertEquals(listOf("bad argument"), output.errors)

			val globalKeysAfter = ctx.jsEnv.eval("Object.keys(globalThis).sort().join(',')")
			assertEquals("ModuleCommand invocations must not leak globalThis keys", globalKeysBefore, globalKeysAfter)
		} finally {
			cls.dispose()
			moduleManager.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun runJsAndScriptsEndingWithLineCommentWithoutNewlineDoNotThrowSyntaxError() {
		val dbFile = tempFolder.newFile("trailing-comment.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val storage = db.scriptsSection.getSection("commented", true)
			val directResult = ctx.runJs(
				"return 'direct:' + args[0]; // trailing comment without newline",
				arrayOf("42"),
				ScriptContext(storage),
			)
			assertEquals("direct:42", directResult)

			val script = ScriptCommand("commented", storage)
			script.setup(
				"// leading comment\nreturn 'script:' + args.join(',');\n// trailing comment without newline",
				emptyList(),
			)
			cmdManager.put("commented", script)

			output.reset()
			cls.handler.handleExecution("commented a b", cls, ctx)
			assertEquals(listOf("script:a,b"), output.texts)
			assertTrue("Expected no SyntaxError output, got: ${output.errors}", output.errors.isEmpty())
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}
}
