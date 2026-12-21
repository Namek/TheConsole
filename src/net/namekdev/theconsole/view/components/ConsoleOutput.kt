package net.namekdev.theconsole.view.components

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiConsumer
import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.concurrent.Worker
import javafx.scene.web.WebEngine
import javafx.scene.web.WebView
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import net.namekdev.theconsole.view.model.ConsoleOutputEntry
import net.namekdev.theconsole.view.utils.FontSizeController
import org.w3c.dom.Element
import org.w3c.dom.Text

class ConsoleOutput @JvmOverloads constructor(
	webView: WebView,
	val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : IConsoleOutput {
	private val web: WebView = webView
	private val engine: WebEngine = web.engine

	@Volatile
	private var isWebEngineLoaded = false
	@Volatile
	private var disposed = false
	private val flushScheduled = AtomicBoolean(false)
	private val pendingOperations = ConcurrentLinkedQueue<PendingOperation>()
	private val entries = ArrayDeque<ConsoleOutputEntry>(minOf(maxEntries, 1024))

	private val loadStateListener = ChangeListener<Worker.State> { _, _, newState ->
		if (!disposed && newState == Worker.State.SUCCEEDED) {
			isWebEngineLoaded = true
			flushPending()
		}
	}

	@Volatile
	var fontSize: Int = FontSizeController.DEFAULT_FONT_SIZE
		set(size) {
			field = size
			if (!disposed) {
				enqueue(PendingOperation.SetFontSize(size))
			}
		}

	init {
		require(maxEntries > 0) { "maxEntries must be positive, got $maxEntries" }

		engine.userStyleSheetLocation = javaClass.getResource("ConsoleOutput_WebView.css")!!.toString()
		engine.loadWorker.stateProperty().addListener(loadStateListener)
		engine.loadContent("<html><head></head><body></body></html>")
		web.isFocusTraversable = false
	}

	private val isWebLoaded: Boolean
		get() = isWebEngineLoaded && !disposed

	private fun enqueue(operation: PendingOperation) {
		if (disposed) {
			if (operation is PendingOperation.Append) {
				operation.entry.dispose()
			}
			return
		}
		pendingOperations.add(operation)
		if (disposed) {
			drainAndDisposePending()
			return
		}
		scheduleFlush()
	}

	fun dispose() {
		if (disposed) return
		disposed = true
		isWebEngineLoaded = false
		drainAndDisposePending()

		val teardownFx = Runnable {
			engine.loadWorker.stateProperty().removeListener(loadStateListener)
			drainAndDisposePending()
			while (entries.isNotEmpty()) {
				entries.removeFirst().dispose()
			}
			engine.load(null)
		}

		if (Platform.isFxApplicationThread()) {
			teardownFx.run()
		} else {
			Platform.runLater(teardownFx)
		}
	}

	private fun drainAndDisposePending() {
		while (true) {
			val op = pendingOperations.poll() ?: break
			if (op is PendingOperation.Append) {
				op.entry.dispose()
			}
		}
	}

	private fun scheduleFlush() {
		if (!isWebLoaded) return
		if (flushScheduled.compareAndSet(false, true)) {
			Platform.runLater { flushPending() }
		}
	}

	private fun flushPending() {
		flushScheduled.set(false)
		if (!isWebLoaded) return

		val doc = engine.document ?: return
		val body = doc.getElementsByTagName("body").item(0) as? Element ?: return

		val batch = ArrayList<PendingOperation>()
		while (true) {
			val op = pendingOperations.poll() ?: break
			batch.add(op)
		}
		if (batch.isEmpty()) return

		var shouldClear = false
		var pendingFontSize: Int? = null
		val appends = ArrayList<PendingOperation.Append>()

		for (op in batch) {
			when (op) {
				is PendingOperation.Append -> appends.add(op)
				PendingOperation.Clear -> {
					// Entries queued before this clear never need DOM nodes; dispose them now
					for (discarded in appends) {
						discarded.entry.dispose()
					}
					appends.clear()
					shouldClear = true
				}
				is PendingOperation.SetFontSize -> pendingFontSize = op.size
			}
		}

		val needsScrollCheck = pendingFontSize != null || appends.isNotEmpty()
		val wasAlreadyScrolled = if (needsScrollCheck) shouldClear || isScrolledToBottom() else false

		if (shouldClear) {
			clearDomEntries(body)
		}

		if (pendingFontSize != null) {
			body.setAttribute("style", "font-size: ${pendingFontSize}px;")
		}

		if (appends.isNotEmpty()) {
			val startIndex = if (appends.size > maxEntries) {
				val dropCount = appends.size - maxEntries
				for (i in 0 until dropCount) {
					appends[i].entry.dispose()
				}
				dropCount
			} else {
				0
			}

			val retainedCount = appends.size - startIndex
			val overflow = entries.size + retainedCount - maxEntries
			if (overflow > 0) {
				evictOldestEntries(body, overflow)
			}

			val fragment = doc.createDocumentFragment()
			for (i in startIndex until appends.size) {
				val append = appends[i]
				val entry = append.entry
				val renderedText = entry.currentText
				val entryNode = doc.createElement("pre")
				val textNode = doc.createTextNode(renderedText)

				entryNode.appendChild(textNode)
				val className = if (append.styleClass != null) "entry-text ${append.styleClass}" else "entry-text"
				entryNode.setAttribute("class", className)
				append.nodeModifier?.accept(entryNode, textNode)

				entry.attachDomNodes(entryNode, textNode, renderedText)
				fragment.appendChild(entryNode)
				entries.addLast(entry)
			}

			body.appendChild(fragment)
		}

		if (wasAlreadyScrolled && (pendingFontSize != null || appends.isNotEmpty())) {
			scrollToBottom()
			if (pendingFontSize != null) {
				Platform.runLater {
					if (isWebLoaded) {
						scrollToBottom()
					}
				}
			}
		}
	}

	private fun evictOldestEntries(body: Element, count: Int) {
		val toRemove = minOf(count, entries.size)
		if (toRemove >= entries.size) {
			clearDomEntries(body)
			return
		}
		repeat(toRemove) {
			val oldest = entries.removeFirst()
			oldest.entryNode?.let { node ->
				if (node.parentNode == body) {
					body.removeChild(node)
				}
			}
			oldest.dispose()
		}
	}

	private fun clearDomEntries(body: Element) {
		while (entries.isNotEmpty()) {
			entries.removeFirst().dispose()
		}
		body.textContent = ""
	}

	fun isScrolledToBottom(): Boolean {
		if (disposed) return false
		val script = "(window.innerHeight + window.scrollY) >= document.body.offsetHeight"
		return (engine.executeScript(script) as? Boolean) ?: true
	}

	fun scrollToBottom() {
		if (disposed) return
		engine.executeScript("window.scrollTo(0, document.body.scrollHeight)")
	}

	private fun createTextEntry(
		text: String?,
		styleClass: String?,
		nodeModifier: BiConsumer<Element, Text>? = null,
	): ConsoleOutputEntry {
		val safeText = text ?: ""
		val entry = ConsoleOutputEntry(this, safeText)
		if (disposed) {
			entry.dispose()
			return entry
		}
		enqueue(PendingOperation.Append(entry, styleClass, nodeModifier))
		return entry
	}

	override fun addTextEntry(text: String?, colorHex: Int): IConsoleOutputEntry =
		createTextEntry(text, null) { entryNode, _ ->
			val hexColor = String.format("%06x", colorHex)
			entryNode.setAttribute("style", "color: #$hexColor")
		}

	override fun addTextEntry(text: String?): IConsoleOutputEntry =
		createTextEntry(text, null)

	override fun addErrorEntry(text: String?): IConsoleOutputEntry =
		createTextEntry(text, "entry-error")

	override fun addInputEntry(text: String?): IConsoleOutputEntry =
		createTextEntry("> ${text ?: ""}", "entry-input")

	override fun clear() {
		if (!disposed) {
			enqueue(PendingOperation.Clear)
		}
	}

	private sealed interface PendingOperation {
		class Append(
			val entry: ConsoleOutputEntry,
			val styleClass: String?,
			val nodeModifier: BiConsumer<Element, Text>?,
		) : PendingOperation

		data object Clear : PendingOperation

		class SetFontSize(val size: Int) : PendingOperation
	}

	companion object {
		const val DEFAULT_MAX_ENTRIES = 2_000
	}
}
