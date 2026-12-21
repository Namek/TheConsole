package net.namekdev.theconsole.scripts.execution

import java.util.IdentityHashMap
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
	private var closed = false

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
		synchronized(contextLock) {
			if (closed) return
			try {
				context.eval("js", "var $variableName = Java.type('$classPath');")
			} catch (_: PolyglotException) {
			}
		}
	}

	fun bindObject(variableName: String, obj: Any?) {
		synchronized(contextLock) {
			if (closed) return
			try {
				context.getBindings("js").putMember(variableName, obj)
			} catch (_: Exception) {
			}
		}
	}

	fun unbindObject(variableName: String) {
		synchronized(contextLock) {
			if (closed) return
			val bindings = context.getBindings("js")
			if (bindings.hasMember(variableName)) {
				try {
					bindings.removeMember(variableName)
				} catch (_: UnsupportedOperationException) {
					bindings.putMember(variableName, null)
				}
			}
		}
	}

	fun getObject(variableName: String): Any? {
		synchronized(contextLock) {
			if (closed) return null
			val bindings = context.getBindings("js")
			if (!bindings.hasMember(variableName)) {
				return null
			}
			return unwrapValue(bindings.getMember(variableName))
		}
	}

	fun evalInScope(code: String): Any? = eval("(function() {\n$code\n})()")

	fun eval(code: String): Any? = executeSafely { context.eval("js", code) }

	fun eval(source: Source): Any? = executeSafely { context.eval(source) }

	fun evalToStringArray(code: String): Array<String> =
		synchronized(contextLock) {
			if (closed) return emptyArray()
			toStringArraySafely(eval(code))
		}

	fun executeFunction(source: Source, vararg args: Any?): Any? =
		executeSafely {
			val fn = cachedFunctions.computeIfAbsent(source) { context.eval(it) }
			fn.execute(*args)
		}

	fun executeFunctionToStringArray(source: Source, vararg args: Any?): Array<String> =
		synchronized(contextLock) {
			if (closed) return emptyArray()
			toStringArraySafely(executeFunction(source, *args))
		}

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
		if (ret == null || ret is Throwable) {
			return emptyArray()
		}
		return try {
			toStringArray(ret)
		} catch (exc: PolyglotException) {
			if (exc.isHostException) {
				val hostExc = exc.asHostException()
				if (hostExc is ScriptAssertError || hostExc is Error) {
					throw hostExc
				}
			}
			emptyArray()
		}
	}

	private inline fun executeSafely(action: () -> Value?): Any? {
		synchronized(contextLock) {
			if (closed) return null
			return try {
				unwrapValue(action())
			} catch (exc: PolyglotException) {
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
				exc.printStackTrace()
				exc
			}
		}
	}

	override fun close() {
		synchronized(contextLock) {
			if (!closed) {
				closed = true
				cachedFunctions.clear()
				context.close(true)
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
			elem is Value -> if (elem.isNull) null else elem.toString()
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
