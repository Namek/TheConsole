package net.namekdev.theconsole.scripts.execution

import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.Engine
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.PolyglotException
import org.graalvm.polyglot.Source
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.io.IOAccess

/**
 * Describes JavaScript environment that consists of useful bindings specific to The Console.
 * Backed by GraalJS (ES2023+ with Nashorn compatibility enabled for legacy scripts).
 */
class JavaScriptEnvironment : AutoCloseable {
	private val contextLock = Any()
	private val context: Context
	private val cachedFunctions = IdentityHashMap<Source, Value>()
	private val closed = AtomicBoolean(false)
	private val closeCompleted = AtomicBoolean(false)
	private val cancelCompletedLatch = CountDownLatch(1)

	@JvmField
	val tempArgs = TemporaryArgs()

	init {
		context = Context.newBuilder("js")
			.engine(SHARED_ENGINE)
			.allowHostAccess(HostAccess.ALL)
			.allowHostClassLookup { true }
			.allowIO(IOAccess.ALL)
			.allowCreateThread(true)
			.allowExperimentalOptions(true)
			.option("js.nashorn-compat", "true")
			.option("js.ecmascript-version", "latest")
			.build()

		// Backwards-compatible helper for legacy Nashorn scripts using JavaClass('...') or JavaClass('...').static
		eval(
			"""
			function JavaClass(className) {
				var hostType = Java.type(className);
				var clazz = hostType.class;
				return new Proxy({}, {
					get: function(_, prop) {
						if (prop === 'static') {
							return hostType;
						}
						var val = clazz[prop];
						return typeof val === 'function' ? function() { return val.apply(clazz, arguments); } : val;
					}
				});
			}
			""".trimIndent()
		)

		bindClass("System", System::class.java)
		bindObject("TemporaryArgs", tempArgs)
	}

	fun bindClass(variableName: String, cls: Class<*>) {
		bindClass(variableName, cls.name)
	}

	fun bindClass(variableName: String, classPath: String) {
		if (closed.get()) return
		synchronized(contextLock) {
			if (closed.get()) return
			try {
				context.eval("js", "var $variableName = Java.type('$classPath');")
			} catch (_: PolyglotException) {
			} catch (exc: IllegalStateException) {
				if (!closed.get()) throw exc
			}
		}
	}

	fun bindObject(variableName: String, obj: Any?) {
		if (closed.get()) return
		synchronized(contextLock) {
			if (closed.get()) return
			try {
				context.getBindings("js").putMember(variableName, obj)
			} catch (_: Exception) {
			}
		}
	}

	fun unbindObject(variableName: String) {
		if (closed.get()) return
		synchronized(contextLock) {
			if (closed.get()) return
			try {
				val bindings = context.getBindings("js")
				if (bindings.hasMember(variableName)) {
					try {
						bindings.removeMember(variableName)
					} catch (_: UnsupportedOperationException) {
						bindings.putMember(variableName, null)
					}
				}
			} catch (exc: PolyglotException) {
				if (!exc.isCancelled && !closed.get()) throw exc
			} catch (exc: IllegalStateException) {
				if (!closed.get()) throw exc
			}
		}
	}

	fun getObject(variableName: String): Any? {
		if (closed.get()) return null
		synchronized(contextLock) {
			if (closed.get()) return null
			return try {
				val bindings = context.getBindings("js")
				if (!bindings.hasMember(variableName)) {
					null
				} else {
					val value = unwrapValue(bindings.getMember(variableName))
					if (closed.get()) null else value
				}
			} catch (exc: PolyglotException) {
				if (exc.isCancelled || closed.get()) null else throw exc
			} catch (exc: IllegalStateException) {
				if (closed.get()) null else throw exc
			}
		}
	}

	fun evalInScope(code: String): Any? = eval("(function() {\n$code\n})()")

	fun eval(code: String): Any? = executeSafely { context.eval("js", code) }

	fun eval(source: Source): Any? = executeSafely { context.eval(source) }

	fun evalToStringArray(code: String): Array<String> {
		if (closed.get()) return emptyArray()
		return synchronized(contextLock) {
			if (closed.get()) return emptyArray()
			toStringArraySafely(eval(code))
		}
	}

	fun executeFunction(source: Source, vararg args: Any?): Any? =
		executeSafely {
			val fn = cachedFunctions.computeIfAbsent(source) { context.eval(it) }
			fn.execute(*args)
		}

	fun executeFunctionToStringArray(source: Source, vararg args: Any?): Array<String> {
		if (closed.get()) return emptyArray()
		return synchronized(contextLock) {
			if (closed.get()) return emptyArray()
			toStringArraySafely(executeFunction(source, *args))
		}
	}

	fun <T> withContextLock(action: () -> T): T = synchronized(contextLock) { action() }

	fun <T> withTempArgs(
		args: Array<out Any?>? = null,
		context: Any? = null,
		action: JavaScriptEnvironment.() -> T,
	): T {
		synchronized(contextLock) {
			val prevArgs = tempArgs.args
			val prevContext = tempArgs.context
			tempArgs.args = args
			tempArgs.context = context
			return try {
				action()
			} finally {
				tempArgs.args = prevArgs
				tempArgs.context = prevContext
			}
		}
	}

