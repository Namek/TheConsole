package net.namekdev.theconsole.events

import java.util.Objects
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

object Events {
	private val listeners: MutableMap<Class<*>, MutableList<ListenerEntry<*>>> = ConcurrentHashMap()

	@JvmStatic
	fun post(evt: Event?) {
		if (evt == null) return

		var cls: Class<*>? = evt.javaClass
		while (cls != null && Event::class.java.isAssignableFrom(cls)) {
			listeners[cls]?.forEach { entry ->
				entry.accept(evt)
			}
			cls = cls.superclass
		}
	}

	@JvmStatic
	fun <T : Event> subscribe(eventType: Class<T>, listener: Consumer<T>): AutoCloseable {
		val list = listeners.computeIfAbsent(eventType) { CopyOnWriteArrayList() }
		val entry = ListenerEntry(eventType, listener)
		list.add(entry)
		return AutoCloseable {
			list.remove(entry)
		}
	}

	inline fun <reified T : Event> subscribe(crossinline listener: (T) -> Unit): AutoCloseable =
		subscribe(T::class.java) { evt -> listener(evt) }

	@JvmStatic
	fun <T : Event> unsubscribe(eventType: Class<T>, listener: Consumer<T>) {
		val list = listeners[eventType] ?: return
		val entry = list.firstOrNull { it.matches(listener) }
		if (entry != null) {
			list.remove(entry)
		}
	}

	private class ListenerEntry<T : Event>(
		private val eventType: Class<T>,
		private val listener: Consumer<T>,
	) {
		fun accept(evt: Event) {
			listener.accept(eventType.cast(evt))
		}

		fun matches(candidate: Consumer<*>): Boolean = Objects.equals(listener, candidate)
	}
}
