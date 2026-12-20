package net.namekdev.theconsole.state.logging

import java.util.ArrayList
import java.util.List
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

class AppLogs {
	val List<AppLog> logs = new ArrayList<AppLog>
	val List<Consumer<AppLog>> subscribers = new CopyOnWriteArrayList<Consumer<AppLog>>

	interface Subscription {
		def void unsubscribe()
	}

	def void log(String text, boolean isError) {
		val entry = new AppLog(text, isError)
		synchronized (logs) {
			logs.add(entry)
		}
		for (subscriber : subscribers) {
			subscriber.accept(entry)
		}
	}

	def void log(String text) {
		log(text, false)
	}

	def void error(String text) {
		log(text, true)
	}

	def Subscription subscribe(Consumer<AppLog> listener) {
		var List<AppLog> snapshot
		synchronized (logs) {
			snapshot = new ArrayList<AppLog>(logs)
			subscribers.add(listener)
		}
		for (entry : snapshot) {
			listener.accept(entry)
		}
		return [
			subscribers.remove(listener)
		]
	}
}
