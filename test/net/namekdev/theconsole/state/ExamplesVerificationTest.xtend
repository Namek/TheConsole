package net.namekdev.theconsole.state

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.ArrayList
import java.util.Collections
import java.util.List
import java.util.Scanner
import java.util.regex.Pattern
import javafx.event.EventHandler
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.internal.ScriptCommand
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.repl.ReplManager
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
 * Verifies every script under {@code examples/scripts/} and every module/REPL under {@code examples/modules/}
 * runs cleanly on the Java 21 + GraalJS runtime.
 */
class ExamplesVerificationTest {
	static val Path EXAMPLES_DIR = Paths.get("examples").toAbsolutePath.normalize
	static val Pattern PROVIDES_REGEX = Pattern.compile("///\\s*provides:\\s*((\\w+),?)+", Pattern.UNICODE_CHARACTER_CLASS)

	@Rule
	public val TemporaryFolder tempFolder = new TemporaryFolder()

	@Test
	def void singleFileCurrencyScriptHandlesAllRequiredCurrenciesAndEdgeCases() {
		val harness = createHarness("currency.db")
		try {
			val script = loadExampleScript(harness, "currency")

			// Pre-cache completion
			assertArrayEquals(#["ARS", "EUR", "GBP", "PLN", "USD"], script.completeArgument(harness.ctx, "-noargs"))
			assertArrayEquals(#["ARS"], script.completeArgument(harness.ctx, "ar"))
			assertNull(script.completeArgument(harness.ctx, "100 "))

			// Usage on missing args
			harness.exec("currency")
			assertTrue(harness.output.texts.exists[it.contains("Usages:")])
			assertTrue(harness.output.errors.empty)

			// Seed deterministic cache in Storage so unit tests are fast and offline
			val nowSec = System.currentTimeMillis / 1000
			val cacheJson = '''
				{
					"source": "open.er-api.com",
					"updated": "Sun, 20 Dec 2026 00:00:00 +0000",
					"fetchedAt": «nowSec»,
					"expiresAt": «nowSec + 3600»,
					"rates": {
						"USD": 1,
						"EUR": 0.935605,
						"PLN": 4.150689,
						"ARS": 1622.943,
						"GBP": 0.782666
					}
				}
			'''
			harness.db.scriptsSection.getSection("currency", true).set("ratesCache", cacheJson)

			// Verify all 12 directed pairs among USD, EUR, PLN, ARS
			val required = #["usd", "eur", "pln", "ars"]
			for (from : required) {
				for (to : required) {
					if (from != to) {
						harness.exec("currency " + from + " " + to)
						assertTrue("Errors on " + from + "->" + to + ": " + harness.output.errors, harness.output.errors.empty)
						assertEquals(1, harness.output.texts.size)
						val line = harness.output.texts.get(0)
						assertTrue("Expected formatted conversion, got: " + line, line.startsWith("1 " + from.toUpperCase + " = "))
						assertTrue("Expected target code, got: " + line, line.endsWith(" " + to.toUpperCase))
						assertFalse("Small rate truncated to zero: " + line, line.contains("= 0 "))
					}
				}
			}

			// Specific precision checks (especially ARS -> USD not rounding to 0.00)
			harness.exec("currency ars usd")
			assertEquals(#["1 ARS = 0.000616 USD"], harness.output.texts)

			harness.exec("currency 100 usd eur pln ars")
			assertEquals(1, harness.output.texts.size)
			val multi = harness.output.texts.get(0)
			assertTrue(multi.contains("100 USD = 93.56 EUR"))
			assertTrue(multi.contains("100 USD = 415.07 PLN"))
			assertTrue(multi.contains("100 USD = 162294.30 ARS"))

			harness.exec('currency "12,5" gbp eur')
			assertEquals(1, harness.output.texts.size)
			assertTrue(harness.output.texts.get(0).startsWith("12.5 GBP = "))

			// Post-cache completion uses cached rate keys
			assertArrayEquals(#["PLN"], script.completeArgument(harness.ctx, "pl"))
		}
		finally {
			harness.close()
		}
	}

	@Test
	def void singleFileUtilityAndBrowserScriptsWork() {
		val harness = createHarness("scripts.db")
		try {
			// Stub Utils.openUrl so browser scripts never open real browser tabs in tests
			harness.ctx.jsEnv.eval('''
				globalThis.__openedUrls = [];
				const __realUtils = Utils;
				globalThis.Utils = {
					openUrl: (u) => globalThis.__openedUrls.push(u),
					completePath: (p) => __realUtils.completePath(p),
					requestUrl: (u) => __realUtils.requestUrl(u),
					assertError: (c, e) => __realUtils.assertError(c, e),
					assertInfo: (c, t) => __realUtils.assertInfo(c, t)
				};
			''')

			// help.js & clear.js
			loadExampleScript(harness, "help")
			loadExampleScript(harness, "clear")
			harness.exec("help")
			assertTrue(harness.output.texts.exists[it.contains("Welcome to The Console")])
			assertTrue(harness.output.errors.empty)
			harness.cls.handler.handleExecution("clear", harness.cls, harness.ctx)
			assertTrue(harness.output.texts.empty)

			// wikipedia.js
			val wiki = loadExampleScript(harness, "wikipedia")
			assertArrayEquals(#["pl", "pt"], wiki.completeArgument(harness.ctx, "p"))
			harness.exec("wikipedia")
			assertTrue(harness.output.texts.exists[it.contains("Usages:")])

			harness.exec("wikipedia pl Warszawa Stare Miasto")
			assertEquals("https://pl.wikipedia.org/w/index.php?search=Warszawa%20Stare%20Miasto", harness.ctx.jsEnv.eval("__openedUrls.pop()"))

			harness.exec("wikipedia quantum mechanics")
			assertEquals("https://en.wikipedia.org/w/index.php?search=quantum%20mechanics", harness.ctx.jsEnv.eval("__openedUrls.pop()"))

			// maps.js
			loadExampleScript(harness, "maps")
			harness.exec("maps")
			assertEquals("https://www.google.com/maps", harness.ctx.jsEnv.eval("__openedUrls.pop()"))
			harness.exec("maps Eiffel Tower")
			assertEquals("https://www.google.com/maps/search/?api=1&query=Eiffel%20Tower", harness.ctx.jsEnv.eval("__openedUrls.pop()"))

			// youtube.js
			loadExampleScript(harness, "youtube")
			harness.exec('youtube "lo-fi" beats')
			assertEquals("https://www.youtube.com/results?search_query=lo-fi%20beats", harness.ctx.jsEnv.eval("__openedUrls.pop()"))

			// www.js
			loadExampleScript(harness, "www")
			harness.exec("www")
			assertTrue(harness.output.texts.exists[it.contains("Usages:")])
			harness.exec("www github.com")
			assertEquals("https://github.com", harness.ctx.jsEnv.eval("__openedUrls.pop()"))
			harness.exec("www http://example.org")
			assertEquals("http://example.org", harness.ctx.jsEnv.eval("__openedUrls.pop()"))

			// random.js
			loadExampleScript(harness, "random")
			harness.exec("random")
			assertTrue(harness.output.errors.empty)
			assertTrue(Long.parseLong(harness.output.texts.get(0)) >= 0)

			harness.exec("random 10")
			val r1 = Integer.parseInt(harness.output.texts.get(0))
			assertTrue(r1 >= 0 && r1 < 10)

			harness.exec("random 5 5")
			assertEquals(#["5"], harness.output.texts)

			harness.exec("random 20 10")
			assertFalse(harness.output.errors.empty)

			// md5file.js (verifying Java 21 HexFormat + all algorithms + path completion)
			val md5 = loadExampleScript(harness, "md5file")
			val sample = tempFolder.newFile("sample.txt")
			Files.writeString(sample.toPath, "hello", StandardCharsets.UTF_8)

			harness.exec('md5file "' + sample.absolutePath + '"')
			assertEquals(#["5d41402abc4b2a76b9719d911017c592"], harness.output.texts)

			harness.exec('md5file sha256 "' + sample.absolutePath + '"')
			assertEquals(#["2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"], harness.output.texts)

			assertArrayEquals(#["sha1", "sha256", "sha512"], md5.completeArgument(harness.ctx, "sha"))
		}
		finally {
			harness.close()
		}
	}

	@Test
	def void filesystemModuleWorksWithRelativeAndAbsolutePathsAndCompletion() {
		val harness = createHarness("fs-module.db")
		val workDir = tempFolder.newFolder("fs_work").toPath
		val subDir = Files.createDirectory(workDir.resolve("subdir"))
		Files.writeString(workDir.resolve("hello.txt"), "hello world", StandardCharsets.UTF_8)
		Files.writeString(subDir.resolve("nested.txt"), "nested content", StandardCharsets.UTF_8)

		val installedDir = installExampleModule("filesystem")
		try {
			harness.moduleManager.receiveModulePath(installedDir)

			harness.exec('cd "' + workDir.toAbsolutePath.toString + '"')
			assertTrue("cd errors: " + harness.output.errors, harness.output.errors.empty)

			harness.exec("pwd")
			assertEquals(workDir.toRealPath.toString, harness.output.texts.get(0))

			// ls lists directories first with trailing '/'
			harness.exec("ls")
			assertEquals(#["subdir/\nhello.txt"], harness.output.texts)

			// ls with relative subdir
			harness.exec("ls subdir")
			assertEquals(#["nested.txt"], harness.output.texts)

			// cat with relative path
			harness.exec("cat hello.txt")
			assertEquals(#["hello world"], harness.output.texts)

			// relative completion
			val cdCmd = harness.cmdManager.get("cd")
			assertArrayEquals(#["subdir"], cdCmd.completeArgument(harness.ctx, "sub"))
			assertArrayEquals(#["hello.txt", "subdir/"], cdCmd.completeArgument(harness.ctx, "-noargs"))

			// pwd disables argument completion via _completeArgument
			val pwdCmd = harness.cmdManager.get("pwd")
			assertArrayEquals(#[], pwdCmd.completeArgument(harness.ctx, "sub"))

			// cd into relative subdir and cat
			harness.exec("cd subdir")
			harness.exec("cat nested.txt")
			assertEquals(#["nested content"], harness.output.texts)
		}
		finally {
			harness.close()
			deleteRecursively(installedDir)
		}
	}

	@Test
	def void jsReplAndRpnReplModulesWorkEndToEnd() {
		val harness = createHarness("repl-modules.db")
		val jsReplDir = installExampleModule("js_repl")
		val rpnReplDir = installExampleModule("rpn_repl")
		try {
			harness.moduleManager.receiveModulePath(jsReplDir)
			harness.moduleManager.receiveModulePath(rpnReplDir)

			// 1) js_repl
			val jsReplName = "scripts/" + jsReplDir.fileName.toString
			assertTrue(harness.replManager.listAvailableReplNames().contains(jsReplName))

			harness.replManager.setRepl(harness.ctx, jsReplName)
			assertTrue(harness.output.texts.exists[it.contains("JavaScript REPL active")])

			harness.exec("const __r = 21 * 2; __r")
			assertEquals(#["42"], harness.output.texts)

			harness.input.text = "Math.fl"
			harness.cls.handler.handleCompletion()
			assertEquals("Math.floor", harness.input.text)

			harness.exec("exit")
			assertTrue(harness.output.texts.exists[it.contains("Exited JavaScript REPL")])

			// 2) rpn_repl
			val rpnReplName = "scripts/" + rpnReplDir.fileName.toString
			assertTrue(harness.replManager.listAvailableReplNames().contains(rpnReplName))

			harness.replManager.setRepl(harness.ctx, rpnReplName)
			harness.exec("3 4 + 2 *")
			assertEquals(#["14"], harness.output.texts)

			harness.exec("9 sqrt 5 dup * +")
			assertEquals(#["28"], harness.output.texts)

			harness.exec("1 2 3 4 sum")
			assertEquals(#["10"], harness.output.texts)

			harness.exec("10 0 /")
			assertTrue(harness.output.errors.exists[it.contains("Division by zero")])

			harness.input.text = "3 sq"
			harness.cls.handler.handleCompletion()
			assertEquals("3 sqrt", harness.input.text)

			harness.exec("exit")
			assertTrue(harness.output.texts.exists[it.contains("Exited RPN REPL")])
		}
		finally {
			harness.close()
			deleteRecursively(jsReplDir)
			deleteRecursively(rpnReplDir)
		}
	}

	@Test
	def void bashReplModuleWorksEndToEnd() {
		val harness = createHarness("bash-repl.db")
		val bashReplDir = installExampleModule("bash_repl")
		try {
			harness.moduleManager.receiveModulePath(bashReplDir)
			val bashReplName = "scripts/" + bashReplDir.fileName.toString
			assertTrue(harness.replManager.listAvailableReplNames().contains(bashReplName))

			harness.output.reset()
			harness.replManager.setRepl(harness.ctx, bashReplName)

			// If bash isn't installed on this host, init cleanly reports an error and resets handler
			if (!harness.output.errors.empty) {
				return
			}

			assertTrue(harness.output.texts.exists[it.contains("Bash REPL active")])

			harness.exec("echo hello from bash")
			assertEquals(#["hello from bash"], harness.output.texts)

			// Output without trailing newline
			harness.exec("printf 'no_newline'")
			assertEquals(#["no_newline"], harness.output.texts)

			// State persists across invocations
			harness.exec("export THECONSOLE_TEST_VAR=ok123")
			harness.exec("echo $THECONSOLE_TEST_VAR")
			assertEquals(#["ok123"], harness.output.texts)

			// compgen completion
			harness.input.text = "ech"
			harness.cls.handler.handleCompletion()
			assertTrue("Expected completion starting with 'echo', got: " + harness.input.text, harness.input.text.startsWith("echo"))

			// Clean exit resets handler
			harness.exec("exit")
			assertTrue(harness.output.texts.exists[it.contains("Bash session ended")])
		}
		finally {
			harness.close()
			deleteRecursively(bashReplDir)
		}
	}

	private def ScriptCommand loadExampleScript(Harness harness, String scriptName) {
		val file = EXAMPLES_DIR.resolve("scripts").resolve(scriptName + ".js")
		val code = Files.readString(file, StandardCharsets.UTF_8)
		val features = parseFeatures(code)
		val cmd = new ScriptCommand(scriptName, harness.db.scriptsSection.getSection(scriptName, true))
		cmd.setup(code, features)
		harness.cmdManager.put(scriptName, cmd)
		return cmd
	}

	private def String[] parseFeatures(String code) {
		val features = new ArrayList<String>()
		val scanner = new Scanner(code)
		try {
			if (scanner.hasNext) {
				val line = scanner.nextLine
				val m = PROVIDES_REGEX.matcher(line)
				m.region(0, line.length)
				for (var i = 1; m.find && i <= m.groupCount; i += 2) {
					features.add(m.group(i))
				}
			}
		}
		finally {
			scanner.close()
		}
		return features
	}

	private def Path installExampleModule(String moduleName) {
		val srcIndex = EXAMPLES_DIR.resolve("modules").resolve(moduleName).resolve("index.js")
		val uniqueDirName = "_example_test_" + moduleName + "_" + System.nanoTime
		val destDir = PathUtils.scriptsDir.resolve(uniqueDirName)
		Files.createDirectories(destDir)
		Files.copy(srcIndex, destDir.resolve("index.js"))
		return destDir
	}

	private def void deleteRecursively(Path dir) {
		try {
			if (Files.exists(dir)) {
				Files.walk(dir)
					.sorted(java.util.Comparator.reverseOrder())
					.forEach[Files.deleteIfExists(it)]
			}
		}
		catch (Exception ignored) { }
	}

	private def Harness createHarness(String dbName) {
		val dbFile = tempFolder.newFile(dbName)
		val db = new Database()
		db.load(dbFile.absolutePath)

		val output = new RecordingOutput()
		val input = new StubPromptInput()
		val window = mock(IWindowController)
		val ctx = new ConsoleContext(window, input, output)
		val cmdManager = new CommandManager(db)
		val replManager = new ReplManager()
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
		val moduleManager = new ModuleManager(db, cmdManager, replManager, provider)
		listeners.forEach[onNewContextCreated(ctx)]

		return new Harness(db, output, input, ctx, cmdManager, replManager, cls, moduleManager)
	}

	private static class Harness implements AutoCloseable {
		public val Database db
		public val RecordingOutput output
		public val StubPromptInput input
		public val ConsoleContext ctx
		public val CommandManager cmdManager
		public val ReplManager replManager
		public val CommandLineService cls
		public val ModuleManager moduleManager

		new(Database db, RecordingOutput output, StubPromptInput input, ConsoleContext ctx,
			CommandManager cmdManager, ReplManager replManager, CommandLineService cls, ModuleManager moduleManager) {
			this.db = db
			this.output = output
			this.input = input
			this.ctx = ctx
			this.cmdManager = cmdManager
			this.replManager = replManager
			this.cls = cls
			this.moduleManager = moduleManager
		}

		def void exec(String line) {
			output.reset()
			cls.handler.handleExecution(line, cls, ctx)
		}

		override void close() {
			cls.dispose()
			ctx.dispose()
		}
	}

	private static class RecordingOutput implements IConsoleOutput {
		public val List<String> texts = new ArrayList<String>()
		public val List<String> errors = new ArrayList<String>()

		def void reset() {
			texts.clear()
			errors.clear()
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
		public var String text = ""
		public var int cursor = 0

		override getText() { text }
		override setText(String text) { this.text = text }
		override getCursorPosition() { cursor }
		override setCursorPosition(int pos) { cursor = pos }
		override setKeyPressHandler(EventHandler<KeyEvent> handler) { }
	}
}
