package net.namekdev.theconsole.state.logging

import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

class AppLogs {
	private val logs = ArrayList<AppLog>()
	private val subscribers = CopyOnWriteArrayList<Consumer<AppLog>>()

	fun interface Subscription {
		fun unsubscribe()
	}

	@JvmOverloads
	fun log(text: String, isError: Boolean = false) {
		val entry = AppLog(text, isError)
		synchronized(logs) {
			logs.add(entry)
		}
		for (subscriber in subscribers) {
			subscriber.accept(entry)
		}
	}

	fun error(text: String) {
		log(text, true)
	}

	fun subscribe(listener: Consumer<AppLog>): Subscription {
		val snapshot: List<AppLog>
		synchronized(logs) {
			snapshot = ArrayList(logs)
			subscribers.add(listener)
		}
		for (entry in snapshot) {
			listener.accept(entry)
		}
		return Subscription {
			subscribers.remove(listener)
		}
	}
}
