package net.namekdev.theconsole.state

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.ArrayList
import java.util.Collections
import java.util.List
import javafx.event.EventHandler
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.internal.ReplCommand
import net.namekdev.theconsole.commands.internal.ScriptCommand
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.repl.builtin.JsCommandLineHandler
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextProvider
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import net.namekdev.theconsole.view.api.IConsolePromptInput
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.*
import static org.mockito.Mockito.*

/**
 * End-to-end tests covering wiki-documented features on GraalJS:
 * - single-file scripts (args, console.log with numbers & colors, Storage, assert/assertInfo, argumentCompletion)
 * - modules (onload, onunload, commands, _completeArgument, completeArgument, reload)
 * - built-in & module-defined REPLs (init, handleExecution, handleCompletion, dispose)
 * - aliases and JS one-liners
 */
class EndToEndScriptingAndModulesTest {
	@Rule
	public val TemporaryFolder tempFolder = new TemporaryFolder()

	@Test
	def void singleFileScriptWithArgsStorageAssertAndCompletion() {
		val dbFile = tempFolder.newFile("script-e2e.db")
		val db = new Database()
		db.load(dbFile.absolutePath)

		val output = new RecordingOutput()
		val input = new StubPromptInput()
		val ctx = new ConsoleContext(mock(IWindowController), input, output)
		val cmdManager = new CommandManager(db)
		val cls = new CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val script = new ScriptCommand("calc", db.scriptsSection.getSection("calc", true))
			script.setup('''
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
			''', #["argumentCompletion"])
			cmdManager.put("calc", script)

			// 1) No args -> assertInfo prints white info text (not error)
			cls.handler.handleExecution("calc", cls, ctx)
			assertTrue(output.texts.exists[it.contains("Usage: calc")])
			assertTrue(output.errors.empty)

			// 2) Wrong arg count -> assert prints error text
			output.reset()
			cls.handler.handleExecution("calc add 1", cls, ctx)
			assertEquals(#["Need 2 numbers"], output.errors)

			// 3) Valid modern ES6 execution + numeric console.log + Storage persistence
			output.reset()
			cls.handler.handleExecution("calc add 19 23", cls, ctx)
			assertEquals(#["42", "colored"], output.texts)
			assertTrue(output.errors.empty)

			// 4) Reloaded storage returns saved value
			output.reset()
			cls.handler.handleExecution("calc last", cls, ctx)
			assertEquals(#["42"], output.texts)

			// 5) Argument completion returns all matching options (verifying multi-element array)
			assertArrayEquals(#["add", "mul", "last"], script.completeArgument(ctx, "-noargs"))
			assertArrayEquals(#["mul"], script.completeArgument(ctx, "m"))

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
		}
		finally {
			ctx.dispose()
		}
	}

	@Test
	def void replManagerDiscoversBuiltinJsReplAndModuleLifecycleWorks() {
		val dbFile = tempFolder.newFile("module-e2e.db")
		val db = new Database()
		db.load(dbFile.absolutePath)

		val replManager = new ReplManager()
		val builtinRepls = replManager.listAvailableReplNames()
		assertTrue(
			"ReplManager should discover JsCommandLineHandler via Reflections 0.10.x, found: " + builtinRepls,
			builtinRepls.contains(typeof(JsCommandLineHandler).name)
		)

		val output = new RecordingOutput()
		val input = new StubPromptInput()
		val ctx = new ConsoleContext(mock(IWindowController), input, output)
		val cmdManager = new CommandManager(db)
		cmdManager.put("repl", new ReplCommand(replManager))
		val cls = new CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		val logs = new AppLogs()
		val listeners = new ArrayList<ConsoleContextListener>()
		val provider = new IConsoleContextProvider() {
			override getContextForCurrentTab() { ctx }
			override getContexts() { Collections.singletonList(ctx as IConsoleContext) }
			override getGeneralLogs() { logs }
			override registerContextListener(ConsoleContextListener listener) { listeners.add(listener) }
		}

		// Create a real temporary module inside PathUtils.scriptsDir and clean it up in finally
		val testModDirName = "_e2e_test_mod_" + System.nanoTime
		val testModDir = PathUtils.scriptsDir.resolve(testModDirName)
		Files.createDirectories(testModDir)

		try {
			val indexJs = testModDir.resolve("index.js")
			Files.writeString(indexJs, '''
				const state = { loaded: false, unloaded: false, replInited: false, replDisposed: false };
				const greet = (args) => {
					const who = (args && args.length > 0) ? args[0] : 'world';
					return `hi ${who}!`;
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
			''', StandardCharsets.UTF_8)

			val moduleManager = new ModuleManager(db, cmdManager, replManager, provider)
			listeners.forEach[onNewContextCreated(ctx)]
			moduleManager.receiveModulePath(testModDir)

			// Verify onload ran & commands registered
			assertTrue("Expected module-loaded log, got: " + output.texts, output.texts.contains("module-loaded"))
			assertNotNull("Command 'greet' should be registered", cmdManager.get("greet"))
			assertNotNull("Command 'ping' should be registered", cmdManager.get("ping"))

			// Execute module commands
			output.reset()
			cls.handler.handleExecution("greet GraalJS", cls, ctx)
			assertEquals(#["hi GraalJS!"], output.texts)

			output.reset()
			cls.handler.handleExecution("ping a b", cls, ctx)
			assertEquals(#["pong:2"], output.texts)

			// Verify per-command completion & module-level fallback completion
			assertArrayEquals(#["alice", "alan"], cmdManager.get("greet").completeArgument(ctx, "al"))
			assertArrayEquals(#["fallback1", "fallback2"], cmdManager.get("ping").completeArgument(ctx, "x"))

			// Switch to module REPL, execute, complete, then reset (verifies dispose() fix too!)
			val replName = "scripts/" + testModDirName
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
		}
		finally {
			ctx.dispose()
			// Clean up temporary module directory so user's %APPDATA%\TheConsole\scripts stays spotless
			try {
				Files.walk(testModDir)
					.sorted(java.util.Comparator.reverseOrder())
					.forEach[Files.deleteIfExists(it)]
			}
			catch (Exception ignored) { }
		}
	}

	@Test
	def void currencyStyleScriptWithJavaToAndNullArgsAndAppLogsWork() {
		val dbFile = tempFolder.newFile("currency-style.db")
		val db = new Database()
		db.load(dbFile.absolutePath)

		val output = new RecordingOutput()
		val input = new StubPromptInput()
		val ctx = new ConsoleContext(mock(IWindowController), input, output)
		val cmdManager = new CommandManager(db)
		val cls = new CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val script = new ScriptCommand("fx", db.scriptsSection.getSection("fx", true))
			script.setup('''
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
			''', #["argumentCompletion"])
			cmdManager.put("fx", script)

			// Completion using Java.to(..., 'java.lang.String[]') when args is null
			assertArrayEquals(#["USD", "EUR", "PLN"], script.completeArgument(ctx, "-noargs"))

			// Execution with missing args (assertInfo with falsy expression)
			cls.handler.handleExecution("fx", cls, ctx)
			assertEquals(#["Usage: fx <from> <to>"], output.texts)
			assertTrue(output.errors.empty)

			// Execution with valid args + JSON Storage
			output.reset()
			cls.handler.handleExecution("fx usd eur", cls, ctx)
			assertEquals(#["USD->EUR"], output.texts)
			assertTrue(db.scriptsSection.getSection("fx", false).get("lastPair").contains("usd"))

			// AppLogs replay + live subscription
			val logs = new AppLogs()
			logs.log("before")
			val seen = new ArrayList<String>()
			val sub = logs.subscribe([entry | seen.add((if (entry.isError) "E:" else "I:") + entry.text)])
			logs.error("after")
			sub.unsubscribe()
			logs.log("ignored")
			assertEquals(#["I:before", "E:after"], seen)
		}
		finally {
			ctx.dispose()
		}
	}

	private static class RecordingOutput implements IConsoleOutput {
		public val List<String> texts = new ArrayList<String>()
		public val List<String> errors = new ArrayList<String>()
		public val List<String> inputs = new ArrayList<String>()

		def void reset() {
			texts.clear()
			errors.clear()
			inputs.clear()
		}

		override addTextEntry(String text) {
			texts.add(text)
			return stubEntry()
		}

		override addTextEntry(String text, int colorHex) {
			texts.add(text)
			return stubEntry()
		}

		override addErrorEntry(String text) {
			errors.add(text)
			return stubEntry()
		}

		override addInputEntry(String text) {
			inputs.add(text)
			return stubEntry()
		}

		override clear() {
			reset()
		}

		def private IConsoleOutputEntry stubEntry() {
			return new IConsoleOutputEntry() {
				var int type
				override isValid() { true }
				override setText(String text) { texts.add(text) }
				override getText() { "" }
				override setType(int t) { type = t }
				override getType() { type }
			}
		}
	}

	private static class StubPromptInput implements IConsolePromptInput {
		var String text = ""
		var int cursor = 0

		override getText() { text }
		override setText(String text) { this.text = text }
		override getCursorPosition() { cursor }
		override setCursorPosition(int pos) { cursor = pos }
		override setKeyPressHandler(EventHandler<KeyEvent> handler) { }
	}
}
