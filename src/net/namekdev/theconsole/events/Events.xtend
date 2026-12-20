package net.namekdev.theconsole.events

import java.util.List
import java.util.Map
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

class Events {
	static val Map<Class<?>, List<Consumer<?>>> listeners = new ConcurrentHashMap()

	private new() { }

	static def void post(Event evt) {
		if (evt === null) { return }

		var Class<?> cls = evt.class
		while (cls !== null && typeof(Event).isAssignableFrom(cls)) {
			val list = listeners.get(cls)
			if (list !== null) {
				for (listener : list) {
					(listener as Consumer<Event>).accept(evt)
				}
			}
			cls = cls.superclass
		}
	}

	static def <T extends Event> AutoCloseable subscribe(Class<T> eventType, Consumer<T> listener) {
		val list = listeners.computeIfAbsent(eventType, [new CopyOnWriteArrayList()])
		list.add(listener)
		return [
			list.remove(listener)
		]
	}

	static def <T extends Event> void unsubscribe(Class<T> eventType, Consumer<T> listener) {
		val list = listeners.get(eventType)
		if (list !== null) {
			list.remove(listener)
		}
	}
}
