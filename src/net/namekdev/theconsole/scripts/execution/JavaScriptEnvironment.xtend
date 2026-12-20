package net.namekdev.theconsole.scripts.execution

import java.util.List
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.Engine
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.PolyglotException
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.io.IOAccess

/**
 * Describes JavaScript environment that consists of useful bindings specific to The Console.
 * Backed by GraalJS (ES2023+ with Nashorn compatibility enabled for legacy scripts).
 */
class JavaScriptEnvironment implements AutoCloseable {
	static val Engine SHARED_ENGINE = Engine.newBuilder("js")
		.option("engine.WarnInterpreterOnly", "false")
		.build()

	val Object contextLock = new Object()
	val Context context
	var boolean closed = false

	public val tempArgs = new TemporaryArgs


	new() {
		context = Context.newBuilder("js")
			.engine(SHARED_ENGINE)
			.allowHostAccess(HostAccess.ALL)
			.allowHostClassLookup([className | true])
			.allowIO(IOAccess.ALL)
			.allowCreateThread(true)
			.allowExperimentalOptions(true)
			.option("js.nashorn-compat", "true")
			.option("js.ecmascript-version", "latest")
			.build()

		// Backwards-compatible helper for legacy Nashorn scripts using JavaClass('...') or JavaClass('...').static
		eval('''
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
		''')

		bindClass("System", typeof(System))
		bindObject("TemporaryArgs", tempArgs)
	}

	def void bindClass(String variableName, Class<?> cls) {
		bindClass(variableName, cls.getName())
	}

	def void bindClass(String variableName, String classPath) {
		synchronized (contextLock) {
			if (closed) { return }
			try {
				context.eval("js", "var " + variableName + " = Java.type('" + classPath + "');")
			}
			catch (PolyglotException e) { }
		}
	}

	def void bindObject(String variableName, Object obj) {
		synchronized (contextLock) {
			if (closed) { return }
			try {
				context.getBindings("js").putMember(variableName, obj)
			}
			catch (Exception exc) { }
		}
	}

	def void unbindObject(String variableName) {
		synchronized (contextLock) {
			if (closed) { return }
			val bindings = context.getBindings("js")
			if (bindings.hasMember(variableName)) {
				try {
					bindings.removeMember(variableName)
				}
				catch (UnsupportedOperationException exc) {
					bindings.putMember(variableName, null)
				}
			}
		}
	}

	def Object getObject(String variableName) {
		synchronized (contextLock) {
			if (closed) return null
			val bindings = context.getBindings("js")
			if (!bindings.hasMember(variableName)) {
				return null
			}
			return unwrapValue(bindings.getMember(variableName))
		}
	}

	def Object evalInScope(String code) {
		return eval('''(function() { «code» })()''')
	}

	def Object eval(String code) {
		synchronized (contextLock) {
			if (closed) return null
			try {
				val value = context.eval("js", code)
				return unwrapValue(value)
			}
			catch (PolyglotException exc) {
				if (exc.isHostException) {
					val hostExc = exc.asHostException
					if (hostExc instanceof ScriptAssertError) {
						throw hostExc
					}
					if (hostExc instanceof Error) {
						throw hostExc
					}
				}
				return exc
			}
			catch (Exception exc) {
				exc.printStackTrace()
				return exc
			}
		}
	}

	override void close() {
		synchronized (contextLock) {
			if (!closed) {
				closed = true
				context.close(true)
			}
		}
	}

	def private static Object unwrapValue(Value value) {
		if (value === null || value.isNull) {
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
			if (value.fitsInInt) {
				return value.asInt()
			}
			if (value.fitsInLong) {
				return value.asLong()
			}
			return value.asDouble()
		}
		return value
	}

	def static String[] toStringArray(Object ret) {
		if (ret === null) {
			return #[]
		}
		if (ret instanceof String[]) {
			return ret
		}
		if (ret instanceof String) {
			return #[ret]
		}
		if (ret instanceof Value) {
			if (ret.hasArrayElements) {
				val size = ret.arraySize as int
				val String[] arr = newArrayOfSize(size)
				for (var i = 0; i < size; i++) {
					val elem = ret.getArrayElement(i)
					arr.set(i, if (elem === null || elem.isNull) null else elem.toString())
				}
				return arr
			}
			return #[]
		}
		if (ret instanceof List<?>) {
			val String[] arr = newArrayOfSize(ret.size)
			for (var i = 0; i < ret.size; i++) {
				val elem = ret.get(i)
				arr.set(i, if (elem === null) null else elem.toString())
			}
			return arr
		}
		if (ret instanceof Object[]) {
			val String[] arr = newArrayOfSize(ret.length)
			for (var i = 0; i < ret.length; i++) {
				val elem = ret.get(i)
				arr.set(i, if (elem === null) null else elem.toString())
			}
			return arr
		}
		return #[]
	}


	static class TemporaryArgs {
		public Object[] args
		public Object context
	}
}
