package net.namekdev.theconsole.scripts.execution

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class JsUtilsProviderTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()
	@Test
	fun stackTracesAndUtf8ErrorMessagesFlushImmediatelyWithoutCrOrCorruption() {
		val output = RecordingConsoleOutput()
		val ctx = mock(IConsoleContext::class.java)
		`when`(ctx.output).thenReturn(output)

		val utils = JsUtilsProvider(ctx)
		try {
			val utf8MissingBinary = "nonexistent_błąd_日本語_executable"
			val exitCode = utils.exec(utf8MissingBinary)
			assertEquals(-1, exitCode)
			assertTrue("Expected stack trace lines to flush immediately on exec failure", output.errors.isNotEmpty())
			assertTrue(
				"Error lines must not contain trailing CR characters",
				output.errors.none { it.contains('\r') },
			)
			val execJoined = output.errors.joinToString("\n")
			assertTrue("Expected UTF-8 message preserved without corruption, got: $execJoined", execJoined.contains("błąd") && execJoined.contains("日本語"))
			assertTrue("Expected stack trace frame in flushed output, got: $execJoined", execJoined.contains("JsUtilsProvider"))

			output.errors.clear()
			utils.execAsync(utf8MissingBinary)
			assertTrue("Expected stack trace lines to flush immediately on execAsync failure", output.errors.isNotEmpty())
			assertTrue(output.errors.none { it.contains('\r') })
			val asyncJoined = output.errors.joinToString("\n")
			assertTrue("Expected UTF-8 preserved on execAsync failure, got: $asyncJoined", asyncJoined.contains("błąd") && asyncJoined.contains("日本語"))

			output.errors.clear()
			val badUrlResult = utils.requestUrl("not_a_valid_scheme://błąd/日本語")
			assertNull(badUrlResult)
			assertTrue("Expected stack trace lines to flush immediately on requestUrl failure", output.errors.isNotEmpty())
			assertTrue(output.errors.none { it.contains('\r') })
			val urlJoined = output.errors.joinToString("\n")
			assertTrue("Expected UTF-8 preserved on requestUrl failure, got: $urlJoined", urlJoined.contains("błąd") && urlJoined.contains("日本語"))
		} finally {
			utils.dispose()
		}
	}

	@Test
	fun requestUrlReadsUtf8ResponseCleanly() {
		val output = RecordingConsoleOutput()
		val ctx = mock(IConsoleContext::class.java)
		`when`(ctx.output).thenReturn(output)

		val expectedBody = "Cześć świat — 日本語 response"
		val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
		server.createContext("/utf8") { exchange ->
			val bytes = expectedBody.toByteArray(StandardCharsets.UTF_8)
			exchange.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
			exchange.sendResponseHeaders(200, bytes.size.toLong())
			exchange.responseBody.use { it.write(bytes) }
		}
		server.start()

		val utils = JsUtilsProvider(ctx, connectTimeoutMs = 2_000, readTimeoutMs = 2_000)
		try {
			val response = utils.requestUrl("http://127.0.0.1:${server.address.port}/utf8")
			assertEquals(expectedBody, response)
			assertTrue("Expected no error entries on successful request, got: ${output.errors}", output.errors.isEmpty())
		} finally {
			utils.dispose()
			server.stop(0)
		}
	}

	@Test
	fun requestUrlEnforcesBoundedReadTimeoutAndFlushesTimeoutError() {
		val output = RecordingConsoleOutput()
		val ctx = mock(IConsoleContext::class.java)
		`when`(ctx.output).thenReturn(output)

		val releaseServer = CountDownLatch(1)
		val serverSocket = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
		val serverThread = Thread({
			try {
				serverSocket.accept().use {
					releaseServer.await(5, TimeUnit.SECONDS)
				}
			} catch (_: Exception) {
			}
		}, "HangingTestServer").apply {
			isDaemon = true
			start()
		}

		val utils = JsUtilsProvider(ctx, connectTimeoutMs = 1_000, readTimeoutMs = 250)
		try {
			val startMs = System.currentTimeMillis()
			val result = utils.requestUrl("http://127.0.0.1:${serverSocket.localPort}/slow")
			val elapsedMs = System.currentTimeMillis() - startMs

			assertNull("Timed-out requestUrl should return null", result)
			assertTrue("Expected requestUrl to time out quickly, took ${elapsedMs}ms", elapsedMs < 4_000)
			assertTrue("Expected timeout stack trace to flush immediately to output", output.errors.isNotEmpty())
			assertFalse(
				"Error entries must not contain CR characters",
				output.errors.any { it.contains('\r') },
			)
			val joined = output.errors.joinToString("\n")
			assertTrue("Expected SocketTimeoutException in flushed output, got: $joined", joined.contains("SocketTimeoutException"))
		} finally {
			releaseServer.countDown()
			try {
				serverSocket.close()
			} catch (_: Exception) {
			}
			serverThread.join(1_000)
			utils.dispose()
		}
	}

	@Test
	fun splitCommandLineAndExecRoundTripPreserveNonBreakingSpaces() {
		// Direct unquoted command containing U+00A0 in executable and argument tokens
		val nbspExe = "nonexistent\u00A0tool"
		val nbspArg = "arg\u00A0value"
		assertEquals(
			listOf(nbspExe, nbspArg),
			JsUtilsProvider.splitCommandLine("$nbspExe $nbspArg"),
		)

		// Quoted Console exec round trip: CommandLineHandler -> ExecCommand -> argsToString -> splitCommandLine
		val dbFile = tempFolder.newFile("exec-nbsp.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		try {
			val roundTripped = ctx.jsUtils.argsToString(arrayOf(nbspExe, nbspArg))
			assertEquals(listOf(nbspExe, nbspArg), JsUtilsProvider.splitCommandLine(roundTripped))

			cls.handler.handleExecution("""exec "$nbspExe" "$nbspArg"""", cls, ctx)
			val errorText = output.errors.joinToString("\n")
			assertTrue(
				"ProcessBuilder should attempt to launch the unsplit U+00A0 executable token, got: $errorText",
				errorText.contains(nbspExe),
			)
		} finally {
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun execDiscardsChildOutputAndDoesNotDeadlockOnVerboseChild() {
		val output = RecordingConsoleOutput()
		val ctx = mock(IConsoleContext::class.java)
		`when`(ctx.output).thenReturn(output)

		val javaHome = Path.of(System.getProperty("java.home"))
		val javaBin = if (Files.isRegularFile(javaHome.resolve("bin/java.exe"))) {
			javaHome.resolve("bin/java.exe")
		} else {
			javaHome.resolve("bin/java")
		}
		val testClassesDir = Path.of(VerboseChildMain::class.java.protectionDomain.codeSource.location.toURI())
		val kotlinStdlibPath = Path.of(Unit::class.java.protectionDomain.codeSource.location.toURI())
		val classpath = listOf(testClassesDir.toString(), kotlinStdlibPath.toString()).joinToString(File.pathSeparator)

		val utils = JsUtilsProvider(ctx)
		val pool = Executors.newSingleThreadExecutor()
		try {
			val cmdLine = utils.argsToString(
				arrayOf(
					javaBin.toAbsolutePath().toString(),
					"-cp",
					classpath,
					VerboseChildMain::class.java.name,
				)
			)

			val future = pool.submit(Callable { utils.exec(cmdLine) })
			val exitCode = future.get(15, TimeUnit.SECONDS)

			assertEquals("Verbose child writing >100KB to stdout and stderr should exit 0 without deadlocking", 0, exitCode)
			assertTrue("Expected no error stream output, got: ${output.errors}", output.errors.isEmpty())
		} finally {
			pool.shutdownNow()
			utils.dispose()
		}
	}

	object VerboseChildMain {
		@JvmStatic
		fun main(args: Array<String>) {
			val chunk = ByteArray(8192) { 'A'.code.toByte() }
			repeat(20) {
				System.out.write(chunk)
				System.err.write(chunk)
			}
			System.out.flush()
			System.err.flush()
		}
	}
}
