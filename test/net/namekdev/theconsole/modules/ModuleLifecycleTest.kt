package net.namekdev.theconsole.modules

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchEvent
import java.util.LinkedList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.commands.CommandLineHandler
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.scripts.JsFilesManager
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextProvider
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.utils.RecursiveWatcher
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class ModuleLifecycleTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun runtimeModuleCreationLoadsModuleInsteadOfStandaloneIndexScript() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("freshmod"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						hello: () => "hello-from-freshmod"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			// Simulate runtime ENTRY_CREATE on index.js (module not yet in loadedModules)
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(modDir, Path.of("index.js"), ENTRY_CREATE),
				)
			)

			assertTrue("Module directory should be recognized as loaded", h.moduleManager.doesFileBelongToModule(modDir))
			assertTrue(
				"Nested subfile path should belong to module",
				h.moduleManager.doesFileBelongToModule(modDir.resolve("lib/helper.js")),
			)
			assertNull("Module index.js must NOT be registered as standalone 'index' script", h.cmdManager.get("index"))
			val helloCmd = h.cmdManager.get("hello")
			assertNotNull("Module command 'hello' should be registered", helloCmd)
			assertEquals("hello-from-freshmod", helloCmd!!.run(h.ctx, emptyArray()))

			// A standalone index.js placed directly in scriptsDir itself must NOT treat scriptsDir as a module
			val rootIndex = h.scriptsDir.resolve("index.js")
			Files.writeString(rootIndex, """console.log("root-script");""", StandardCharsets.UTF_8)
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(h.scriptsDir, Path.of("index.js"), ENTRY_CREATE),
				)
			)
			assertFalse("scriptsDir itself must never be loaded as a module", h.moduleManager.doesFileBelongToModule(h.scriptsDir))
			assertNotNull("Root scripts/index.js should still work as standalone script", h.cmdManager.get("index"))
		}
	}

	@Test
	fun deletingAuxiliaryOrTempFileInsideModuleDoesNotUnloadModule() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("auxmod"))
			val libDir = Files.createDirectories(modDir.resolve("lib"))
			val helperJs = libDir.resolve("helper.js")
			val swapFile = modDir.resolve(".index.js.swp")

			Files.writeString(helperJs, """module.exports = { tag: "helper" };""", StandardCharsets.UTF_8)
			Files.writeString(swapFile, "swap", StandardCharsets.UTF_8)
			Files.writeString(
				modDir.resolve("index.js"),
				"""
				module.exports = {
					onload: function() { console.log("aux-loaded"); },
					onunload: function() { console.log("aux-unloaded"); },
					commands: {
						auxCmd: () => "aux-ok"
					},
					commandLineHandler: {
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("aux-repl:" + inp);
						}
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.moduleManager.receiveModulePath(modDir)
			val replName = "scripts/auxmod"
			assertNotNull(h.cmdManager.get("auxCmd"))
			assertNotNull(h.replManager.getDynamicRepl(replName))

			// 1) Deleting a non-.js temp/swap file (plus parent dir ENTRY_MODIFY as emitted on Windows) must NOT unload or reload
			h.output.reset()
			Files.delete(swapFile)
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(h.scriptsDir, Path.of("auxmod"), ENTRY_MODIFY),
					watchEvent(modDir, Path.of(".index.js.swp"), ENTRY_DELETE),
				)
			)

			assertTrue("Module must remain loaded after swap file delete", h.moduleManager.doesFileBelongToModule(modDir))
			assertNotNull("Command must stay registered after swap file delete", h.cmdManager.get("auxCmd"))
			assertNotNull("REPL must stay registered after swap file delete", h.replManager.getDynamicRepl(replName))
			assertFalse("onunload must not fire on temp/swap file deletion", h.output.texts.contains("aux-unloaded"))

			// 2) Deleting an auxiliary .js file while index.js still exists should reload, NOT unload/remove the module
			h.output.reset()
			Files.delete(helperJs)
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(libDir, Path.of("helper.js"), ENTRY_DELETE),
				)
			)

			assertTrue("Module must remain loaded after auxiliary .js delete", h.moduleManager.doesFileBelongToModule(modDir))
			assertNotNull("Command must remain registered after auxiliary .js delete", h.cmdManager.get("auxCmd"))
			assertEquals("aux-ok", h.cmdManager.get("auxCmd")!!.run(h.ctx, emptyArray()))
			assertNotNull("REPL must remain registered after auxiliary .js delete", h.replManager.getDynamicRepl(replName))
			assertTrue("Auxiliary .js delete should trigger module reload", h.output.texts.contains("aux-loaded"))
		}
	}

	@Test
	fun deletingModuleEntryFileUnloadsModuleCommandsReplAndResetsActiveTab() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("delentry"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() { console.log("delentry-loaded"); },
					onunload: function() { console.log("delentry-unloaded"); },
					commands: {
						cmdA: () => "a",
						cmdB: () => "b"
					},
					commandLineHandler: {
						init: function() { console.log("delentry-repl-init"); },
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("repl:" + inp);
						},
						dispose: function() { console.log("delentry-repl-disposed"); }
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.moduleManager.receiveModulePath(modDir)
			val replName = "scripts/delentry"
			h.replManager.setRepl(h.ctx, replName)
			assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)
			assertNotNull(h.cmdManager.get("cmdA"))
			assertNotNull(h.cmdManager.get("cmdB"))

			h.output.reset()
			Files.delete(indexJs)
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(modDir, Path.of("index.js"), ENTRY_DELETE),
				)
			)

			assertFalse("Deleted module must be removed from loadedModules", h.moduleManager.doesFileBelongToModule(modDir))
			assertNull("findModuleForPath must return null after deletion", h.moduleManager.findModuleForPath(indexJs))
			assertNull("Command cmdA must be unregistered", h.cmdManager.get("cmdA"))
			assertNull("Command cmdB must be unregistered", h.cmdManager.get("cmdB"))
			assertNull("Module REPL must be removed from ReplManager", h.replManager.getDynamicRepl(replName))
			assertFalse(
				"Deleted module REPL must not appear in available REPLs",
				h.replManager.listAvailableReplNames().contains(replName),
			)
			assertTrue(
				"Active tab using deleted module REPL must be reset to default CommandLineHandler",
				h.replManager.getCurrentRepl(h.ctx) is CommandLineHandler,
			)
			assertTrue("Module REPL dispose() should have run before unload", h.output.texts.contains("delentry-repl-disposed"))
			assertTrue("Module onunload() should have run", h.output.texts.contains("delentry-unloaded"))
			assertNull("Module global binding should be removed from JS context", h.ctx.jsEnv.getObject("delentry"))
		}
	}

	@Test
	fun deletingModuleDirectoryUnloadsModuleWithoutTouchingStandaloneScripts() {
		withHarness { h ->
			// Register an unrelated standalone script sharing a filename with a module subfile
			val standaloneHelper = h.scriptsDir.resolve("helper.js")
			Files.writeString(standaloneHelper, """console.log("standalone-helper");""", StandardCharsets.UTF_8)
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(h.scriptsDir, Path.of("helper.js"), ENTRY_CREATE),
				)
			)
			assertNotNull("Standalone helper script should be registered", h.cmdManager.get("helper"))

			val modDir = Files.createDirectories(h.scriptsDir.resolve("deldir"))
			val libDir = Files.createDirectories(modDir.resolve("lib"))
			val modHelper = libDir.resolve("helper.js")
			val indexJs = modDir.resolve("index.js")
			Files.writeString(modHelper, """module.exports = {};""", StandardCharsets.UTF_8)
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onunload: function() { console.log("deldir-unloaded"); },
					commands: {
						dirCmd: () => "dir-ok"
					},
					commandLineHandler: {
						handleExecution: function() {}
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.moduleManager.receiveModulePath(modDir)
			val replName = "scripts/deldir"
			h.replManager.setRepl(h.ctx, replName)
			assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)

			// Delete the entire module directory tree on disk before delivering ENTRY_DELETE for the directory itself
			Files.delete(modHelper)
			Files.delete(libDir)
			Files.delete(indexJs)
			Files.delete(modDir)

			h.output.reset()
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(h.scriptsDir, Path.of("deldir"), ENTRY_DELETE),
					watchEvent(libDir, Path.of("helper.js"), ENTRY_DELETE),
				)
			)

			assertFalse("Deleted module dir must be removed from loadedModules", h.moduleManager.doesFileBelongToModule(modDir))
			assertNull("Module command must be unregistered", h.cmdManager.get("dirCmd"))
			assertNull("Module REPL must be removed", h.replManager.getDynamicRepl(replName))
			assertTrue(
				"Active tab using deleted module REPL must be reset to default CommandLineHandler",
				h.replManager.getCurrentRepl(h.ctx) is CommandLineHandler,
			)
			assertTrue("Module onunload() should have run", h.output.texts.contains("deldir-unloaded"))
			assertNotNull(
				"Unrelated standalone script 'helper' must NOT be removed when module subfile helper.js is deleted",
				h.cmdManager.get("helper"),
			)
		}
	}

	@Test
	fun reloadingModuleThatDropsCommandsUnregistersStaleCommands() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("dropcmds"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						alpha: () => "alpha-v1",
						beta: () => "beta-v1"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.moduleManager.receiveModulePath(modDir)
			assertEquals("alpha-v1", h.cmdManager.get("alpha")!!.run(h.ctx, emptyArray()))
			assertEquals("beta-v1", h.cmdManager.get("beta")!!.run(h.ctx, emptyArray()))

			// Reload with module.exports omitting commands entirely
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() { console.log("dropcmds-v2"); }
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.output.reset()
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(modDir, Path.of("index.js"), ENTRY_MODIFY),
				)
			)

			assertTrue("Module should remain loaded after reload", h.moduleManager.doesFileBelongToModule(modDir))
			assertTrue("Reloaded module onload should have run", h.output.texts.contains("dropcmds-v2"))
			assertNull("Previously registered command 'alpha' must be unregistered", h.cmdManager.get("alpha"))
			assertNull("Previously registered command 'beta' must be unregistered", h.cmdManager.get("beta"))
		}
	}

	@Test
	fun atomicEditorSaveReloadsModuleInPlaceAndKeepsActiveReplAttached() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("atomicmod"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() { console.log("atomic-v1-loaded"); },
					onunload: function() { console.log("atomic-v1-unloaded"); },
					commands: {
						atomicCmd: () => "v1"
					},
					commandLineHandler: {
						init: function() { console.log("atomic-repl-v1-init"); },
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("v1:" + inp);
						},
						dispose: function() { console.log("atomic-repl-v1-dispose"); }
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.moduleManager.receiveModulePath(modDir)
			val replName = "scripts/atomicmod"
			h.replManager.setRepl(h.ctx, replName)
			assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)
			assertEquals("v1", h.cmdManager.get("atomicCmd")!!.run(h.ctx, emptyArray()))

			// Simulate atomic safe-write save: updated index.js is already in place on disk,
			// and the watcher batch delivers [ENTRY_DELETE index.js, ENTRY_CREATE index.js].
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() { console.log("atomic-v2-loaded"); },
					onunload: function() { console.log("atomic-v2-unloaded"); },
					commands: {
						atomicCmd: () => "v2"
					},
					commandLineHandler: {
						init: function() { console.log("atomic-repl-v2-init"); },
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("v2:" + inp);
						},
						dispose: function() { console.log("atomic-repl-v2-dispose"); }
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.output.reset()
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(modDir, Path.of("index.js"), ENTRY_DELETE),
					watchEvent(modDir, Path.of("index.js"), ENTRY_CREATE),
				)
			)

			assertTrue("Module must remain loaded after atomic save", h.moduleManager.doesFileBelongToModule(modDir))
			assertEquals(
				"Active tab must remain attached to module REPL after atomic save",
				replName,
				h.replManager.getCurrentRepl(h.ctx).name,
			)
			assertEquals(
				"Atomic save batch should reload module exactly once",
				1,
				h.output.texts.count { it == "atomic-v2-loaded" },
			)
			assertEquals("v2", h.cmdManager.get("atomicCmd")!!.run(h.ctx, emptyArray()))

			h.output.reset()
			h.cls.handler.handleExecution("ping", h.cls, h.ctx)
			assertTrue("Active REPL should execute updated v2 handler", h.output.texts.contains("v2:ping"))
		}
	}

	@Test
	fun liveWatcherDetectsRuntimeModuleCreationAndDeletion() {
		withHarness { h ->
			h.jsFilesManager.init()

			// Give RecursiveWatcher a brief moment to register initial watch on scriptsDir
			Thread.sleep(150)

			val liveModDir = Files.createDirectories(h.scriptsDir.resolve("livemod"))
			val indexJs = liveModDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					commands: {
						liveCmd: () => "live-ok"
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			waitUntil(5000) { h.cmdManager.get("liveCmd") != null }
			assertNull("Live-created module index.js must not register standalone 'index'", h.cmdManager.get("index"))
			assertTrue(h.moduleManager.doesFileBelongToModule(liveModDir))
			assertEquals("live-ok", h.cmdManager.get("liveCmd")!!.run(h.ctx, emptyArray()))

			Files.delete(indexJs)
			Files.delete(liveModDir)

			waitUntil(5000) { h.cmdManager.get("liveCmd") == null && !h.moduleManager.doesFileBelongToModule(liveModDir) }
			assertNull(h.cmdManager.get("liveCmd"))
			assertFalse(h.moduleManager.doesFileBelongToModule(liveModDir))
		}
	}

	@Test
	fun modulesWithHyphensSpacesAndSpecialScriptsDirLoadRunReplReloadAndUnloadCleanly() {
		withHarness(scriptsFolderName = "user's scripts") { h ->
			for (folderName in listOf("my-mod", "my mod")) {
				val modDir = Files.createDirectories(h.scriptsDir.resolve(folderName))
				val cmdName = if (folderName == "my-mod") "my-cmd" else "spaced-cmd"
				val replName = "user's scripts/$folderName"

				Files.writeString(
					modDir.resolve("index.js"),
					"""
					const cmdFn = (args) => "ran:" + "$folderName:" + args.join(",");
					cmdFn._completeArgument = (arg) => ["opt-a", "opt-b"].filter(x => x.startsWith(arg));
					module.exports = {
						onload: function() {
							this.Storage.set("loaded", "$folderName");
							console.log("loaded:$folderName");
						},
						onunload: function() {
							console.log("unloaded:$folderName");
						},
						commands: {
							"$cmdName": cmdFn
						},
						commandLineHandler: {
							init: function() {
								console.log("repl-init:$folderName");
							},
							handleCompletion: function(inp) {
								this.utils.setInput(inp + ":done");
							},
							handleExecution: function(inp, utils, context) {
								context.output.addTextEntry("repl-exec:$folderName:" + inp);
							},
							dispose: function() {
								console.log("repl-dispose:$folderName");
							}
						}
					};
					""".trimIndent(),
					StandardCharsets.UTF_8,
				)

				h.output.reset()
				h.moduleManager.receiveModulePath(modDir)

				assertTrue("Module onload should run for '$folderName'", h.output.texts.contains("loaded:$folderName"))
				assertTrue("Expected no output errors, got: ${h.output.errors}", h.output.errors.isEmpty())

				val cmd = h.cmdManager.get(cmdName)
				assertNotNull("Command '$cmdName' should be registered", cmd)
				assertEquals("ran:$folderName:x,y", cmd!!.run(h.ctx, arrayOf("x", "y")))
				assertArrayEquals(arrayOf("opt-a", "opt-b"), cmd.completeArgument(h.ctx, "opt-"))

				// Execute via CommandLineHandler (verifies hyphenated command invocation too)
				h.output.reset()
				h.cls.handler.handleExecution("$cmdName one two", h.cls, h.ctx)
				assertTrue("Expected command output, got: ${h.output.texts}", h.output.texts.contains("ran:$folderName:one,two"))
				assertTrue(h.output.errors.isEmpty())

				// Activate and exercise custom module REPL
				assertNotNull("Module REPL '$replName' should be registered", h.replManager.getDynamicRepl(replName))
				h.output.reset()
				h.replManager.setRepl(h.ctx, replName)
				assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)
				assertTrue("REPL init should run", h.output.texts.contains("repl-init:$folderName"))
				assertTrue("REPL init should not error, got: ${h.output.errors}", h.output.errors.isEmpty())

				h.cls.handler.handleExecution("hello", h.cls, h.ctx)
				assertTrue(h.output.texts.contains("repl-exec:$folderName:hello"))

				h.input.text = "abc"
				h.cls.handler.handleCompletion()
				assertEquals("abc:done", h.input.text)

				// Reload while REPL is active -> onunload, onload, and fresh REPL re-init
				h.output.reset()
				h.moduleManager.receiveModulePath(modDir)
				assertTrue("Reload should run onunload", h.output.texts.contains("unloaded:$folderName"))
				assertTrue("Reload should run onload", h.output.texts.contains("loaded:$folderName"))
				assertTrue("Reload should re-init active REPL", h.output.texts.contains("repl-init:$folderName"))
				assertTrue("Reload should produce no errors, got: ${h.output.errors}", h.output.errors.isEmpty())

				// Unload / delete -> REPL dispose, reset to default handler, module onunload, unbind global
				h.output.reset()
				h.moduleManager.receiveModuleDeleted(modDir)
				assertTrue("Delete should dispose active REPL", h.output.texts.contains("repl-dispose:$folderName"))
				assertTrue("Delete should run onunload", h.output.texts.contains("unloaded:$folderName"))
				assertTrue(h.replManager.getCurrentRepl(h.ctx) is CommandLineHandler)
				assertNull(h.cmdManager.get(cmdName))
				assertNull(h.replManager.getDynamicRepl(replName))
				assertNull(h.ctx.jsEnv.getObject(folderName))
			}
		}
	}

	@Test
	fun failingModuleDoesNotRegisterBogusCommandsOrRepl() {
		withHarness { h ->
			// 1) Module with JS syntax/runtime error on load
			val brokenDir = Files.createDirectories(h.scriptsDir.resolve("broken-mod"))
			Files.writeString(
				brokenDir.resolve("index.js"),
				"""
				throw new Error("boom during module load");
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			h.moduleManager.receiveModulePath(brokenDir)
			assertNull("Failed module must not register a REPL", h.replManager.getDynamicRepl("scripts/broken-mod"))

			// 2) Module whose commands and commandLineHandler getters throw errors
			val throwingGettersDir = Files.createDirectories(h.scriptsDir.resolve("getter-err-mod"))
			Files.writeString(
				throwingGettersDir.resolve("index.js"),
				"""
				module.exports = {
					get commands() { throw new Error("commands getter failed"); },
					get commandLineHandler() { throw new Error("repl getter failed"); }
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			val commandCountBefore = h.cmdManager.commandCount
			h.moduleManager.receiveModulePath(throwingGettersDir)
			assertEquals("Throwing commands getter must register no commands", commandCountBefore, h.cmdManager.commandCount)
			assertNull(
				"Throwing commandLineHandler getter must not register a bogus REPL",
				h.replManager.getDynamicRepl("scripts/getter-err-mod"),
			)
		}
	}

	@Test
	fun disposedManagersIgnoreQueuedWatchEventsAndModuleOperations() {
		withHarness { h ->
			val existingModDir = Files.createDirectories(h.scriptsDir.resolve("keepmod"))
			val existingModIndex = existingModDir.resolve("index.js")
			Files.writeString(
				existingModIndex,
				"""
				module.exports = {
					commands: { keepCmd: () => "keep" },
					commandLineHandler: { handleExecution: function() {} }
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			val existingScript = h.scriptsDir.resolve("keepscript.js")
			Files.writeString(existingScript, "return 'keep-script';", StandardCharsets.UTF_8)

			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(existingModDir, Path.of("index.js"), ENTRY_CREATE),
					watchEvent(h.scriptsDir, Path.of("keepscript.js"), ENTRY_CREATE),
				)
			)
			assertNotNull(h.cmdManager.get("keepCmd"))
			assertNotNull(h.cmdManager.get("keepscript"))
			assertNotNull(h.replManager.getDynamicRepl("scripts/keepmod"))

			// Dispose both managers (closing ModuleManager.tmpJsEnv)
			h.jsFilesManager.dispose()
			h.moduleManager.dispose()

			// Prepare filesystem changes that would normally create/delete modules and scripts
			val postDisposeModDir = Files.createDirectories(h.scriptsDir.resolve("ghostmod"))
			val postDisposeModIndex = postDisposeModDir.resolve("index.js")
			Files.writeString(
				postDisposeModIndex,
				"""
				module.exports = {
					commands: { ghostCmd: () => "ghost" },
					commandLineHandler: { handleExecution: function() {} }
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			val postDisposeScript = h.scriptsDir.resolve("ghostscript.js")
			Files.writeString(postDisposeScript, "return 'ghost';", StandardCharsets.UTF_8)
			Files.delete(existingModIndex)
			Files.delete(existingScript)

			// Late queued FX watch batch and direct ModuleManager calls must all be ignored cleanly
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(postDisposeModDir, Path.of("index.js"), ENTRY_CREATE),
					watchEvent(h.scriptsDir, Path.of("ghostscript.js"), ENTRY_CREATE),
					watchEvent(existingModDir, Path.of("index.js"), ENTRY_DELETE),
					watchEvent(h.scriptsDir, Path.of("keepscript.js"), ENTRY_DELETE),
				)
			)
			h.moduleManager.receiveModulePath(postDisposeModDir)
			assertFalse(
				"Disposed ModuleManager.handleWatchEvent should ignore events",
				h.moduleManager.handleWatchEvent(postDisposeModIndex, ENTRY_CREATE, true, HashSet()),
			)
			h.moduleManager.receiveModuleDeleted(existingModDir)

			assertFalse("Disposed ModuleManager must not load new modules", h.moduleManager.doesFileBelongToModule(postDisposeModDir))
			assertNull("Disposed managers must not register new module commands", h.cmdManager.get("ghostCmd"))
			assertNull("Disposed managers must not register new standalone scripts", h.cmdManager.get("ghostscript"))
			assertNull("Disposed managers must not register new module REPLs", h.replManager.getDynamicRepl("scripts/ghostmod"))

			assertTrue("Disposed ModuleManager must not mutate existing loadedModules", h.moduleManager.doesFileBelongToModule(existingModDir))
			assertNotNull("Disposed managers must not mutate existing module commands", h.cmdManager.get("keepCmd"))
			assertNotNull("Disposed managers must not mutate existing standalone scripts", h.cmdManager.get("keepscript"))
			assertNotNull("Disposed managers must not mutate existing REPLs", h.replManager.getDynamicRepl("scripts/keepmod"))
		}
	}

	@Test
	fun moduleReplRendersScriptAssertErrorsAndPropagatesJvmErrors() {
		withHarness { h ->
			// 1) ScriptAssertError thrown in init, handleCompletion, handleExecution, and dispose renders to output
			val assertModDir = Files.createDirectories(h.scriptsDir.resolve("assertrepl"))
			Files.writeString(
				assertModDir.resolve("index.js"),
				"""
				module.exports = {
					commandLineHandler: {
						init: function() { assertInfo(false, "repl-init-info"); },
						handleCompletion: function() { assert(false, "repl-complete-err"); },
						handleExecution: function() { assert(false, "repl-exec-err"); },
						dispose: function() { assertInfo(false, "repl-dispose-info"); }
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			h.moduleManager.receiveModulePath(assertModDir)
			val assertReplName = "scripts/assertrepl"

			h.output.reset()
			h.replManager.setRepl(h.ctx, assertReplName)
			assertTrue("init ScriptAssertError(info) should render to texts", h.output.texts.contains("repl-init-info"))

			h.output.reset()
			h.input.text = "tab"
			h.cls.handler.handleCompletion()
			assertEquals(listOf("repl-complete-err"), h.output.errors)

			h.output.reset()
			h.cls.handler.handleExecution("run", h.cls, h.ctx)
			assertEquals(listOf("repl-exec-err"), h.output.errors)

			h.output.reset()
			h.replManager.resetRepl(h.ctx)
			assertTrue("dispose ScriptAssertError(info) should render to texts", h.output.texts.contains("repl-dispose-info"))

			// 2) Fatal JVM Error (e.g., AssertionError from host callback) propagates out of ModuleRepl instead of being swallowed
			val bomb = Runnable { throw AssertionError("fatal-host-error") }
			h.ctx.jsEnv.bindObject("fatalBomb", bomb)

			val errorModDir = Files.createDirectories(h.scriptsDir.resolve("errorrepl"))
			Files.writeString(
				errorModDir.resolve("index.js"),
				"""
				let mode = "none";
				module.exports = {
					commands: {
						setBombMode: (args) => { mode = args[0] || "none"; }
					},
					commandLineHandler: {
						init: function() { if (mode === "init") fatalBomb.run(); },
						handleCompletion: function() { if (mode === "complete") fatalBomb.run(); },
						handleExecution: function() { if (mode === "exec") fatalBomb.run(); },
						dispose: function() { if (mode === "dispose") fatalBomb.run(); }
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			h.moduleManager.receiveModulePath(errorModDir)
			val errorReplName = "scripts/errorrepl"
			val setBombMode = h.cmdManager.get("setBombMode")!!

			// init propagates AssertionError
			setBombMode.run(h.ctx, arrayOf("init"))
			try {
				h.replManager.setRepl(h.ctx, errorReplName)
				fail("Expected AssertionError to propagate from ModuleRepl.init")
			} catch (err: AssertionError) {
				assertEquals("fatal-host-error", err.message)
			}

			// Activate cleanly, then verify handleCompletion, handleExecution, and dispose propagate AssertionError
			setBombMode.run(h.ctx, arrayOf("none"))
			h.replManager.setRepl(h.ctx, errorReplName)

			setBombMode.run(h.ctx, arrayOf("complete"))
			try {
				h.cls.handler.handleCompletion()
				fail("Expected AssertionError to propagate from ModuleRepl.handleCompletion")
			} catch (err: AssertionError) {
				assertEquals("fatal-host-error", err.message)
			}

			setBombMode.run(h.ctx, arrayOf("exec"))
			try {
				h.cls.handler.handleExecution("boom", h.cls, h.ctx)
				fail("Expected AssertionError to propagate from ModuleRepl.handleExecution")
			} catch (err: AssertionError) {
				assertEquals("fatal-host-error", err.message)
			}

			setBombMode.run(h.ctx, arrayOf("dispose"))
			try {
				h.replManager.resetRepl(h.ctx)
				fail("Expected AssertionError to propagate from ModuleRepl.dispose")
			} catch (err: AssertionError) {
				assertEquals("fatal-host-error", err.message)
			}
			// Clean up mode before harness teardown
			setBombMode.run(h.ctx, arrayOf("none"))
		}
	}

	@Test
	fun hotReloadingActiveModuleReplDisposesOldBeforeUnloadingAndDoesNotDisposeNew() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("replreload"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() { console.log("v1-loaded"); },
					onunload: function() { console.log("v1-unloaded"); },
					commandLineHandler: {
						init: function() { console.log("v1-repl-init"); },
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("v1:" + inp);
						},
						dispose: function() {
							// Accessing this.context ensures dispose() runs on an initialized v1 handler
							this.context.output.addTextEntry("v1-repl-dispose");
						}
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.moduleManager.receiveModulePath(modDir)
			val replName = "scripts/replreload"
			h.replManager.setRepl(h.ctx, replName)
			assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)

			// 1) Reload to v2 (still has commandLineHandler):
			// Must execute v1-repl-dispose -> v1-unloaded -> v2-loaded -> v2-repl-init,
			// and MUST NOT invoke v2-repl-dispose prematurely.
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() { console.log("v2-loaded"); },
					onunload: function() { console.log("v2-unloaded"); },
					commandLineHandler: {
						init: function() { console.log("v2-repl-init"); },
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("v2:" + inp);
						},
						dispose: function() {
							this.context.output.addTextEntry("v2-repl-dispose");
						}
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.output.reset()
			h.moduleManager.receiveModulePath(modDir)

			assertEquals(
				"Reload must dispose v1 REPL, unload v1, load v2, then init v2 REPL without calling v2 dispose",
				listOf("v1-repl-dispose", "v1-unloaded", "v2-loaded", "v2-repl-init"),
				h.output.texts,
			)
			assertTrue("Reload must not produce any errors, got: ${h.output.errors}", h.output.errors.isEmpty())
			assertFalse("v2 REPL dispose must not run during reload", h.output.texts.contains("v2-repl-dispose"))
			assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)

			// 2) Reload to v3 that drops commandLineHandler completely:
			// Must dispose v2 REPL, unload v2, load v3, remove REPL registration, and leave tab on default CommandLineHandler.
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() { console.log("v3-loaded"); }
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.output.reset()
			h.moduleManager.receiveModulePath(modDir)

			assertEquals(
				listOf("v2-repl-dispose", "v2-unloaded", "v3-loaded"),
				h.output.texts,
			)
			assertTrue("Dropping REPL on reload must not produce errors, got: ${h.output.errors}", h.output.errors.isEmpty())
			assertNull("Dropped REPL must be unregistered from ReplManager", h.replManager.getDynamicRepl(replName))
			assertTrue(
				"Active tab must be reset to default CommandLineHandler when reloaded module drops REPL",
				h.replManager.getCurrentRepl(h.ctx) is CommandLineHandler,
			)
		}
	}

	@Test
	fun hotReloadEvictsCachedSubmoduleEvenAfterFailedInitialLoad() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("cachemod"))
			val helperJs = modDir.resolve("helper.js")
			val indexJs = modDir.resolve("index.js")

			// Initial helper returns a broken flag so index.js throws AFTER caching cachemod/helper.js
			Files.writeString(
				helperJs,
				"""
				module.exports = { broken: true, label: "broken-v1" };
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			Files.writeString(
				indexJs,
				"""
				const helper = require("cachemod/helper");
				if (helper.broken) {
					throw new Error("helper is broken");
				}
				module.exports = {
					commands: {
						cacheCmd: () => helper.label
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			// 1) Initial load fails before globalThis["cachemod"] is bound, leaving helper.js in require.cache
			h.moduleManager.receiveModulePath(modDir)
			assertNull("Failed module load must not bind globalThis['cachemod']", h.ctx.jsEnv.getObject("cachemod"))
			assertNull("Failed module load must not register cacheCmd", h.cmdManager.get("cacheCmd"))

			// 2) Fix helper.js and trigger hot-reload via ENTRY_MODIFY on helper.js
			Files.writeString(
				helperJs,
				"""
				module.exports = { broken: false, label: "fixed-v2" };
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)
			h.jsFilesManager.handleWatchEvents(
				events(
					watchEvent(modDir, Path.of("helper.js"), ENTRY_MODIFY),
				)
			)

			val cmd = h.cmdManager.get("cacheCmd")
			assertNotNull("Fixing helper.js and hot-reloading must evict stale require.cache and load module", cmd)
			assertEquals("fixed-v2", cmd!!.run(h.ctx, emptyArray()))
		}
	}

	@Test
	fun concurrentModuleAndReplHotReloadAvoidsTransientUnboundModuleBasicHandlerFallbackAndExitedReplReattach() {
		withHarness { h ->
			val modDir = Files.createDirectories(h.scriptsDir.resolve("atomicreload"))
			val indexJs = modDir.resolve("index.js")
			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() {
						if (typeof __onReloadHook !== 'undefined' && __onReloadHook) __onReloadHook.run();
					},
					commands: {
						pingMod: () => "v1"
					},
					commandLineHandler: {
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("repl-v1:" + inp);
						},
						dispose: function() {
							if (typeof __onReplDispose !== 'undefined' && __onReplDispose) __onReplDispose.run();
						}
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			h.moduleManager.receiveModulePath(modDir)
			val replName = "scripts/atomicreload"
			h.replManager.setRepl(h.ctx, replName)
			assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)

			// 1) Reload while TabExec executes commands AND another thread probes globalThis["atomicreload"] + handler:
			//    - globalThis["atomicreload"] must NEVER be observed as undefined/null between unload & load
			//    - handler must NEVER transiently fall back to CommandLineHandler
			//    - queued command submitted during reload must run in the REPL (NOT evaluated as unscoped JS!)
			val unloadHookEntered = CountDownLatch(1)
			val releaseReload = CountDownLatch(1)
			val disposeCalls = AtomicInteger(0)

			h.ctx.jsEnv.bindObject("__onReplDispose", Runnable { disposeCalls.incrementAndGet() })
			h.ctx.jsEnv.bindObject(
				"__onReloadHook",
				Runnable {
					unloadHookEntered.countDown()
					releaseReload.await(10, TimeUnit.SECONDS)
				},
			)

			Files.writeString(
				indexJs,
				"""
				module.exports = {
					onload: function() {
						if (typeof __onReloadHook !== 'undefined' && __onReloadHook) __onReloadHook.run();
					},
					commands: {
						pingMod: () => "v2"
					},
					commandLineHandler: {
						handleExecution: function(inp, utils, context) {
							context.output.addTextEntry("repl-v2:" + inp);
						},
						dispose: function() {
							if (typeof __onReplDispose !== 'undefined' && __onReplDispose) __onReplDispose.run();
						}
					}
				};
				""".trimIndent(),
				StandardCharsets.UTF_8,
			)

			val reloadThread1 = Thread({ h.moduleManager.receiveModulePath(modDir) }, "Test-Reload-1")
			reloadThread1.start()
			assertTrue("Reload should enter onload while holding contextLock", unloadHookEntered.await(5, TimeUnit.SECONDS))

			// While reload holds contextLock mid-reload, handler must STILL be the module REPL (not CommandLineHandler!)
			assertEquals(
				"Handler must not transiently switch to CommandLineHandler during REPL hot-reload",
				replName,
				h.replManager.getCurrentRepl(h.ctx).name,
			)

			// Queue a command via ENTER that would fail with SyntaxError if misrouted to CommandLineHandler!
			h.output.reset()
			h.input.setLine("not valid js ???")
			h.cls.handle(KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false))

			// Concurrently probe globalThis["atomicreload"] from another thread — waits on contextLock and never sees null
			val sawNullModule = AtomicBoolean(false)
			val probeThread = Thread({
				if (h.ctx.jsEnv.getObject("atomicreload") == null) {
					sawNullModule.set(true)
				}
			}, "Test-ModuleProbe")
			probeThread.start()

			releaseReload.countDown()
			reloadThread1.join(5_000)
			probeThread.join(5_000)

			waitUntil(5_000) { h.output.texts.contains("repl-v2:not valid js ???") }
			assertFalse("globalThis['atomicreload'] must never be observed unbound during hot-reload", sawNullModule.get())
			assertTrue("Queued command must not be misrouted to basic CommandLineHandler, errors: ${h.output.errors}", h.output.errors.isEmpty())
			assertEquals("Old REPL dispose() must be invoked exactly once (no double-dispose)", 1, disposeCalls.get())
			assertEquals(replName, h.replManager.getCurrentRepl(h.ctx).name)

			// 2) If the user exits the REPL (resetRepl) concurrently during hot-reload, reload must NOT re-attach it!
			val reload2Entered = CountDownLatch(1)
			val releaseReload2 = CountDownLatch(1)
			disposeCalls.set(0)
			h.ctx.jsEnv.bindObject(
				"__onReloadHook",
				Runnable {
					reload2Entered.countDown()
					releaseReload2.await(10, TimeUnit.SECONDS)
				},
			)

			val reloadThread2 = Thread({ h.moduleManager.receiveModulePath(modDir) }, "Test-Reload-2")
			reloadThread2.start()
			assertTrue(reload2Entered.await(5, TimeUnit.SECONDS))

			// User exits REPL while reloadThread2 is mid-reload
			h.replManager.resetRepl(h.ctx)
			assertTrue(h.replManager.getCurrentRepl(h.ctx) is CommandLineHandler)

			releaseReload2.countDown()
			reloadThread2.join(5_000)

			assertTrue(
				"Reload must not re-attach a REPL that the user already exited during reload",
				h.replManager.getCurrentRepl(h.ctx) is CommandLineHandler,
			)
			assertEquals("Racing resetRepl + reload must not double-dispose old ModuleRepl", 1, disposeCalls.get())
		}
	}

	private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
		val deadline = System.currentTimeMillis() + timeoutMs
		while (System.currentTimeMillis() < deadline) {
			if (condition()) {
				return
			}
			Thread.sleep(50)
		}
		assertTrue("Timed out waiting for condition after ${timeoutMs}ms", condition())
	}

	private fun events(vararg items: RecursiveWatcher.FileChangeEvent): LinkedList<RecursiveWatcher.FileChangeEvent> =
		LinkedList(items.asList())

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

	private fun withHarness(scriptsFolderName: String = "scripts", block: (Harness) -> Unit) {
		val dbFile = tempFolder.newFile()
		val db = Database()
		db.load(dbFile.absolutePath)

		val scriptsDir = tempFolder.newFolder(scriptsFolderName).toPath()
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

		val harness = Harness(
			scriptsDir = scriptsDir,
			output = output,
			input = input,
			ctx = ctx,
			cls = cls,
			cmdManager = cmdManager,
			replManager = replManager,
			moduleManager = moduleManager,
			jsFilesManager = jsFilesManager,
		)

		try {
			block(harness)
		} finally {
			jsFilesManager.dispose()
			moduleManager.dispose()
			cls.dispose()
			ctx.dispose()
		}
	}

	private class Harness(
		val scriptsDir: Path,
		val output: RecordingConsoleOutput,
		val input: StubPromptInput,
		val ctx: ConsoleContext,
		val cls: CommandLineService,
		val cmdManager: CommandManager,
		val replManager: ReplManager,
		val moduleManager: ModuleManager,
		val jsFilesManager: JsFilesManager,
	)
}
