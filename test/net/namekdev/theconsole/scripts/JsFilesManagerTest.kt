package net.namekdev.theconsole.scripts

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchEvent
import java.util.LinkedList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import net.namekdev.theconsole.commands.CommandLineHandler
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.commands.internal.ModuleCommand
import net.namekdev.theconsole.commands.internal.ScriptCommand
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextProvider
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.utils.RecursiveWatcher
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class JsFilesManagerTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun standaloneScriptWithMalformedUtf8ByteInCommentRegistersAndReloads() {
		val dbFile = tempFolder.newFile("js-files-encoding.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val scriptsDir = tempFolder.newFolder("scripts").toPath()
		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cmdManager = CommandManager(db)
		val replManager = ReplManager()
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		val logs = AppLogs()
		val loggedErrors = ArrayList<String>()
		val logSub = logs.subscribe { entry ->
			if (entry.isError) {
				loggedErrors.add(entry.text)
			}
		}

		val provider = object : IConsoleContextProvider {
			override val contextForCurrentTab: IConsoleContext get() = ctx
			override val contexts: List<IConsoleContext> get() = listOf(ctx)
			override val generalLogs: AppLogs get() = logs
			override fun registerContextListener(listener: ConsoleContextListener) {}
		}

		val moduleManager = ModuleManager(db, cmdManager, replManager, provider, scriptsDir)
		val jsFilesManager = JsFilesManager(db, provider, cmdManager, moduleManager, scriptsDir)

		try {
			val scriptFile = scriptsDir.resolve("legacy_comment.js")

			// Write valid JS containing an isolated Latin-1 0xE9 byte inside a comment (invalid UTF-8)
			Files.write(
				scriptFile,
				byteArrayOf('/'.code.toByte(), '/'.code.toByte(), ' '.code.toByte(), 0xE9.toByte(), '\n'.code.toByte()) +
					"return 'v1';".toByteArray(StandardCharsets.UTF_8),
			)

			// 1) Initial registration via ENTRY_CREATE
			jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(scriptsDir, Path.of("legacy_comment.js"), ENTRY_CREATE)))
			)

			val cmd = cmdManager.get("legacy_comment")
			assertNotNull("Standalone script with 0xE9 in comment must register", cmd)
			assertEquals("v1", cmd!!.run(ctx, emptyArray()))
			assertTrue("Expected no loader errors on registration, got: $loggedErrors", loggedErrors.isEmpty())

			// 2) Reload via ENTRY_MODIFY with another malformed 0xE9 byte in a comment
			Files.write(
				scriptFile,
				byteArrayOf('/'.code.toByte(), '/'.code.toByte(), ' '.code.toByte(), 0xE9.toByte(), '\n'.code.toByte()) +
					"return 'v2';".toByteArray(StandardCharsets.UTF_8),
			)

			jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(scriptsDir, Path.of("legacy_comment.js"), ENTRY_MODIFY)))
			)

			assertEquals("v2", cmdManager.get("legacy_comment")!!.run(ctx, emptyArray()))
			assertTrue("Expected no loader errors on reload, got: $loggedErrors", loggedErrors.isEmpty())
		} finally {
			logSub.unsubscribe()
			jsFilesManager.dispose()
			moduleManager.dispose()
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun deletingStandaloneScriptDoesNotUnregisterOverwritingModuleCommand() {
		withHarness { h ->
			val sharedScript = h.scriptsDir.resolve("shared.js")
			Files.writeString(sharedScript, "return 'from-script';", StandardCharsets.UTF_8)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("shared.js"), ENTRY_CREATE)))
			)
			val scriptCmd = h.cmdManager.get("shared")
			assertTrue("Expected initial ScriptCommand", scriptCmd is ScriptCommand)
			assertEquals("from-script", scriptCmd!!.run(h.ctx, emptyArray()))

			val modDir = Files.createDirectories(h.scriptsDir.resolve("mod_shared"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						shared: () => "from-module"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(modDir, Path.of("index.js"), ENTRY_CREATE)))
			)
			val moduleCmd = h.cmdManager.get("shared")
			assertTrue("Expected ModuleCommand after module load", moduleCmd is ModuleCommand)
			assertEquals("from-module", moduleCmd!!.run(h.ctx, emptyArray()))

			// Delete standalone shared.js — must retire private tracking without removing the ModuleCommand
			Files.delete(sharedScript)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("shared.js"), ENTRY_DELETE)))
			)

			assertSame(
				"Deleting standalone shared.js must not unregister the overwriting ModuleCommand",
				moduleCmd,
				h.cmdManager.get("shared"),
			)
			assertEquals("from-module", h.cmdManager.get("shared")!!.run(h.ctx, emptyArray()))

			// Recreating shared.js later should register cleanly (verifies private tracking was removed)
			Files.writeString(sharedScript, "return 'from-script-v2';", StandardCharsets.UTF_8)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("shared.js"), ENTRY_CREATE)))
			)
			val recreatedScriptCmd = h.cmdManager.get("shared")
			assertTrue("Recreating shared.js should register a new ScriptCommand", recreatedScriptCmd is ScriptCommand)
			assertEquals("from-script-v2", recreatedScriptCmd!!.run(h.ctx, emptyArray()))

			// Ordinary deletion of an owned standalone script still removes it
			Files.delete(sharedScript)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("shared.js"), ENTRY_DELETE)))
			)
			assertNull("Deleting owned standalone script should remove it from CommandManager", h.cmdManager.get("shared"))
		}
	}

	@Test
	fun deletingOrReloadingModuleDoesNotUnregisterOverwritingStandaloneScript() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("mod_reverse"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						reverse: () => "from-module",
						modOnly: () => "only-module"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(modDir, Path.of("index.js"), ENTRY_CREATE)))
			)
			assertTrue("Expected initial ModuleCommand for reverse", h.cmdManager.get("reverse") is ModuleCommand)
			assertTrue("Expected initial ModuleCommand for modOnly", h.cmdManager.get("modOnly") is ModuleCommand)

			// Standalone reverse.js overwrites "reverse" in CommandManager
			val reverseScript = h.scriptsDir.resolve("reverse.js")
			Files.writeString(reverseScript, "return 'from-script';", StandardCharsets.UTF_8)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("reverse.js"), ENTRY_CREATE)))
			)
			val scriptCmd = h.cmdManager.get("reverse")
			assertTrue("Expected ScriptCommand after standalone script load", scriptCmd is ScriptCommand)
			assertEquals("from-script", scriptCmd!!.run(h.ctx, emptyArray()))

			// 1) Reload module dropping "reverse" while keeping "modOnly" — must leave ScriptCommand "reverse" intact
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						modOnly: () => "only-module-v2"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(modDir, Path.of("index.js"), ENTRY_MODIFY)))
			)
			assertSame(
				"Reloading module that drops 'reverse' must not unregister the overwriting ScriptCommand",
				scriptCmd,
				h.cmdManager.get("reverse"),
			)
			assertEquals("only-module-v2", h.cmdManager.get("modOnly")!!.run(h.ctx, emptyArray()))

			// 2) Re-export "reverse" in module, overwrite again with standalone script, then delete module entry file
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						reverse: () => "from-module-v3",
						modOnly: () => "only-module-v3"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(modDir, Path.of("index.js"), ENTRY_MODIFY)))
			)
			assertTrue(h.cmdManager.get("reverse") is ModuleCommand)

			val reverseScript2 = h.scriptsDir.resolve("reverse.js")
			Files.delete(reverseScript2)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("reverse.js"), ENTRY_DELETE)))
			)
			Files.writeString(reverseScript2, "return 'from-script-v2';", StandardCharsets.UTF_8)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("reverse.js"), ENTRY_CREATE)))
			)
			val scriptCmd2 = h.cmdManager.get("reverse")
			assertTrue(scriptCmd2 is ScriptCommand)

			Files.delete(indexJs)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(modDir, Path.of("index.js"), ENTRY_DELETE)))
			)

			assertSame(
				"Deleting module entry file must not unregister the overwriting ScriptCommand",
				scriptCmd2,
				h.cmdManager.get("reverse"),
			)
			assertEquals("from-script-v2", h.cmdManager.get("reverse")!!.run(h.ctx, emptyArray()))
			assertNull("Owned module command modOnly should still be unregistered on module delete", h.cmdManager.get("modOnly"))
		}
	}

	@Test
	fun commandManagerConditionalRemoveChecksExactObjectIdentityWithoutCallingEquals() {
		val dbFile = tempFolder.newFile("cmd-identity.db")
		val db = Database()
		db.load(dbFile.absolutePath)
		val cmdManager = CommandManager(db)

		val equalsCalls = AtomicInteger(0)

		class EqualCommand(val tag: String) : ICommand {
			override fun run(executionContext: IConsoleContext, args: Array<String>): Any? = tag
			override fun completeArgument(executionContext: IConsoleContext, testArgument: String): Array<String>? = null
			override fun equals(other: Any?): Boolean {
				equalsCalls.incrementAndGet()
				return other is EqualCommand && other.tag == tag
			}
			override fun hashCode(): Int = tag.hashCode()
		}

		val first = EqualCommand("same")
		val second = EqualCommand("same")
		assertEquals("Distinct instances with equal value", first, second)
		equalsCalls.set(0)

		cmdManager.put("dup", first)
		assertFalse("remove(name, expected) must require exact identity (===), not equals()", cmdManager.remove("dup", second))
		assertSame(first, cmdManager.get("dup"))
		assertEquals("CommandManager must never invoke command.equals()", 0, equalsCalls.get())

		assertTrue("remove(name, expected) should remove the exact registered instance", cmdManager.remove("dup", first))
		assertNull(cmdManager.get("dup"))
		assertFalse("Removing an already absent command should return false", cmdManager.remove("dup", first))
		assertEquals("CommandManager must never invoke command.equals() during removal", 0, equalsCalls.get())

		// Concurrent race: replacing with an equal-but-distinct command while removing the prior instance
		val failure = AtomicReference<Throwable>()
		repeat(200) {
			val prior = EqualCommand("same")
			val replacement = EqualCommand("same")
			cmdManager.put("race", prior)

			val start = CountDownLatch(1)
			val removedPrior = AtomicBoolean(false)
			val remover = Thread {
				try {
					start.await(2, TimeUnit.SECONDS)
					removedPrior.set(cmdManager.remove("race", prior))
				} catch (t: Throwable) {
					failure.compareAndSet(null, t)
				}
			}
			val replacer = Thread {
				try {
					start.await(2, TimeUnit.SECONDS)
					cmdManager.put("race", replacement)
				} catch (t: Throwable) {
					failure.compareAndSet(null, t)
				}
			}

			remover.start()
			replacer.start()
			start.countDown()
			remover.join(2_000)
			replacer.join(2_000)

			failure.get()?.let { throw AssertionError("Unexpected error in concurrent identity race", it) }
			// Whether remove ran before put (removedPrior=true) or after put (removedPrior=false),
			// replacement MUST ALWAYS still be registered — it must never be removed as equal to prior.
			assertSame("Concurrent put of equal replacement must never be evicted by remove(prior)", replacement, cmdManager.get("race"))
		}
		assertEquals("CommandManager must never invoke command.equals() under concurrent contention", 0, equalsCalls.get())
	}

	@Test
	fun deletingSubdirectoryUnregistersStandaloneScriptsUnderItWhilePreservingSiblings() {
		withHarness { h ->
			val toolsDir = Files.createDirectories(h.scriptsDir.resolve("tools"))
			val nestedDir = Files.createDirectories(toolsDir.resolve("nested"))
			val tools2Dir = Files.createDirectories(h.scriptsDir.resolve("tools2"))
			val otherDir = Files.createDirectories(h.scriptsDir.resolve("other"))

			val pingFile = toolsDir.resolve("ping.js")
			val pongFile = nestedDir.resolve("pong.js")
			val keepPrefixFile = tools2Dir.resolve("keep_prefix.js")
			val keepOtherFile = otherDir.resolve("keep.js")

			Files.writeString(pingFile, "return 'ping-v1';", StandardCharsets.UTF_8)
			Files.writeString(pongFile, "return 'pong-v1';", StandardCharsets.UTF_8)
			Files.writeString(keepPrefixFile, "return 'tools2';", StandardCharsets.UTF_8)
			Files.writeString(keepOtherFile, "return 'other';", StandardCharsets.UTF_8)

			h.jsFilesManager.handleWatchEvents(
				LinkedList(
					listOf(
						watchEvent(h.scriptsDir, Path.of("tools"), ENTRY_CREATE),
						watchEvent(h.scriptsDir, Path.of("tools2"), ENTRY_CREATE),
						watchEvent(h.scriptsDir, Path.of("other"), ENTRY_CREATE),
					)
				)
			)

			assertEquals("ping-v1", h.cmdManager.get("ping")!!.run(h.ctx, emptyArray()))
			assertEquals("pong-v1", h.cmdManager.get("pong")!!.run(h.ctx, emptyArray()))
			assertEquals("tools2", h.cmdManager.get("keep_prefix")!!.run(h.ctx, emptyArray()))
			assertEquals("other", h.cmdManager.get("keep")!!.run(h.ctx, emptyArray()))

			// Delete scripts/tools recursively and emit ONLY ENTRY_DELETE for the subdirectory
			Files.delete(pongFile)
			Files.delete(nestedDir)
			Files.delete(pingFile)
			Files.delete(toolsDir)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("tools"), ENTRY_DELETE)))
			)

			assertNull("Standalone script directly in deleted folder must be unregistered", h.cmdManager.get("ping"))
			assertNull("Nested standalone script in deleted folder must be unregistered", h.cmdManager.get("pong"))
			assertEquals(
				"Sibling folder sharing string prefix ('tools2') must remain registered",
				"tools2",
				h.cmdManager.get("keep_prefix")!!.run(h.ctx, emptyArray()),
			)
			assertEquals(
				"Unrelated sibling folder must remain registered",
				"other",
				h.cmdManager.get("keep")!!.run(h.ctx, emptyArray()),
			)

			// Re-creating tools/ping.js later registers cleanly
			Files.createDirectories(toolsDir)
			Files.writeString(pingFile, "return 'ping-v2';", StandardCharsets.UTF_8)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("tools"), ENTRY_CREATE)))
			)
			assertEquals("ping-v2", h.cmdManager.get("ping")!!.run(h.ctx, emptyArray()))
		}
	}

	@Test
	fun deletingContainerDirectoryUnregistersBothModulesAndStandaloneScripts() {
		withHarness { h ->
			val groupDir = Files.createDirectories(h.scriptsDir.resolve("group"))
			val modDir = Files.createDirectories(groupDir.resolve("mymod"))
			val indexJs = modDir.resolve("index.js")
			val helperJs = groupDir.resolve("helper.js")
			val outsideJs = h.scriptsDir.resolve("outside.js")

			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						modcmd: () => "from-mod"
					},
					commandLineHandler: {
						init: function(ctx, utils) { this.ctx = ctx; },
						handleCompletion: function() {},
						handleExecution: function(input) { return true; },
						dispose: function() { globalThis.__groupModReplDisposed = true; }
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			Files.writeString(helperJs, "return 'from-helper';", StandardCharsets.UTF_8)
			Files.writeString(outsideJs, "return 'outside';", StandardCharsets.UTF_8)

			h.jsFilesManager.handleWatchEvents(
				LinkedList(
					listOf(
						watchEvent(h.scriptsDir, Path.of("group"), ENTRY_CREATE),
						watchEvent(h.scriptsDir, Path.of("outside.js"), ENTRY_CREATE),
					)
				)
			)

			assertTrue("Expected ModuleCommand for modcmd", h.cmdManager.get("modcmd") is ModuleCommand)
			assertEquals("from-mod", h.cmdManager.get("modcmd")!!.run(h.ctx, emptyArray()))
			assertTrue("Expected ScriptCommand for helper", h.cmdManager.get("helper") is ScriptCommand)
			assertEquals("from-helper", h.cmdManager.get("helper")!!.run(h.ctx, emptyArray()))
			assertEquals("outside", h.cmdManager.get("outside")!!.run(h.ctx, emptyArray()))

			val replName = "group/mymod"
			assertTrue("Expected module REPL '$replName' to be registered", h.replManager.listAvailableReplNames().contains(replName))
			h.replManager.setRepl(h.ctx, replName)
			assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)

			// Delete container directory scripts/group containing both module and standalone script
			Files.delete(indexJs)
			Files.delete(modDir)
			Files.delete(helperJs)
			Files.delete(groupDir)
			h.jsFilesManager.handleWatchEvents(
				LinkedList(listOf(watchEvent(h.scriptsDir, Path.of("group"), ENTRY_DELETE)))
			)

			assertNull("Module command inside deleted container folder must be unregistered", h.cmdManager.get("modcmd"))
			assertNull("Standalone script inside deleted container folder must be unregistered", h.cmdManager.get("helper"))
			assertFalse("Module REPL inside deleted container folder must be unregistered", h.replManager.listAvailableReplNames().contains(replName))
			assertEquals(
				"Active tab using deleted module REPL must be reset to default CommandLineHandler",
				CommandLineHandler::class.java.name,
				h.replManager.getCurrentRepl(h.ctx).name,
			)
			assertEquals(true, h.ctx.jsEnv.eval("globalThis.__groupModReplDisposed"))
			assertEquals(
				"Standalone script outside deleted container folder must remain registered",
				"outside",
				h.cmdManager.get("outside")!!.run(h.ctx, emptyArray()),
			)
		}
	}

	@Test
	fun watchEventsRunOffFxThreadAndDisposeShutsDownReloadExecutor() {
		FxTestSupport.initJavaFxToolkit()

		withHarness { h ->
			val reloadedLatch = CountDownLatch(1)
			val ranOnFxThread = AtomicBoolean(true)
			val reloadThreadName = AtomicReference<String>()

			h.ctx.jsEnv.bindObject(
				"__watchProbe",
				Runnable {
					ranOnFxThread.set(Platform.isFxApplicationThread())
					reloadThreadName.set(Thread.currentThread().name)
					reloadedLatch.countDown()
				},
			)

			h.jsFilesManager.init()
			Thread.sleep(150)

			// Create a live module whose onload invokes our thread probe
			val modDir = Files.createDirectories(h.scriptsDir.resolve("threadprobe"))
			Files.writeString(
				modDir.resolve("index.js"),
				"""
				module.exports = {
					onload: function() {
						__watchProbe.run();
					},
					commands: {
						probeCmd: () => "ok"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			assertTrue("Timed out waiting for live watch reload", reloadedLatch.await(5, TimeUnit.SECONDS))
			assertFalse("JsFilesManager watch reload must run off the JavaFX Application Thread", ranOnFxThread.get())
			assertEquals("TheConsole-ScriptsReload", reloadThreadName.get())

			// onload() runs slightly before ModuleManager.refreshCommands() registers commands in CommandManager
			val deadline = System.currentTimeMillis() + 5_000
			while (System.currentTimeMillis() < deadline && h.cmdManager.get("probeCmd") == null) {
				Thread.sleep(10)
			}
			assertNotNull("Watched module command should register cleanly", h.cmdManager.get("probeCmd"))

			val reloadExecutor = FxTestSupport.getPrivateField(h.jsFilesManager, "reloadExecutor") as? ExecutorService
			assertNotNull("Expected background reloadExecutor to be created", reloadExecutor)

			h.jsFilesManager.dispose()
			assertTrue("reloadExecutor must be shut down on dispose()", reloadExecutor!!.isShutdown)
			assertNull("reloadExecutor field must be cleared on dispose()", FxTestSupport.getPrivateField(h.jsFilesManager, "reloadExecutor"))
		}
	}

	@Test
	fun disposeDoesNotBlockWhileHandleWatchEventsHoldsScriptsLock() {
		withHarness { h ->
			val reloadEntered = CountDownLatch(1)
			val releaseReload = CountDownLatch(1)
			h.ctx.jsEnv.bindObject(
				"__blockReload",
				Runnable {
					reloadEntered.countDown()
					try {
						releaseReload.await(10, TimeUnit.SECONDS)
					} catch (_: InterruptedException) {
					}
				},
			)

			val modDir = Files.createDirectories(h.scriptsDir.resolve("slowmod"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() {
						__blockReload.run();
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			val reloadThread = Thread {
				h.jsFilesManager.handleWatchEvents(
					LinkedList(listOf(watchEvent(modDir, Path.of("index.js"), ENTRY_CREATE)))
				)
			}
			reloadThread.isDaemon = true
			reloadThread.start()

			assertTrue("Timed out waiting for handleWatchEvents to hold scriptsLock", reloadEntered.await(5, TimeUnit.SECONDS))

			try {
				val startNanos = System.nanoTime()
				h.jsFilesManager.dispose()
				val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
				assertTrue("JsFilesManager.dispose() must not block on scriptsLock (took ${elapsedMs}ms)", elapsedMs < 500)
			} finally {
				releaseReload.countDown()
				reloadThread.join(5_000)
			}
		}
	}

	private fun withHarness(block: (Harness) -> Unit) {
		val dbFile = tempFolder.newFile()
		val db = Database()
		db.load(dbFile.absolutePath)

		val scriptsDir = tempFolder.newFolder("scripts").toPath()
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

		val moduleManager = ModuleManager(db, cmdManager, replManager, provider, scriptsDir)
		val jsFilesManager = JsFilesManager(db, provider, cmdManager, moduleManager, scriptsDir)
		listeners.forEach { it.onNewContextCreated(ctx) }

		try {
			block(Harness(scriptsDir, ctx, cmdManager, replManager, moduleManager, jsFilesManager))
		} finally {
			jsFilesManager.dispose()
			moduleManager.dispose()
			cls.dispose()
			ctx.dispose()
		}
	}

	private class Harness(
		val scriptsDir: Path,
		val ctx: ConsoleContext,
		val cmdManager: CommandManager,
		val replManager: ReplManager,
		val moduleManager: ModuleManager,
		val jsFilesManager: JsFilesManager,
	)

	private fun watchEvent(
		parentDir: Path,
		relativePath: Path,
		kind: WatchEvent.Kind<Path>,
	): RecursiveWatcher.FileChangeEvent =
		RecursiveWatcher.FileChangeEvent(
			parentDir,
			object : WatchEvent<Path> {
				override fun kind(): WatchEvent.Kind<Path> = kind
				override fun count(): Int = 1
				override fun context(): Path = relativePath
			},
		)
}
