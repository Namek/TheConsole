package net.namekdev.theconsole.state

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.api.ICommand
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.repl.api.IReplInstantiator
import net.namekdev.theconsole.scripts.execution.JavaScriptEnvironment
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class ConcurrencySafetyTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun concurrentCommandAndAliasManagerReadsAndWritesStayConsistent() {
		val dbFile = tempFolder.newFile("concurrent-cmd.db")
		val db = Database()
		db.load(dbFile.absolutePath)
		val manager = CommandManager(db)
		val dummyCmd = mock(ICommand::class.java)

		val pool = Executors.newFixedThreadPool(4)
		val startLatch = CountDownLatch(1)
		try {
			val tasks = listOf(
				Callable {
					startLatch.await()
					for (i in 0 until 400) {
						val name = "cmd_${i % 40}"
						manager.put(name, dummyCmd)
						manager.aliases.put("al_${i % 40}", name)
						if (i % 3 == 0) {
							manager.remove("cmd_${(i + 7) % 40}")
							manager.aliases.remove("al_${(i + 7) % 40}")
						}
					}
				},
				Callable {
					startLatch.await()
					for (i in 0 until 400) {
						val names = manager.allScriptNames
						for (n in names) {
							manager.get(n)
						}
						val matches = ArrayList<String>()
						manager.findCommandNamesStartingWith("cmd_", matches)
						assertTrue(matches.all { it.startsWith("cmd_") })
					}
				},
				Callable {
					startLatch.await()
					for (i in 0 until 400) {
						val aliasNames = manager.aliases.allAliasNames
						for (a in aliasNames) {
							manager.aliases.get(a)
						}
						val matches = ArrayList<String>()
						manager.aliases.findAliasesStartingWith("al_", matches)
						assertTrue(matches.all { it.startsWith("al_") })
					}
				},
			)

			val futures = tasks.map { pool.submit(it) }
			startLatch.countDown()
			futures.forEach { it.get(15, TimeUnit.SECONDS) }

			// Resulting snapshots must remain sorted
			val finalCommands = manager.allScriptNames
			assertEquals(finalCommands.sorted(), finalCommands)
		} finally {
			pool.shutdownNow()
		}
	}

	@Test
	fun concurrentReplManagerMutationsAndLookupsAvoidToctouAndCme() {
		val dbFile = tempFolder.newFile("concurrent-repl.db")
		val db = Database()
		db.load(dbFile.absolutePath)
		val replManager = ReplManager()
		val cmdManager = CommandManager(db)
		val output = RecordingConsoleOutput()
		val input = StubPromptInput()
		val ctx = ConsoleContext(mock(IWindowController::class.java), input, output)
		val cls = CommandLineService(ctx, cmdManager)
		ctx.commandLineService = cls

		val pool = Executors.newFixedThreadPool(3)
		val startLatch = CountDownLatch(1)
		try {
			val dummyHandler = object : ICommandLineHandler {
				override fun init(context: IConsoleContext, utils: ICommandLineUtils) {}
				override val name: String = "dummy"
				override fun handleCompletion() {}
				override fun handleExecution(input: String, utils: ICommandLineUtils, context: IConsoleContext): Boolean = true
				override fun dispose() {}
			}

			val futures = listOf(
				pool.submit(Callable {
					startLatch.await()
					for (i in 0 until 300) {
						val replName = "scripts/mod_${i % 15}"
						replManager.putDynamicRepl(object : IReplInstantiator {
							override val name: String = replName
							override fun instantiate(context: IConsoleContext): ICommandLineHandler = dummyHandler
						})
						if (i % 2 == 0) {
							replManager.removeDynamicRepl(replName)
						}
					}
				}),
				pool.submit(Callable {
					startLatch.await()
					for (i in 0 until 300) {
						val names = replManager.listAvailableReplNames()
						assertTrue(names.isNotEmpty())
						replManager.setRepl(ctx, "scripts/mod_${i % 15}")
					}
				}),
			)

			startLatch.countDown()
			futures.forEach { it.get(15, TimeUnit.SECONDS) }
		} finally {
			pool.shutdownNow()
			cls.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun concurrentWithTempArgsIsAtomicUnderContextLock() {
		JavaScriptEnvironment().use { jsEnv ->
			val pool = Executors.newFixedThreadPool(4)
			val startLatch = CountDownLatch(1)
			try {
				val futures = (0 until 4).map { workerId ->
					pool.submit(Callable {
						startLatch.await()
						for (iter in 0 until 80) {
							val expectedArg = "w$workerId-i$iter"
							val expectedCtx = "ctx-$workerId-$iter"
							val actual = jsEnv.withTempArgs(args = arrayOf(expectedArg), context = expectedCtx) {
								eval("TemporaryArgs.args[0] + '|' + TemporaryArgs.context")
							}
							assertEquals("$expectedArg|$expectedCtx", actual)
						}
					})
				}

				startLatch.countDown()
				futures.forEach { it.get(20, TimeUnit.SECONDS) }

				assertNull(jsEnv.tempArgs.args)
				assertNull(jsEnv.tempArgs.context)
			} finally {
				pool.shutdownNow()
			}
		}
	}
}
