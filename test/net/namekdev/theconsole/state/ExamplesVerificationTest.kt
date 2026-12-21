package net.namekdev.theconsole.state

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.internal.ScriptCommand
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.scripts.JsFilesManager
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

/**
 * Verifies every script under `examples/scripts/` and every module/REPL under `examples/modules/`
 * runs cleanly on the Java 21 + GraalJS runtime.
 */
class ExamplesVerificationTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun singleFileCurrencyScriptHandlesAllRequiredCurrenciesAndEdgeCases() {
		createHarness("currency.db").use { harness ->
			val script = loadExampleScript(harness, "currency")

			// Pre-cache completion
			assertArrayEquals(arrayOf("ARS", "EUR", "GBP", "PLN", "USD"), script.completeArgument(harness.ctx, "-noargs"))
			assertArrayEquals(arrayOf("ARS"), script.completeArgument(harness.ctx, "ar"))
			assertNull(script.completeArgument(harness.ctx, "100 "))

			// Usage on missing args
			harness.exec("currency")
			assertTrue(harness.output.texts.any { it.contains("Usages:") })
			assertTrue(harness.output.errors.isEmpty())

			// Seed deterministic cache in Storage so unit tests are fast and offline
			val nowSec = System.currentTimeMillis() / 1000
			val cacheJson = """
				{
					"source": "open.er-api.com",
					"updated": "Sun, 20 Dec 2026 00:00:00 +0000",
					"fetchedAt": $nowSec,
					"expiresAt": ${nowSec + 3600},
					"rates": {
						"USD": 1,
						"EUR": 0.935605,
						"PLN": 4.150689,
						"ARS": 1622.943,
						"GBP": 0.782666
					}
				}
			""".trimIndent()
			harness.db.scriptsSection.getSection("currency", true).set("ratesCache", cacheJson)

			// Verify all 12 directed pairs among USD, EUR, PLN, ARS
			val required = listOf("usd", "eur", "pln", "ars")
			for (from in required) {
				for (to in required) {
					if (from != to) {
						harness.exec("currency $from $to")
						assertTrue("Errors on $from->$to: ${harness.output.errors}", harness.output.errors.isEmpty())
						assertEquals(1, harness.output.texts.size)
						val line = harness.output.texts[0]
						assertTrue("Expected formatted conversion, got: $line", line.startsWith("1 ${from.uppercase()} = "))
						assertTrue("Expected target code, got: $line", line.endsWith(" ${to.uppercase()}"))
						assertFalse("Small rate truncated to zero: $line", line.contains("= 0 "))
					}
				}
			}

			// Specific precision checks (especially ARS -> USD not rounding to 0.00)
			harness.exec("currency ars usd")
			assertEquals(listOf("1 ARS = 0.000616 USD"), harness.output.texts)

			harness.exec("currency 100 usd eur pln ars")
			assertEquals(1, harness.output.texts.size)
			val multi = harness.output.texts[0]
			assertTrue(multi.contains("100 USD = 93.56 EUR"))
			assertTrue(multi.contains("100 USD = 415.07 PLN"))
			assertTrue(multi.contains("100 USD = 162294.30 ARS"))

			harness.exec("""currency "12,5" gbp eur""")
			assertEquals(1, harness.output.texts.size)
			assertTrue(harness.output.texts[0].startsWith("12.5 GBP = "))

			// Post-cache completion uses cached rate keys
			assertArrayEquals(arrayOf("PLN"), script.completeArgument(harness.ctx, "pl"))
		}
	}

	@Test
	fun singleFileUtilityAndBrowserScriptsWork() {
		createHarness("scripts.db").use { harness ->
			// Stub Utils.openUrl so browser scripts never open real browser tabs in tests
			harness.ctx.jsEnv.eval(
				"""
				globalThis.__openedUrls = [];
				const __realUtils = Utils;
				globalThis.Utils = {
					openUrl: (u) => globalThis.__openedUrls.push(u),
					completePath: (p) => __realUtils.completePath(p),
					requestUrl: (u) => __realUtils.requestUrl(u),
					assertError: (c, e) => __realUtils.assertError(c, e),
					assertInfo: (c, t) => __realUtils.assertInfo(c, t)
				};
				""".trimIndent()
			)

			// help.js & clear.js
			loadExampleScript(harness, "help")
			loadExampleScript(harness, "clear")
			harness.exec("help")
			assertTrue(harness.output.texts.any { it.contains("Welcome to The Console") })
			assertTrue(harness.output.texts.any { it.contains("alias list | remove <name> | <name> <command...>") })
			assertTrue(harness.output.texts.any { it.contains("repl list | set <name|index> | reset") })
			assertTrue(harness.output.errors.isEmpty())
			harness.cls.handler.handleExecution("clear", harness.cls, harness.ctx)
			assertTrue(harness.output.texts.isEmpty())

			// wikipedia.js
			val wiki = loadExampleScript(harness, "wikipedia")
			assertArrayEquals(arrayOf("pl", "pt"), wiki.completeArgument(harness.ctx, "p"))
			harness.exec("wikipedia")
			assertTrue(harness.output.texts.any { it.contains("Usages:") })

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
			harness.exec("""youtube "lo-fi" beats""")
			assertEquals("https://www.youtube.com/results?search_query=lo-fi%20beats", harness.ctx.jsEnv.eval("__openedUrls.pop()"))

			// www.js
			loadExampleScript(harness, "www")
			harness.exec("www")
			assertTrue(harness.output.texts.any { it.contains("Usages:") })
			harness.exec("www github.com")
			assertEquals("https://github.com", harness.ctx.jsEnv.eval("__openedUrls.pop()"))
			harness.exec("www http://example.org")
			assertEquals("http://example.org", harness.ctx.jsEnv.eval("__openedUrls.pop()"))

			// random.js
			loadExampleScript(harness, "random")
			harness.exec("random")
			assertTrue(harness.output.errors.isEmpty())
			assertTrue(harness.output.texts[0].toLong() >= 0)

			harness.exec("random 10")
			val r1 = harness.output.texts[0].toInt()
			assertTrue(r1 in 0 until 10)

			harness.exec("random 5 5")
			assertEquals(listOf("5"), harness.output.texts)

			harness.exec("random 20 10")
			assertFalse(harness.output.errors.isEmpty())

			// md5file.js (verifying Java 21 HexFormat + all algorithms + path completion)
			val md5 = loadExampleScript(harness, "md5file")
			val sample = tempFolder.newFile("sample.txt")
			Files.writeString(sample.toPath(), "hello", StandardCharsets.UTF_8)

			harness.exec("""md5file "${sample.absolutePath}"""")
			assertEquals(listOf("5d41402abc4b2a76b9719d911017c592"), harness.output.texts)

			harness.exec("""md5file sha256 "${sample.absolutePath}"""")
			assertEquals(listOf("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"), harness.output.texts)

			assertArrayEquals(arrayOf("sha1", "sha256", "sha512"), md5.completeArgument(harness.ctx, "sha"))
		}
	}

	@Test
	fun filesystemModuleWorksWithRelativeAndAbsolutePathsAndCompletion() {
		val workDir = tempFolder.newFolder("fs_work").toPath()
		val subDir = Files.createDirectory(workDir.resolve("subdir"))
		Files.writeString(workDir.resolve("hello.txt"), "hello world", StandardCharsets.UTF_8)
		Files.writeString(subDir.resolve("nested.txt"), "nested content", StandardCharsets.UTF_8)

		createHarness("fs-module.db").use { harness ->
			val installedDir = installExampleModule(harness, "filesystem")
			harness.moduleManager.receiveModulePath(installedDir)

			harness.exec("""cd "${workDir.toAbsolutePath()}"""")
			assertTrue("cd errors: ${harness.output.errors}", harness.output.errors.isEmpty())

			harness.exec("pwd")
			assertEquals(workDir.toRealPath().toString(), harness.output.texts[0])

			// ls lists directories first with trailing '/'
			harness.exec("ls")
			assertEquals(listOf("subdir/\nhello.txt"), harness.output.texts)

			// ls with relative subdir
			harness.exec("ls subdir")
			assertEquals(listOf("nested.txt"), harness.output.texts)

			// cat with relative path
			harness.exec("cat hello.txt")
			assertEquals(listOf("hello world"), harness.output.texts)

			// relative completion
			val cdCmd = harness.cmdManager.get("cd")!!
			assertArrayEquals(arrayOf("subdir"), cdCmd.completeArgument(harness.ctx, "sub"))
			assertArrayEquals(arrayOf("hello.txt", "subdir/"), cdCmd.completeArgument(harness.ctx, "-noargs"))

			// pwd disables argument completion via _completeArgument
			val pwdCmd = harness.cmdManager.get("pwd")!!
			assertArrayEquals(emptyArray<String>(), pwdCmd.completeArgument(harness.ctx, "sub"))

			// cd into relative subdir and cat
			harness.exec("cd subdir")
			harness.exec("cat nested.txt")
			assertEquals(listOf("nested content"), harness.output.texts)
		}
	}

	@Test
	fun jsReplAndRpnReplModulesWorkEndToEnd() {
		createHarness("repl-modules.db").use { harness ->
			val jsReplDir = installExampleModule(harness, "js_repl")
			val rpnReplDir = installExampleModule(harness, "rpn_repl")
			harness.moduleManager.receiveModulePath(jsReplDir)
			harness.moduleManager.receiveModulePath(rpnReplDir)

			// 1) js_repl
			val jsReplName = "scripts/${jsReplDir.fileName}"
			assertTrue(harness.replManager.listAvailableReplNames().contains(jsReplName))

			harness.replManager.setRepl(harness.ctx, jsReplName)
			assertTrue(harness.output.texts.any { it.contains("JavaScript REPL active") })

			harness.exec("const __r = 21 * 2; __r")
			assertEquals(listOf("42"), harness.output.texts)

			harness.input.text = "Math.fl"
			harness.cls.handler.handleCompletion()
			assertEquals("Math.floor", harness.input.text)

			harness.exec("exit")
			assertTrue(harness.output.texts.any { it.contains("Exited JavaScript REPL") })

			// 2) rpn_repl
			val rpnReplName = "scripts/${rpnReplDir.fileName}"
			assertTrue(harness.replManager.listAvailableReplNames().contains(rpnReplName))

			harness.replManager.setRepl(harness.ctx, rpnReplName)
			harness.exec("3 4 + 2 *")
			assertEquals(listOf("14"), harness.output.texts)

			harness.exec("9 sqrt 5 dup * +")
			assertEquals(listOf("28"), harness.output.texts)

			harness.exec("1 2 3 4 sum")
			assertEquals(listOf("10"), harness.output.texts)

			harness.exec("10 0 /")
			assertTrue(harness.output.errors.any { it.contains("Division by zero") })

			harness.input.text = "3 sq"
			harness.cls.handler.handleCompletion()
			assertEquals("3 sqrt", harness.input.text)

			harness.exec("exit")
			assertTrue(harness.output.texts.any { it.contains("Exited RPN REPL") })
		}
	}

	@Test
	fun bashReplModuleWorksEndToEnd() {
		createHarness("bash-repl.db").use { harness ->
			val bashReplDir = installExampleModule(harness, "bash_repl")
			harness.moduleManager.receiveModulePath(bashReplDir)
			val bashReplName = "scripts/${bashReplDir.fileName}"
			assertTrue(harness.replManager.listAvailableReplNames().contains(bashReplName))

			harness.output.reset()
			harness.replManager.setRepl(harness.ctx, bashReplName)

			// If bash isn't installed on this host, init cleanly reports an error and resets handler
			if (harness.output.errors.isNotEmpty()) {
				return
			}

			assertTrue(harness.output.texts.any { it.contains("Bash REPL active") })

			harness.exec("echo hello from bash")
			assertEquals(listOf("hello from bash"), harness.output.texts)

			// Output without trailing newline
			harness.exec("printf 'no_newline'")
			assertEquals(listOf("no_newline"), harness.output.texts)

			// State persists across invocations
			harness.exec("export THECONSOLE_TEST_VAR=ok123")
			harness.exec("echo \$THECONSOLE_TEST_VAR")
			assertEquals(listOf("ok123"), harness.output.texts)

			// compgen completion
			harness.input.text = "ech"
			harness.cls.handler.handleCompletion()
			assertTrue(
				"Expected completion starting with 'echo', got: ${harness.input.text}",
				harness.input.text.orEmpty().startsWith("echo"),
			)

			// Clean exit resets handler
			harness.exec("exit")
			assertTrue(harness.output.texts.any { it.contains("Bash session ended") })
		}
	}

	private fun loadExampleScript(harness: Harness, scriptName: String): ScriptCommand {
		val file = EXAMPLES_DIR.resolve("scripts").resolve("$scriptName.js")
		val code = Files.readString(file, StandardCharsets.UTF_8)
		val features = JsFilesManager.parseProvidedFeatures(code)
		val cmd = ScriptCommand(scriptName, harness.db.scriptsSection.getSection(scriptName, true))
		cmd.setup(code, features)
		harness.cmdManager.put(scriptName, cmd)
		return cmd
	}

	private fun installExampleModule(harness: Harness, moduleName: String): Path {
		val srcIndex = EXAMPLES_DIR.resolve("modules").resolve(moduleName).resolve("index.js")
		val destDir = harness.scriptsDir.resolve(moduleName)
		Files.createDirectories(destDir)
		Files.copy(srcIndex, destDir.resolve("index.js"))
		return destDir
	}

	private fun createHarness(dbName: String): Harness {
		val dbFile = tempFolder.newFile(dbName)
		val db = Database()
		db.load(dbFile.absolutePath)
		val scriptsDir = tempFolder.newFolder("scripts").toPath()

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val window = mock(IWindowController::class.java)
		val ctx = ConsoleContext(window, input, output)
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
		val moduleManager = ModuleManager(db, cmdManager, replManager, provider, scriptsDir)
		listeners.forEach { it.onNewContextCreated(ctx) }

		return Harness(db, scriptsDir, output, input, ctx, cmdManager, replManager, cls, moduleManager)
	}

	private class Harness(
		val db: Database,
		val scriptsDir: Path,
		val output: RecordingConsoleOutput,
		val input: StubPromptInput,
		val ctx: ConsoleContext,
		val cmdManager: CommandManager,
		val replManager: ReplManager,
		val cls: CommandLineService,
		val moduleManager: ModuleManager,
	) : AutoCloseable {
		fun exec(line: String) {
			output.reset()
			cls.handler.handleExecution(line, cls, ctx)
		}

		override fun close() {
			cls.dispose()
			moduleManager.dispose()
			ctx.dispose()
		}
	}

	companion object {
		private val EXAMPLES_DIR: Path = Paths.get("examples").toAbsolutePath().normalize()
	}
}