	private fun toStringArraySafely(ret: Any?): Array<String> {
		if (ret == null || ret is Throwable || closed.get()) {
			return emptyArray()
		}
		return try {
			val result = toStringArray(ret)
			if (closed.get()) emptyArray() else result
		} catch (exc: PolyglotException) {
			if (exc.isCancelled || closed.get()) {
				return emptyArray()
			}
			if (exc.isHostException) {
				val hostExc = exc.asHostException()
				if (hostExc is ScriptAssertError || hostExc is Error) {
					throw hostExc
				}
			}
			emptyArray()
		} catch (exc: IllegalStateException) {
			if (closed.get()) emptyArray() else throw exc
		}
	}

	private inline fun executeSafely(action: () -> Value?): Any? {
		if (closed.get()) return null
		synchronized(contextLock) {
			if (closed.get()) return null
			return try {
				val result = unwrapValue(action())
				if (closed.get()) null else result
			} catch (exc: PolyglotException) {
				if (exc.isCancelled || closed.get()) {
					return null
				}
				if (exc.isHostException) {
					val hostExc = exc.asHostException()
					if (hostExc is ScriptAssertError) {
						throw hostExc
					}
					if (hostExc is Error) {
						throw hostExc
					}
				}
				exc
			} catch (exc: Exception) {
				if (closed.get()) {
					return null
				}
				exc.printStackTrace()
				exc
			}
		}
	}

	/**
	 * Immediately cancels any in-flight JavaScript execution and initiates closing the underlying
	 * GraalJS context without blocking on [contextLock]. Runs `context.close(true)` on a daemon
	 * canceller thread and waits up to [timeoutMs] so callers never hang indefinitely if a worker
	 * is wedged inside an uninterruptible host I/O call.
	 *
	 * @return `true` if `context.close(true)` completed within [timeoutMs], `false` if it timed out.
	 */
	@JvmOverloads
	fun cancelExecution(timeoutMs: Long = DEFAULT_CANCEL_TIMEOUT_MS): Boolean {
		val completed = cancelCompletedLatch
		if (closed.compareAndSet(false, true)) {
			Thread({
				try {
					context.close(true)
				} catch (_: Exception) {
				} finally {
					closeCompleted.set(true)
					completed.countDown()
					synchronized(contextLock) {
						cachedFunctions.clear()
					}
				}
			}, "TheConsole-JsCancel").apply {
				isDaemon = true
				start()
			}
		} else if (closeCompleted.get()) {
			completed.countDown()
		}

		if (timeoutMs <= 0L) {
			return completed.count == 0L
		}
		return try {
			completed.await(timeoutMs, TimeUnit.MILLISECONDS)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
			completed.count == 0L
		}
	}

	override fun close() {
		if (closed.get()) {
			if (closeCompleted.get()) {
				cancelCompletedLatch.countDown()
			}
			return
		}
		synchronized(contextLock) {
			if (closed.compareAndSet(false, true)) {
				cachedFunctions.clear()
				try {
					context.close(true)
				} finally {
					closeCompleted.set(true)
					cancelCompletedLatch.countDown()
				}
			} else {
				cachedFunctions.clear()
				if (closeCompleted.get()) {
					cancelCompletedLatch.countDown()
				}
			}
		}
	}

	class TemporaryArgs {
		@JvmField
		var args: Array<out Any?>? = null
		@JvmField
		var context: Any? = null
	}

	companion object {
		const val DEFAULT_CANCEL_TIMEOUT_MS = 500L

		private val SHARED_ENGINE: Engine = Engine.newBuilder("js")
			.option("engine.WarnInterpreterOnly", "false")
			.build()

		private fun unwrapValue(value: Value?): Any? {
			if (value == null || value.isNull) {
				return null
			}
			if (value.isHostObject) {
				return value.asHostObject()
			}
			if (value.isString) {
				return value.asString()
			}
			if (value.isBoolean) {
				return value.asBoolean()
			}
			if (value.isNumber) {
				if (value.fitsInInt()) {
					return value.asInt()
				}
				if (value.fitsInLong()) {
					return value.asLong()
				}
				return value.asDouble()
			}
			return value
		}

		private fun toNonNullString(elem: Any?): String? = when {
			elem == null -> null
			elem is Value -> when {
				elem.isNull -> null
				elem.isString -> elem.asString()
				else -> elem.toString()
			}
			else -> elem.toString()
		}

		@JvmStatic
		fun toStringArray(ret: Any?): Array<String> = when (ret) {
			null -> emptyArray()
			is String -> arrayOf(ret)
			is Value -> {
				if (!ret.hasArrayElements()) {
					emptyArray()
				} else {
					val size = ret.arraySize.toInt()
					val result = ArrayList<String>(size)
					for (i in 0 until size) {
						toNonNullString(ret.getArrayElement(i.toLong()))?.let(result::add)
					}
					result.toTypedArray()
				}
			}
			is List<*> -> ret.mapNotNull(::toNonNullString).toTypedArray()
			is Array<*> -> ret.mapNotNull(::toNonNullString).toTypedArray()
			else -> emptyArray()
		}
	}
}
