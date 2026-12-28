package net.namekdev.theconsole.scripts.execution

import com.eclipsesource.json.Json
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiConsumer
import net.namekdev.theconsole.commands.CommandLineService
import net.namekdev.theconsole.commands.CommandManager
import net.namekdev.theconsole.commands.internal.ScriptCommand
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.repl.ReplManager
import net.namekdev.theconsole.scripts.ScriptContext
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextProvider
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IWindowController
import org.graalvm.polyglot.Source
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class JavaScriptEnvironmentTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun supportsModernEcmascriptFeatures() {
		JavaScriptEnvironment().use { env ->
			val result = env.eval(
				"""
				const nums = [1, 2, 3, 4];
				const doubled = nums.map(n => n * 2);
				const obj = { nested: { label: `sum=${'$'}{doubled.reduce((a, b) => a + b, 0)}` } };
				obj?.nested?.label ?? 'missing';
				""".trimIndent()
			)
			assertEquals("sum=20", result)
		}
	}

	@Test
	fun evalInScopeHandlesTrailingLineCommentWithoutNewline() {
		JavaScriptEnvironment().use { env ->
			assertEquals(42, env.evalInScope("return 42; // trailing comment"))
			assertEquals("ok", env.evalInScope("// leading comment\nreturn 'ok'; // trailing comment"))
		}
	}

	@Test
	fun supportsLegacyNashornCompatAndJavaInterop() {
		JavaScriptEnvironment().use { env ->
			val now = env.eval("System.currentTimeMillis()")
			assertTrue("Expected numeric timestamp", now is Number)
			assertTrue((now as Number).toLong() > 0)

			val legacyStatic = env.eval("JavaClass('java.lang.Math').static.max(7, 42)")
			assertEquals(42, legacyStatic)

			env.bindObject("rawArr", arrayOf("alpha", "beta"))
			val joined = env.eval("Java.from(rawArr).join(',')")
			assertEquals("alpha,beta", joined)
		}
	}

	@Test
	fun convertsJsArraysToStringArrayPreservingIndices() {
		JavaScriptEnvironment().use { env ->
			val ret = env.eval("['first', 'second', 'third']")
			val arr = JavaScriptEnvironment.toStringArray(ret)
			assertArrayEquals(arrayOf("first", "second", "third"), arr)
		}
	}

	@Test
	fun dropsNullElementsConsistentlyAcrossAllToStringArrayInputs() {
		JavaScriptEnvironment().use { env ->
			assertArrayEquals(emptyArray<String>(), JavaScriptEnvironment.toStringArray(env.eval("[null]")))
			assertArrayEquals(emptyArray<String>(), JavaScriptEnvironment.toStringArray(env.eval("[null, undefined]")))
			assertArrayEquals(
				arrayOf("first", "third"),
				JavaScriptEnvironment.toStringArray(env.eval("['first', null, 'third']")),
			)
			assertArrayEquals(
				arrayOf("foo"),
				JavaScriptEnvironment.toStringArray(env.eval("Java.to(['foo', null], 'java.lang.String[]')")),
			)
			assertArrayEquals(
				emptyArray<String>(),
				JavaScriptEnvironment.toStringArray(env.eval("Java.to([null], 'java.lang.String[]')")),
			)
			assertArrayEquals(
				arrayOf("a", "b"),
				JavaScriptEnvironment.toStringArray(listOf("a", null, "b")),
			)
			assertArrayEquals(
				arrayOf("x", "y"),
				JavaScriptEnvironment.toStringArray(arrayOf("x", null, "y")),
			)
		}
	}

	@Test
	fun unwrapsScriptAssertErrorFromHostCalls() {
		JavaScriptEnvironment().use { env ->
			env.bindObject("assert", BiConsumer<Boolean, String> { cond, msg ->
				if (!cond) {
					throw ScriptAssertError(msg, true)
				}
			})

			try {
				env.eval("assert(false, 'boom')")
				fail("Expected ScriptAssertError to propagate")
			} catch (err: ScriptAssertError) {
				assertEquals("boom", err.text)
				assertTrue(err.isError)
			}
		}
	}

	@Test
	fun utilsArgsToStringAcceptsJsArrays() {
		JavaScriptEnvironment().use { env ->
			val utils = JsUtilsProvider(mock(ConsoleContext::class.java))
			env.bindObject("Utils", utils)

			val result = env.eval("Utils.argsToString(['cmd', 'arg with space', 'plain'])")
			assertEquals("""cmd "arg with space" plain""", result)
		}
	}

	@Test
	fun requireJsLoadsAndCachesModules() {
		JavaScriptEnvironment().use { env ->
			val scriptsDir = tempFolder.newFolder("scripts").toPath()
			val modDir = Files.createDirectory(scriptsDir.resolve("demo"))
			Files.writeString(
				modDir.resolve("index.js"),
				"exports.greeting = (name) => `hello \${name}`; exports.commands = { hi: () => 'ok' };",
				StandardCharsets.UTF_8,
			)

			val requireJsSource = ModuleManager::class.java.getResourceAsStream("require.js")!!.use { stream ->
				String(stream.readAllBytes(), StandardCharsets.UTF_8)
			}
			val normalizedDir = scriptsDir.toAbsolutePath().toString().replace('\\', '/')
			env.eval("""$requireJsSource.localDir = "$normalizedDir"""")

			val greeting = env.eval(
				"""
				var demo = require("demo/index.js");
				demo.greeting("GraalJS");
				""".trimIndent()
			)
			assertEquals("hello GraalJS", greeting)

			val keys = JavaScriptEnvironment.toStringArray(env.eval("Object.keys(demo.commands)"))
			assertArrayEquals(arrayOf("hi"), keys)
		}
	}

	@Test
	fun initRequireJsPreservesQuotesAndSpecialCharactersInLocalDir() {
		JavaScriptEnvironment().use { env ->
			val trickyDir = """/tmp/user's "quoted" scripts\dir"""
			val ret = ModuleManager.initRequireJs(env, trickyDir)
			assertNull("initRequireJs should not return an error, got: $ret", ret)
			assertEquals(trickyDir, env.eval("require.settings.localDir"))
		}
	}

	@Test
	fun executeFunctionLazilyCachesCompiledFunctionsPerContext() {
		val source = Source.newBuilder(
			"js",
			"""
			(function() {
				globalThis.__factoryEvalCount = (globalThis.__factoryEvalCount || 0) + 1;
				return function(prefix, value) {
					return prefix + ":" + value;
				};
			})()
			""".trimIndent(),
			"test-cached-fn.js",
		).buildLiteral()

		val env = JavaScriptEnvironment()
		try {
			assertNull("Function source must not be evaluated before first use", env.getObject("__factoryEvalCount"))
			assertEquals("a:1", env.executeFunction(source, "a", 1))
			assertEquals("b:2", env.executeFunction(source, "b", 2))
			assertEquals("Factory source should only be evaluated once per context", 1, env.getObject("__factoryEvalCount"))
		} finally {
			env.close()
		}

		assertNull("executeFunction on closed environment should safely return null", env.executeFunction(source, "c", 3))
	}

	@Test
	fun contextsAreIsolatedBetweenInstances() {
		JavaScriptEnvironment().use { env1 ->
			JavaScriptEnvironment().use { env2 ->
				env1.eval("var secret = 123;")
				assertEquals(123, env1.eval("secret"))
				assertNull(env2.getObject("secret"))
			}
		}
	}

	@Test
	fun utilsAssertAndExecHandleNullAndUndefinedFromJs() {
		JavaScriptEnvironment().use { env ->
			val utils = JsUtilsProvider(mock(ConsoleContext::class.java))
			env.bindObject("Utils", utils)

			// Passing condition with null/undefined message must not throw NPE
			assertEquals("ok", env.eval("Utils.assertError(true, null); Utils.assertError(true, undefined); 'ok'"))
			assertEquals("ok", env.eval("Utils.assertInfo(true, null); Utils.assertInfo(true, undefined); 'ok'"))

			// Failing condition with null/undefined message must throw ScriptAssertError (not NPE)
			for (expr in listOf("Utils.assertError(false, null)", "Utils.assertError(false, undefined)")) {
				try {
					env.eval(expr)
					fail("Expected ScriptAssertError for $expr")
				} catch (err: ScriptAssertError) {
					assertEquals("", err.text)
					assertTrue(err.isError)
				}
			}

			for (expr in listOf("Utils.assertInfo(false, null)", "Utils.assertInfo(false, undefined)")) {
				try {
					env.eval(expr)
					fail("Expected ScriptAssertError for $expr")
				} catch (err: ScriptAssertError) {
					assertEquals("", err.text)
					assertFalse(err.isError)
				}
			}

			try {
				env.eval("Utils.assertInfo(null, 'missing')")
				fail("Expected ScriptAssertError for null condition")
			} catch (err: ScriptAssertError) {
				assertEquals("missing", err.text)
				assertFalse(err.isError)
			}

			// Utils.exec(null / undefined) must return -1 instead of throwing NPE
			assertEquals(-1, env.eval("Utils.exec(null)"))
			assertEquals(-1, env.eval("Utils.exec(undefined)"))

			// Empty quoted commands must return cleanly instead of throwing IndexOutOfBoundsException
			assertEquals(-1, utils.exec("\"\""))
			assertEquals(-1, utils.exec("''"))
			assertEquals(-1, env.eval("""Utils.exec('""')"""))
			assertEquals(-1, env.eval("""Utils.exec("''")"""))
			utils.execAsync("\"\"")
			utils.execAsync("''")
			assertEquals("ok", env.eval("""Utils.execAsync('""'); Utils.execAsync("''"); 'ok'"""))
		}
	}

	@Test
	fun storageHandlesNullAndUndefinedValuesFromJs() {
		val dbFile = tempFolder.newFile("null-storage.db")
		val db = Database()
		db.load(dbFile.absolutePath)
		val section = db.scriptsSection.getSection("demo", true)

		JavaScriptEnvironment().use { env ->
			env.bindObject("Storage", section)

			assertEquals("ok", env.eval("Storage.set('k1', 'v1'); Storage.set('k2', 'v2'); 'ok'"))
			assertEquals(true, env.eval("Storage.has('k1')"))
			assertEquals("v1", env.eval("Storage.get('k1')"))

			// Setting null or undefined clears the key cleanly without throwing NPE
			assertEquals("ok", env.eval("Storage.set('k1', null); Storage.set('k2', undefined); 'ok'"))
			assertEquals(false, env.eval("Storage.has('k1')"))
			assertNull(env.eval("Storage.get('k1')"))
			assertEquals("", env.eval("Storage.get('k1', true)"))
			assertEquals(false, env.eval("Storage.has('k2')"))
			assertNull(env.eval("Storage.get('k2')"))

			// Pre-existing JSON null values in storage must not throw UnsupportedOperationException
			section.root.set("legacyNull", Json.NULL)
			assertEquals(false, env.eval("Storage.has('legacyNull')"))
			assertNull(env.eval("Storage.get('legacyNull')"))
			assertEquals("", env.eval("Storage.get('legacyNull', true)"))

			section.save()
		}

		val reloaded = Database()
		reloaded.load(dbFile.absolutePath)
		val reloadedSection = reloaded.scriptsSection.getSection("demo", false)
		assertFalse(reloadedSection.has("k1"))
		assertFalse(reloadedSection.has("k2"))
		assertFalse(reloadedSection.has("legacyNull"))
		assertNull(reloadedSection.get("legacyNull"))
	}

	@Test
	fun executeFunctionToStringArrayConvertsSafelyAndRemainsValidAfterClose() {
		val arraySource = Source.newBuilder(
			"js",
			"""
			(function(mode) {
				if (mode === 'mixed') return ['alpha', null, undefined, 'beta', 42];
				if (mode === 'single') return 'only';
				if (mode === 'jarr') return Java.to(['x', null, 'y'], 'java.lang.String[]');
				if (mode === 'null') return null;
				if (mode === 'throw') throw new Error('boom');
				if (mode === 'throwingProxy') {
					return new Proxy(['a'], {
						get: function(target, prop) {
							if (prop === '0') throw new Error('bad index');
							return target[prop];
						}
					});
				}
				return undefined;
			})
			""".trimIndent(),
			"test-to-string-array.js",
		).buildLiteral()

		val env = JavaScriptEnvironment()
		val mixed: Array<String>
		val single: Array<String>
		val jarr: Array<String>
		try {
			mixed = env.executeFunctionToStringArray(arraySource, "mixed")
			single = env.executeFunctionToStringArray(arraySource, "single")
			jarr = env.executeFunctionToStringArray(arraySource, "jarr")

			assertArrayEquals(arrayOf("alpha", "beta", "42"), mixed)
			assertArrayEquals(arrayOf("only"), single)
			assertArrayEquals(arrayOf("x", "y"), jarr)
			assertArrayEquals(emptyArray<String>(), env.executeFunctionToStringArray(arraySource, "null"))
			assertArrayEquals(emptyArray<String>(), env.executeFunctionToStringArray(arraySource, "undef"))
			assertArrayEquals(emptyArray<String>(), env.executeFunctionToStringArray(arraySource, "throw"))
			assertArrayEquals(emptyArray<String>(), env.executeFunctionToStringArray(arraySource, "throwingProxy"))
		} finally {
			env.close()
		}

		// Returned arrays must be plain JVM Strings still valid after closing the GraalJS context
		assertArrayEquals(arrayOf("alpha", "beta", "42"), mixed)
		assertArrayEquals(arrayOf("only"), single)
		assertArrayEquals(arrayOf("x", "y"), jarr)

		// Closed environment must safely return empty arrays without throwing IllegalStateException
		assertArrayEquals(emptyArray<String>(), env.executeFunctionToStringArray(arraySource, "mixed"))
		assertArrayEquals(emptyArray<String>(), env.evalToStringArray("['a', 'b']"))
	}

	@Test
	fun concurrentExecuteFunctionToStringArrayAndCompletionsAvoidMultiThreadedAndClosedErrors() {
		// 1) Concurrent executeFunctionToStringArray vs eval and close() on JavaScriptEnvironment
		val arraySource = Source.newBuilder(
			"js",
			"""
			(function(prefix) {
				var out = [];
				for (var i = 0; i < 20; i++) out.push(prefix + '-' + i);
				return out;
			})
			""".trimIndent(),
			"test-concurrent-array.js",
		).buildLiteral()

		val env = JavaScriptEnvironment()
		val envPool = Executors.newFixedThreadPool(4)
		try {
			val start = CountDownLatch(1)
			val readyToClose = CountDownLatch(2)
			val expectedA = Array(20) { "a-$it" }
			val expectedB = Array(20) { "b-$it" }

			val workerA = envPool.submit(Callable {
				start.await()
				for (iter in 0 until 200) {
					val res = env.executeFunctionToStringArray(arraySource, "a")
					if (iter < 20) {
						assertArrayEquals(expectedA, res)
					} else {
						assertTrue("Result must be full array or empty post-close", res.isEmpty() || res.contentEquals(expectedA))
					}
					if (iter == 19) readyToClose.countDown()
				}
			})
			val workerB = envPool.submit(Callable {
				start.await()
				for (iter in 0 until 200) {
					val res = env.executeFunctionToStringArray(arraySource, "b")
					if (iter < 20) {
						assertArrayEquals(expectedB, res)
					} else {
						assertTrue("Result must be full array or empty post-close", res.isEmpty() || res.contentEquals(expectedB))
					}
					if (iter == 19) readyToClose.countDown()
				}
			})
			val evaluator = envPool.submit(Callable {
				start.await()
				for (iter in 0 until 400) {
					env.eval("$iter + 1")
				}
			})
			val closer = envPool.submit(Callable {
				readyToClose.await(10, TimeUnit.SECONDS)
				env.close()
			})

			start.countDown()
			listOf(workerA, workerB, evaluator, closer).forEach { it.get(20, TimeUnit.SECONDS) }
		} finally {
			envPool.shutdownNow()
			env.close()
		}

		// 2) Concurrent ScriptCommand.completeArgument, ModuleCommand.completeArgument, runJsToStringArray, eval, and dispose()
		val dbFile = tempFolder.newFile("concurrent-completions.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val scriptsDir = tempFolder.newFolder("scripts").toPath()
		val modDir = Files.createDirectories(scriptsDir.resolve("conc_mod"))
		Files.writeString(
			modDir.resolve("index.js"),
			"""
			const modfn = () => "ok";
			modfn._completeArgument = (arg) => Array.from({ length: 15 }, (_, i) => "mod-" + arg + "-" + i);
			module.exports = {
				commands: { modfn: modfn }
			};
			""".trimIndent(),
			StandardCharsets.UTF_8,
		)

		val ctx = ConsoleContext(mock(IWindowController::class.java), StubPromptInput(), RecordingConsoleOutput())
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
		val scriptPool = Executors.newFixedThreadPool(5)
		try {
			listeners.forEach { it.onNewContextCreated(ctx) }
			moduleManager.receiveModulePath(modDir)

			val moduleCmd = cmdManager.get("modfn")!!
			val scriptStorage = db.scriptsSection.getSection("comp", true)
			val scriptCmd = ScriptCommand("comp", scriptStorage)
			scriptCmd.setup(
				"""
				/// provides: argumentCompletion
				return Array.from({ length: 15 }, (_, i) => argToComplete + "-" + i);
				""".trimIndent(),
				listOf("argumentCompletion"),
			)

			val expectedScript = Array(15) { "s-$it" }
			val expectedMod = Array(15) { "mod-m-$it" }
			val startPhase1 = CountDownLatch(1)
			val disposedFlag = AtomicBoolean(false)

			// Phase 1: heavy concurrent contention with eval while context is open — every completion must succeed
			val phase1Tasks = listOf(
				scriptPool.submit(Callable {
					startPhase1.await()
					repeat(100) {
						assertArrayEquals(expectedScript, scriptCmd.completeArgument(ctx, "s"))
					}
				}),
				scriptPool.submit(Callable {
					startPhase1.await()
					repeat(100) {
						assertArrayEquals(expectedMod, moduleCmd.completeArgument(ctx, "m"))
					}
				}),
				scriptPool.submit(Callable {
					startPhase1.await()
					repeat(200) { i ->
						assertEquals(i + 1, ctx.jsEnv.eval("$i + 1"))
					}
				}),
			)
			startPhase1.countDown()
			phase1Tasks.forEach { it.get(20, TimeUnit.SECONDS) }

			// Phase 2: concurrent completions + runJsToStringArray racing against ctx.dispose()
			val startPhase2 = CountDownLatch(1)
			val phase2Tasks = listOf(
				scriptPool.submit(Callable {
					startPhase2.await()
					repeat(120) {
						val res = scriptCmd.completeArgument(ctx, "s")
						assertTrue(res == null || res.contentEquals(expectedScript))
					}
				}),
				scriptPool.submit(Callable {
					startPhase2.await()
					repeat(120) {
						val res = moduleCmd.completeArgument(ctx, "m")
						assertTrue(res == null || res.isEmpty() || res.contentEquals(expectedMod))
					}
				}),
				scriptPool.submit(Callable {
					startPhase2.await()
					val sc = ScriptContext(scriptStorage).apply { argToComplete = "s" }
					repeat(120) {
						val res = ctx.runJsToStringArray("return [argToComplete, 'z'];", null, sc)
						assertTrue(res.isEmpty() || res.contentEquals(arrayOf("s", "z")))
					}
				}),
				scriptPool.submit(Callable {
					startPhase2.await()
					Thread.sleep(15)
					disposedFlag.set(true)
					ctx.dispose()
				}),
			)
			startPhase2.countDown()
			phase2Tasks.forEach { it.get(20, TimeUnit.SECONDS) }
			assertTrue(disposedFlag.get())
		} finally {
			scriptPool.shutdownNow()
			cls.dispose()
			moduleManager.dispose()
			ctx.dispose()
		}
	}

	@Test
	fun accessorsAndToStringArrayHandleConcurrentCancelExecutionWithoutThrowing() {
		// 1) Deterministic mid-iteration cancellation during toStringArraySafely():
		// A JS Proxy element getter triggers cancelExecution() on another thread while toStringArray() iterates.
		val envWithProxy = JavaScriptEnvironment()
		val cancelPool = Executors.newSingleThreadExecutor()
		try {
			val cancelStarted = CountDownLatch(1)
			val cancelDone = CountDownLatch(1)
			envWithProxy.bindObject(
				"__triggerCancel",
				Runnable {
					cancelPool.submit {
						try {
							cancelStarted.countDown()
							envWithProxy.cancelExecution()
						} finally {
							cancelDone.countDown()
						}
					}
					cancelStarted.await(5, TimeUnit.SECONDS)
				},
			)

			val res = envWithProxy.evalToStringArray(
				"""
				(function() {
					const arr = ['first', 'second'];
					Object.defineProperty(arr, 1, {
						get: function() {
							__triggerCancel.run();
							while (true) {}
						}
					});
					return arr;
				})()
				""".trimIndent()
			)
			assertArrayEquals("Cancelled array conversion must safely return emptyArray", emptyArray<String>(), res)
			assertTrue("cancelExecution() must have been triggered and completed", cancelDone.await(5, TimeUnit.SECONDS))

			// Post-cancel accessors must all return safely without throwing IllegalStateException
			envWithProxy.bindClass("PostCancelMath", Math::class.java)
			envWithProxy.bindObject("postCancelObj", "val")
			assertNull(envWithProxy.getObject("postCancelObj"))
			envWithProxy.unbindObject("postCancelObj")
			assertArrayEquals(emptyArray<String>(), envWithProxy.evalToStringArray("['a']"))
		} finally {
			cancelPool.shutdownNow()
			envWithProxy.close()
		}

		// 2) Concurrent stress race: bindClass, getObject, unbindObject, and evalToStringArray racing cancelExecution()
		val stressPool = Executors.newFixedThreadPool(4)
		try {
			repeat(20) { round ->
				val env = JavaScriptEnvironment()
				env.bindObject("target", "v$round")
				val start = CountDownLatch(1)
				val accessorTasks = listOf(
					stressPool.submit(Callable {
						start.await()
						repeat(50) { i ->
							env.bindClass("DynClass_$i", String::class.java)
							env.getObject("target")
							env.unbindObject("target")
							env.bindObject("target", "v$round-$i")
						}
					}),
					stressPool.submit(Callable {
						start.await()
						repeat(50) {
							val arr = env.evalToStringArray("['x', 'y', 'z']")
							assertTrue(
								"Expected emptyArray or [x, y, z], got ${arr.contentToString()}",
								arr.isEmpty() || arr.contentEquals(arrayOf("x", "y", "z")),
							)
						}
					}),
					stressPool.submit(Callable {
						start.await()
						repeat(50) {
							env.getObject("target")
							env.unbindObject("target")
						}
					}),
					stressPool.submit(Callable {
						start.await()
						Thread.sleep((round % 5).toLong())
						env.cancelExecution()
					}),
				)
				start.countDown()
				try {
					accessorTasks.forEach { it.get(15, TimeUnit.SECONDS) }
				} finally {
					env.close()
				}
			}
		} finally {
			stressPool.shutdownNow()
		}
	}

	@Test
	fun cancelExecutionReturnsWithinBoundedTimeoutWhenStuckInUninterruptibleHostCall() {
		val env = JavaScriptEnvironment()
		val hostEntered = CountDownLatch(1)
		val releaseHost = CountDownLatch(1)
		val workerExited = CountDownLatch(1)

		env.bindObject(
			"__uninterruptibleHost",
			Runnable {
				hostEntered.countDown()
				// Ignore thread interrupts to simulate uninterruptible native/pipe readLine() I/O
				while (releaseHost.count > 0) {
					try {
						releaseHost.await(5, TimeUnit.SECONDS)
					} catch (_: InterruptedException) {
					}
				}
			},
		)

		val worker = Thread({
			try {
				env.eval("__uninterruptibleHost.run()")
			} finally {
				workerExited.countDown()
			}
		}, "Test-UninterruptibleHost").apply { isDaemon = true }
		worker.start()

		try {
			assertTrue(hostEntered.await(5, TimeUnit.SECONDS))

			val startNanos = System.nanoTime()
			val completedInTime = env.cancelExecution(timeoutMs = 120L)
			val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

			assertFalse("cancelExecution should time out cleanly while host call is wedged", completedInTime)
			assertTrue("cancelExecution must return promptly within bounded timeout (took ${elapsedMs}ms)", elapsedMs < 1_000)
			assertNull("Closed env should immediately return null on subsequent eval()", env.eval("1 + 1"))
		} finally {
			releaseHost.countDown()
			assertTrue("Unblocked worker should exit cleanly", workerExited.await(5, TimeUnit.SECONDS))
			worker.join(5_000)
			env.close()
		}
	}
}
