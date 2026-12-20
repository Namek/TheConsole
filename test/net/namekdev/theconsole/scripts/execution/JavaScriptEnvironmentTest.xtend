package net.namekdev.theconsole.scripts.execution

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.function.BiConsumer
import net.namekdev.theconsole.modules.ModuleManager
import net.namekdev.theconsole.state.ConsoleContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.*
import static org.mockito.Mockito.*

class JavaScriptEnvironmentTest {
	@Rule
	public val TemporaryFolder tempFolder = new TemporaryFolder()

	@Test
	def void supportsModernEcmascriptFeatures() {
		val env = new JavaScriptEnvironment()
		try {
			val result = env.eval('''
				const nums = [1, 2, 3, 4];
				const doubled = nums.map(n => n * 2);
				const obj = { nested: { label: `sum=${doubled.reduce((a, b) => a + b, 0)}` } };
				obj?.nested?.label ?? 'missing';
			''')
			assertEquals("sum=20", result)
		}
		finally {
			env.close()
		}
	}

	@Test
	def void supportsLegacyNashornCompatAndJavaInterop() {
		val env = new JavaScriptEnvironment()
		try {
			val now = env.eval("System.currentTimeMillis()")
			assertTrue("Expected numeric timestamp", now instanceof Number)
			assertTrue((now as Number).longValue > 0)

			val legacyStatic = env.eval("JavaClass('java.lang.Math').static.max(7, 42)")
			assertEquals(42, legacyStatic)

			env.bindObject("rawArr", #["alpha", "beta"])
			val joined = env.eval("Java.from(rawArr).join(',')")
			assertEquals("alpha,beta", joined)
		}
		finally {
			env.close()
		}
	}

	@Test
	def void convertsJsArraysToStringArrayPreservingIndices() {
		val env = new JavaScriptEnvironment()
		try {
			val ret = env.eval("['first', 'second', 'third']")
			val arr = JavaScriptEnvironment.toStringArray(ret)
			assertArrayEquals(#["first", "second", "third"], arr)
		}
		finally {
			env.close()
		}
	}

	@Test
	def void unwrapsScriptAssertErrorFromHostCalls() {
		val env = new JavaScriptEnvironment()
		try {
			env.bindObject("assert", new BiConsumer<Boolean, String>() {
				override accept(Boolean cond, String msg) {
					if (!cond) {
						throw new ScriptAssertError(msg, true)
					}
				}
			})

			try {
				env.eval("assert(false, 'boom')")
				fail("Expected ScriptAssertError to propagate")
			}
			catch (ScriptAssertError err) {
				assertEquals("boom", err.text)
				assertTrue(err.isError)
			}
		}
		finally {
			env.close()
		}
	}

	@Test
	def void utilsArgsToStringAcceptsJsArrays() {
		val env = new JavaScriptEnvironment()
		try {
			val utils = new JsUtilsProvider(mock(ConsoleContext))
			env.bindObject("Utils", utils)

			val result = env.eval("Utils.argsToString(['cmd', 'arg with space', 'plain'])")
			assertEquals('cmd "arg with space" plain', result)
		}
		finally {
			env.close()
		}
	}

	@Test
	def void requireJsLoadsAndCachesModules() {
		val env = new JavaScriptEnvironment()
		try {
			val scriptsDir = tempFolder.newFolder("scripts").toPath
			val modDir = Files.createDirectory(scriptsDir.resolve("demo"))
			Files.writeString(
				modDir.resolve("index.js"),
				"exports.greeting = (name) => `hello ${name}`; exports.commands = { hi: () => 'ok' };",
				StandardCharsets.UTF_8
			)

			val stream = typeof(ModuleManager).getResourceAsStream("require.js")
			val requireJsSource = try {
				new String(stream.readAllBytes(), StandardCharsets.UTF_8)
			} finally {
				stream.close()
			}
			val normalizedDir = scriptsDir.toAbsolutePath.toString.replace('\\', '/')
			env.eval(requireJsSource + '.localDir = "' + normalizedDir + '"')

			val greeting = env.eval('''
				var demo = require("demo/index.js");
				demo.greeting("GraalJS");
			''')
			assertEquals("hello GraalJS", greeting)

			val keys = JavaScriptEnvironment.toStringArray(env.eval("Object.keys(demo.commands)"))
			assertArrayEquals(#["hi"], keys)
		}
		finally {
			env.close()
		}
	}

	@Test
	def void contextsAreIsolatedBetweenInstances() {
		val env1 = new JavaScriptEnvironment()
		val env2 = new JavaScriptEnvironment()
		try {
			env1.eval("var secret = 123;")
			assertEquals(123, env1.eval("secret"))
			assertNull(env2.getObject("secret"))
		}
		finally {
			env1.close()
			env2.close()
		}
	}
}
