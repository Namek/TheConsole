package net.namekdev.theconsole.view.components

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.BiConsumer
import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.concurrent.Worker
import javafx.scene.web.WebEngine
import javafx.scene.web.WebView
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import net.namekdev.theconsole.view.api.IConsoleOutputSlot
import net.namekdev.theconsole.view.api.ISlottedConsoleOutput
import net.namekdev.theconsole.view.model.ConsoleOutputEntry
import net.namekdev.theconsole.view.utils.FontSizeController
import org.w3c.dom.Comment
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Text

class ConsoleOutput internal constructor(
	webView: WebView,
	val maxEntries: Int,
	internal val maxBatchOps: Int,
) : ISlottedConsoleOutput {
	@JvmOverloads
	constructor(
		webView: WebView,
		maxEntries: Int = DEFAULT_MAX_ENTRIES,
	) : this(
		webView = webView,
		maxEntries = maxEntries,
		maxBatchOps = maxOf(maxEntries * 2, DEFAULT_MAX_BATCH_OPS),
	)
	private val web: WebView = webView
	private val engine: WebEngine = web.engine

	@Volatile
	private var isWebEngineLoaded = false
	@Volatile
	private var disposed = false
	private val flushScheduled = AtomicBoolean(false)
	private val pendingOperations = ConcurrentLinkedQueue<PendingOperation>()

	// Visual/DOM-ordered doubly-linked list of live <pre> entries and open slot comment anchors.
	// Accessed exclusively on the JavaFX Application Thread inside flushPending() and dispose().
	private var domHead: DomItem? = null
	private var domTail: DomItem? = null
	private var entryCount: Int = 0
	private val activeSlots = LinkedHashSet<OutputSlot>()
	private val clearGeneration = AtomicLong(0L)
	private val clearAndSlotLock = Any()

	private val activeThreadSlot = ThreadLocal<SlotBinding?>()

	private val loadStateListener = ChangeListener<Worker.State> { _, _, newState ->
		if (!disposed && newState == Worker.State.SUCCEEDED) {
			isWebEngineLoaded = true
			if (flushScheduled.compareAndSet(false, true)) {
				flushPending()
			}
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
		require(maxBatchOps > 0) { "maxBatchOps must be positive, got $maxBatchOps" }

		engine.userStyleSheetLocation = javaClass.getResource("ConsoleOutput_WebView.css")!!.toString()
		engine.loadWorker.stateProperty().addListener(loadStateListener)
		engine.loadContent("<html><head></head><body></body></html>")
		web.isFocusTraversable = false
	}

	private val isWebLoaded: Boolean
		get() = isWebEngineLoaded && !disposed

	private fun enqueue(operation: PendingOperation) {
		if (disposed) {
			disposeOperation(operation)
			return
		}
		pendingOperations.add(operation)
		if (disposed) {
			drainAndDisposePending()
			return
		}
		scheduleFlush()
	}

	private fun disposeOperation(operation: PendingOperation) {
		when (operation) {
			is PendingOperation.Append -> operation.entry.dispose()
			is PendingOperation.ReserveSlot -> operation.slot.markReleasedOnFx()
			is PendingOperation.AppendPromptAndReserveSlot -> {
				operation.promptEntry.dispose()
				operation.slot.markReleasedOnFx()
			}
			else -> {}
		}
	}

	fun dispose() {
		if (disposed) return
		disposed = true
		isWebEngineLoaded = false
		drainAndDisposePending()

		val teardownFx = Runnable {
			engine.loadWorker.stateProperty().removeListener(loadStateListener)
			drainAndDisposePending()
			disposeAllDomItems()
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
			disposeOperation(op)
		}
	}

	private fun scheduleFlush() {
		if (!isWebLoaded) return
		if (flushScheduled.compareAndSet(false, true)) {
			Platform.runLater { flushPending() }
		}
	}

	private fun flushPending() {
		try {
			if (!isWebLoaded) return

			val doc = engine.document ?: return
			val body = doc.getElementsByTagName("body").item(0) as? Element ?: return

			val batch = ArrayList<PendingOperation>()
			while (batch.size < maxBatchOps) {
				val op = pendingOperations.poll() ?: break
				batch.add(op)
			}
			if (batch.isEmpty()) return

			var lastClearIndex = -1
			var pendingFontSize: Int? = null
			var hasAppendsAfterClear = false

			for (i in batch.indices) {
				when (val op = batch[i]) {
					PendingOperation.Clear -> {
						lastClearIndex = i
						hasAppendsAfterClear = false
					}
					is PendingOperation.SetFontSize -> pendingFontSize = op.size
					is PendingOperation.Append,
					is PendingOperation.AppendPromptAndReserveSlot,
					-> hasAppendsAfterClear = true
					else -> {}
				}
			}

			val shouldClear = lastClearIndex >= 0
			val needsScrollCheck = pendingFontSize != null || hasAppendsAfterClear
			val wasAlreadyScrolled = if (needsScrollCheck) shouldClear || isScrolledToBottom() else false

			if (shouldClear) {
				// Entries queued before the last clear never need DOM nodes; dispose them now.
				// Track slot reservations/releases before the clear so open slots remain anchored after clear.
				for (i in 0 until lastClearIndex) {
					when (val op = batch[i]) {
						is PendingOperation.Append -> op.entry.dispose()
						is PendingOperation.ReserveSlot -> {
							if (!op.slot.released) {
								activeSlots.add(op.slot)
							}
						}
						is PendingOperation.AppendPromptAndReserveSlot -> {
							op.promptEntry.dispose()
							if (!op.slot.released) {
								activeSlots.add(op.slot)
							}
						}
						is PendingOperation.ReleaseSlot -> {
							activeSlots.remove(op.slot)
							op.slot.markReleasedOnFx()
						}
						else -> {}
					}
				}
				clearDomEntries(doc, body)
			}

			if (pendingFontSize != null) {
				body.setAttribute("style", "font-size: ${pendingFontSize}px;")
			}

			val startIndex = if (shouldClear) lastClearIndex + 1 else 0
			var idx = startIndex
			while (idx < batch.size) {
				when (val op = batch[idx]) {
					is PendingOperation.Append -> {
						val targetSlot = op.slot
						var end = idx + 1
						while (end < batch.size) {
							val nextOp = batch[end]
							if (nextOp is PendingOperation.Append && nextOp.slot === targetSlot) {
								end++
							} else {
								break
							}
						}
						applyAppendGroup(doc, body, batch, idx, end, targetSlot)
						idx = end
					}

					is PendingOperation.ReserveSlot -> {
						attachSlotOnFx(doc, body, op.slot)
						idx++
					}

					is PendingOperation.AppendPromptAndReserveSlot -> {
						applyAppendGroup(
							doc,
							body,
							listOf(PendingOperation.Append(op.promptEntry, "entry-input", null, null)),
							0,
							1,
							null,
						)
						attachSlotOnFx(doc, body, op.slot)
						idx++
					}

					is PendingOperation.ReleaseSlot -> {
						releaseSlotOnFx(body, op.slot)
						idx++
					}

					PendingOperation.Clear,
					is PendingOperation.SetFontSize,
					-> idx++
				}
			}

			if (wasAlreadyScrolled && (pendingFontSize != null || hasAppendsAfterClear)) {
				scrollToBottom()
				if (pendingFontSize != null) {
					Platform.runLater {
						if (isWebLoaded) {
							scrollToBottom()
						}
					}
				}
			}
		} finally {
			// Clear scheduled flag BEFORE checking pendingOperations (Dekker ordering):
			// keeps flushScheduled == true across the pass (avoiding redundant mid-flush runLater pulses)
			// while guaranteeing any remaining or concurrently queued operations schedule a follow-up pass.
			flushScheduled.set(false)
			if (isWebLoaded && pendingOperations.isNotEmpty()) {
				scheduleFlush()
			}
		}
	}

	private fun applyAppendGroup(
		doc: Document,
		body: Element,
		batch: List<PendingOperation>,
		fromIndex: Int,
		toIndex: Int,
		targetSlot: OutputSlot?,
	) {
		val groupSize = toIndex - fromIndex
		val effectiveStart = if (groupSize > maxEntries) {
			val dropCount = groupSize - maxEntries
			for (i in fromIndex until fromIndex + dropCount) {
				(batch[i] as PendingOperation.Append).entry.dispose()
			}
			fromIndex + dropCount
		} else {
			fromIndex
		}

		val retainedCount = toIndex - effectiveStart
		if (retainedCount <= 0) return

		val liveAnchor = targetSlot?.takeIf { !it.released && it.anchor.attached && it.marker?.parentNode === body }
		val canEvictBeforeAppend = liveAnchor == null || liveAnchor.anchor === domTail

		// Fast path for tail appends (including a reserved slot at the tail):
		// evict before appending so full-buffer eviction uses body.textContent = ""
		if (canEvictBeforeAppend) {
			val overflow = entryCount + retainedCount - maxEntries
			if (overflow > 0) {
				evictOldestEntries(doc, body, overflow)
			}
		}

		// Re-read marker after potential clearDomEntries(), which recreates comment anchors for activeSlots
		val insertMarker = liveAnchor?.marker

		val fragment = doc.createDocumentFragment()
		for (i in effectiveStart until toIndex) {
			val append = batch[i] as PendingOperation.Append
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

			val entryItem = DomItem.EntryItem(entry)
			if (liveAnchor != null) {
				insertDomItemBefore(entryItem, liveAnchor.anchor)
			} else {
				appendDomItemToTail(entryItem)
			}
		}

		if (insertMarker != null && insertMarker.parentNode === body) {
			body.insertBefore(fragment, insertMarker)
		} else {
			body.appendChild(fragment)
		}

		if (!canEvictBeforeAppend) {
			val overflow = entryCount - maxEntries
			if (overflow > 0) {
				evictOldestEntries(doc, body, overflow)
			}
		}
	}

	private fun attachSlotOnFx(doc: Document, body: Element, slot: OutputSlot) {
		if (slot.released || slot.anchor.attached) return
		val marker = doc.createComment("")
		slot.marker = marker
		body.appendChild(marker)
		appendDomItemToTail(slot.anchor)
		activeSlots.add(slot)
	}

	private fun releaseSlotOnFx(body: Element, slot: OutputSlot) {
		activeSlots.remove(slot)
		slot.marker?.let { marker ->
			if (marker.parentNode === body) {
				body.removeChild(marker)
			}
		}
		if (slot.anchor.attached) {
			removeDomItem(slot.anchor)
		}
		slot.markReleasedOnFx()
	}

	private fun evictOldestEntries(doc: Document, body: Element, count: Int) {
		val toRemove = minOf(count, entryCount)
		if (toRemove <= 0) return
		if (toRemove >= entryCount) {
			clearDomEntries(doc, body)
			return
		}

		var remaining = toRemove
		var cursor = domHead
		while (cursor != null && remaining > 0) {
			val next = cursor.next
			if (cursor is DomItem.EntryItem) {
				removeDomItem(cursor)
				cursor.entry.entryNode?.let { node ->
					if (node.parentNode === body) {
						body.removeChild(node)
					}
				}
				cursor.entry.dispose()
				remaining--
			}
			cursor = next
		}
	}

	private fun clearDomEntries(doc: Document, body: Element) {
		var cursor = domHead
		while (cursor != null) {
			val next = cursor.next
			if (cursor is DomItem.EntryItem) {
				cursor.entry.dispose()
			}
			cursor.prev = null
			cursor.next = null
			cursor.attached = false
			cursor = next
		}
		domHead = null
		domTail = null
		entryCount = 0

		body.textContent = ""

		// Re-attach markers for any still-open reserved slots so subsequent output from
		// in-flight commands lands cleanly without detached DOM node errors.
		if (activeSlots.isNotEmpty()) {
			val iterator = activeSlots.iterator()
			while (iterator.hasNext()) {
				val slot = iterator.next()
				if (slot.released) {
					slot.marker = null
					iterator.remove()
					continue
				}
				val marker = doc.createComment("")
				slot.marker = marker
				body.appendChild(marker)
				appendDomItemToTail(slot.anchor)
			}
		}
	}

	private fun disposeAllDomItems() {
		var cursor = domHead
		while (cursor != null) {
			val next = cursor.next
			if (cursor is DomItem.EntryItem) {
				cursor.entry.dispose()
			}
			cursor.prev = null
			cursor.next = null
			cursor.attached = false
			cursor = next
		}
		domHead = null
		domTail = null
		entryCount = 0
		for (slot in activeSlots) {
			slot.markReleasedOnFx()
		}
		activeSlots.clear()
	}

	private fun appendDomItemToTail(item: DomItem) {
		item.prev = domTail
		item.next = null
		val currentTail = domTail
		if (currentTail == null) {
			domHead = item
		} else {
			currentTail.next = item
		}
		domTail = item
		item.attached = true
		if (item is DomItem.EntryItem) {
			entryCount++
		}
	}

	private fun insertDomItemBefore(item: DomItem, anchor: DomItem) {
		val before = anchor.prev
		item.prev = before
		item.next = anchor
		anchor.prev = item
		if (before == null) {
			domHead = item
		} else {
			before.next = item
		}
		item.attached = true
		if (item is DomItem.EntryItem) {
			entryCount++
		}
	}

	private fun removeDomItem(item: DomItem) {
		val prev = item.prev
		val next = item.next
		if (prev == null) {
			domHead = next
		} else {
			prev.next = next
		}
		if (next == null) {
			domTail = prev
		} else {
			next.prev = prev
		}
		item.prev = null
		item.next = null
		item.attached = false
		if (item is DomItem.EntryItem) {
			entryCount--
		}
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

	override fun reserveOutputSlot(
		promptEntry: IConsoleOutputEntry?,
		submittedInput: String?,
	): IConsoleOutputSlot {
		val slot: OutputSlot
		synchronized(clearAndSlotLock) {
			slot = OutputSlot(this, promptEntry, submittedInput, clearGeneration.get())
			if (disposed) {
				slot.markReleasedOnFx()
				return slot
			}
			pendingOperations.add(PendingOperation.ReserveSlot(slot))
		}
		if (disposed) {
			drainAndDisposePending()
			return slot
		}
		scheduleFlush()
		return slot
	}

	override fun reservePromptOutputSlot(input: String): IConsoleOutputSlot {
		val promptEntry = ConsoleOutputEntry(this, "> $input")
		val slot: OutputSlot
		synchronized(clearAndSlotLock) {
			slot = OutputSlot(this, promptEntry, input, clearGeneration.get())
			if (disposed) {
				promptEntry.dispose()
				slot.markReleasedOnFx()
				return slot
			}
			pendingOperations.add(PendingOperation.AppendPromptAndReserveSlot(promptEntry, slot))
		}
		if (disposed) {
			drainAndDisposePending()
			return slot
		}
		scheduleFlush()
		return slot
	}

	override fun <T> withOutputSlot(slot: IConsoleOutputSlot, block: () -> T): T {
		val outputSlot = slot as? OutputSlot
		if (outputSlot == null || outputSlot.owner !== this) {
			return try {
				block()
			} finally {
				slot.release()
			}
		}

		val previous = activeThreadSlot.get()
		activeThreadSlot.set(SlotBinding(outputSlot))
		return try {
			block()
		} finally {
			if (previous != null) {
				activeThreadSlot.set(previous)
			} else {
				activeThreadSlot.remove()
			}
			outputSlot.release()
		}
	}

	private fun releaseSlot(slot: OutputSlot) {
		if (slot.releaseRequested.compareAndSet(false, true)) {
			if (!disposed) {
				enqueue(PendingOperation.ReleaseSlot(slot))
			} else {
				slot.markReleasedOnFx()
			}
		}
	}

	private fun createTextEntry(
		text: String?,
		styleClass: String?,
		nodeModifier: BiConsumer<Element, Text>? = null,
		slot: OutputSlot? = activeThreadSlot.get()?.slot,
	): ConsoleOutputEntry {
		val safeText = text ?: ""
		val entry = ConsoleOutputEntry(this, safeText)
		if (disposed) {
			entry.dispose()
			return entry
		}
		enqueue(PendingOperation.Append(entry, styleClass, nodeModifier, slot))
		return entry
	}

	override fun addTextEntry(text: String?, colorHex: Int): IConsoleOutputEntry =
		createTextEntry(text, null, BiConsumer { entryNode, _ ->
			val hexColor = String.format("%06x", colorHex)
			entryNode.setAttribute("style", "color: #$hexColor")
		})

	override fun addTextEntry(text: String?): IConsoleOutputEntry =
		createTextEntry(text, null)

	override fun addErrorEntry(text: String?): IConsoleOutputEntry =
		createTextEntry(text, "entry-error")

	override fun addInputEntry(text: String?): IConsoleOutputEntry {
		val binding = activeThreadSlot.get()
		if (binding != null && !binding.initialEchoConsumed) {
			val expected = binding.slot.submittedInput
			val promptEntry = binding.slot.promptEntry
			if (
				expected != null &&
				promptEntry != null &&
				promptEntry.isValid &&
				binding.slot.reservedClearGeneration == clearGeneration.get() &&
				(text ?: "") == expected
			) {
				binding.initialEchoConsumed = true
				return promptEntry
			}
		}
		return createTextEntry("> ${text ?: ""}", "entry-input", slot = binding?.slot)
	}

	override fun clear() {
		activeThreadSlot.get()?.let { it.initialEchoConsumed = true }
		val shouldSchedule: Boolean
		synchronized(clearAndSlotLock) {
			clearGeneration.incrementAndGet()
			if (disposed) {
				shouldSchedule = false
			} else {
				pendingOperations.add(PendingOperation.Clear)
				shouldSchedule = true
			}
		}
		if (disposed) {
			drainAndDisposePending()
			return
		}
		if (shouldSchedule) {
			scheduleFlush()
		}
	}

	private sealed class DomItem {
		var prev: DomItem? = null
		var next: DomItem? = null
		var attached: Boolean = false

		class EntryItem(val entry: ConsoleOutputEntry) : DomItem()
		class SlotAnchor(val slot: OutputSlot) : DomItem()
	}

	private class OutputSlot(
		val owner: ConsoleOutput,
		val promptEntry: IConsoleOutputEntry?,
		val submittedInput: String?,
		val reservedClearGeneration: Long,
	) : IConsoleOutputSlot {
		val releaseRequested = AtomicBoolean(false)
		val anchor = DomItem.SlotAnchor(this)
		var marker: Comment? = null
		@Volatile
		var released: Boolean = false

		override fun release() {
			owner.releaseSlot(this)
		}

		fun markReleasedOnFx() {
			released = true
			marker = null
		}
	}

	private class SlotBinding(
		val slot: OutputSlot,
		var initialEchoConsumed: Boolean = false,
	)

	private sealed interface PendingOperation {
		class Append(
			val entry: ConsoleOutputEntry,
			val styleClass: String?,
			val nodeModifier: BiConsumer<Element, Text>?,
			val slot: OutputSlot?,
		) : PendingOperation

		class ReserveSlot(val slot: OutputSlot) : PendingOperation

		class AppendPromptAndReserveSlot(
			val promptEntry: ConsoleOutputEntry,
			val slot: OutputSlot,
		) : PendingOperation

		class ReleaseSlot(val slot: OutputSlot) : PendingOperation

		data object Clear : PendingOperation

		class SetFontSize(val size: Int) : PendingOperation
	}

	companion object {
		const val DEFAULT_MAX_ENTRIES = 2_000
		const val DEFAULT_MAX_BATCH_OPS = 4_000
	}
}
