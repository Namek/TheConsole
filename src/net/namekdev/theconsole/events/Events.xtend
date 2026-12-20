package net.namekdev.theconsole.events

import java.util.List
import java.util.Map
import java.util.Objects
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

class Events {
	static val Map<Class<?>, List<ListenerEntry<?>>> listeners = new ConcurrentHashMap()

	private new() { }

	static def void post(Event evt) {
		if (evt === null) { return }

		var Class<?> cls = evt.class
		while (cls !== null && typeof(Event).isAssignableFrom(cls)) {
			val list = listeners.get(cls)
			if (list !== null) {
				for (entry : list) {
					entry.accept(evt)
				}
			}
			cls = cls.superclass
		}
	}

	static def <T extends Event> AutoCloseable subscribe(Class<T> eventType, Consumer<T> listener) {
		val list = listeners.computeIfAbsent(eventType, [new CopyOnWriteArrayList()])
		val entry = new ListenerEntry<T>(eventType, listener)
		list.add(entry)
		return [
			list.remove(entry)
		]
	}

	static def <T extends Event> void unsubscribe(Class<T> eventType, Consumer<T> listener) {
		val list = listeners.get(eventType)
		if (list !== null) {
			val entry = list.findFirst[matches(listener)]
			if (entry !== null) {
				list.remove(entry)
			}
		}
	}

	private static class ListenerEntry<T extends Event> {
		val Class<T> eventType
		val Consumer<T> listener

		new(Class<T> eventType, Consumer<T> listener) {
			this.eventType = eventType
			this.listener = listener
		}

		def void accept(Event evt) {
			listener.accept(eventType.cast(evt))
		}

		def boolean matches(Consumer<?> candidate) {
			return Objects.equals(listener, candidate)
		}
	}
}
