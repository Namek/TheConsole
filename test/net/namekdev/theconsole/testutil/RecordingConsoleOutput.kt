package net.namekdev.theconsole.testutil

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import net.namekdev.theconsole.view.api.IConsoleOutputSlot
import net.namekdev.theconsole.view.api.ISlottedConsoleOutput

class RecordingConsoleOutput : ISlottedConsoleOutput {
	val texts = CopyOnWriteArrayList<String>()
	val errors = CopyOnWriteArrayList<String>()
	val inputs = CopyOnWriteArrayList<String>()

	private val timelineLock = Any()
	private val timelineItems = ArrayList<TimelineItem>()
	private val clearGeneration = AtomicLong(0L)
	private val activeThreadSlot = ThreadLocal<SlotBinding?>()

	/**
	 * Returns all rendered entries in exact visual order (respecting reserved output slots),
	 * formatted as `> <input>` for input entries, `ERR:<text>` for errors, or `<text>` for normal text.
	 */
	fun snapshotOrderedEntries(): List<String> = synchronized(timelineLock) {
		timelineItems.filterIsInstance<TimelineItem.Entry>().map { it.formatted() }
	}

	fun reset() {
		synchronized(timelineLock) {
			resetLocked()
		}
	}

	private fun resetLocked() {
		texts.clear()
		errors.clear()
		inputs.clear()
		val openSlots = timelineItems.filterIsInstance<TimelineItem.SlotAnchor>().filter { !it.slot.released }
		timelineItems.forEach { item ->
			if (item is TimelineItem.Entry) {
				item.entry.invalidate()
			}
		}
		timelineItems.clear()
		timelineItems.addAll(openSlots)
	}

	override fun reserveOutputSlot(
		promptEntry: IConsoleOutputEntry?,
		submittedInput: String?,
	): IConsoleOutputSlot {
		synchronized(timelineLock) {
			val slot = RecordingSlot(this, promptEntry, submittedInput, clearGeneration.get())
			timelineItems.add(slot.anchor)
			return slot
		}
	}

	override fun reservePromptOutputSlot(input: String): IConsoleOutputSlot {
		val promptEntry = RecordingEntry(input, inputs)
		synchronized(timelineLock) {
			inputs.add(input)
			val slot = RecordingSlot(this, promptEntry, input, clearGeneration.get())
			timelineItems.add(TimelineItem.Entry(Kind.INPUT, promptEntry))
			timelineItems.add(slot.anchor)
			return slot
		}
	}

	override fun <T> withOutputSlot(slot: IConsoleOutputSlot, block: () -> T): T {
		val recSlot = slot as? RecordingSlot
		if (recSlot == null || recSlot.owner !== this) {
			return try {
				block()
			} finally {
				slot.release()
			}
		}

		val previous = activeThreadSlot.get()
		activeThreadSlot.set(SlotBinding(recSlot))
		return try {
			block()
		} finally {
			if (previous != null) {
				activeThreadSlot.set(previous)
			} else {
				activeThreadSlot.remove()
			}
			recSlot.release()
		}
	}

	private fun releaseSlot(slot: RecordingSlot) {
		synchronized(timelineLock) {
			if (!slot.released) {
				slot.released = true
				timelineItems.remove(slot.anchor)
			}
		}
	}

	override fun addTextEntry(text: String?): IConsoleOutputEntry {
		val value = text ?: ""
		texts.add(value)
		return recordEntry(Kind.TEXT, value, texts)
	}

	override fun addTextEntry(text: String?, colorHex: Int): IConsoleOutputEntry =
		addTextEntry(text)

	override fun addErrorEntry(text: String?): IConsoleOutputEntry {
		val value = text ?: ""
		errors.add(value)
		return recordEntry(Kind.ERROR, value, errors)
	}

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
		val value = text ?: ""
		inputs.add(value)
		return recordEntry(Kind.INPUT, value, inputs)
	}

	override fun clear() {
		activeThreadSlot.get()?.let { it.initialEchoConsumed = true }
		synchronized(timelineLock) {
			clearGeneration.incrementAndGet()
			resetLocked()
		}
	}

	private fun recordEntry(kind: Kind, initialText: String, target: CopyOnWriteArrayList<String>): IConsoleOutputEntry {
		val entry = RecordingEntry(initialText, target)
		val slot = activeThreadSlot.get()?.slot
		synchronized(timelineLock) {
			val item = TimelineItem.Entry(kind, entry)
			val anchorIndex = if (slot != null && !slot.released) timelineItems.indexOf(slot.anchor) else -1
			if (anchorIndex >= 0) {
				timelineItems.add(anchorIndex, item)
			} else {
				timelineItems.add(item)
			}
		}
		return entry
	}

	private enum class Kind { INPUT, TEXT, ERROR }

	private sealed interface TimelineItem {
		class Entry(val kind: Kind, val entry: RecordingEntry) : TimelineItem {
			fun formatted(): String = when (kind) {
				Kind.INPUT -> "> ${entry.text.orEmpty()}"
				Kind.TEXT -> entry.text.orEmpty()
				Kind.ERROR -> "ERR:${entry.text.orEmpty()}"
			}
		}

		class SlotAnchor(val slot: RecordingSlot) : TimelineItem
	}

	private class RecordingSlot(
		val owner: RecordingConsoleOutput,
		val promptEntry: IConsoleOutputEntry?,
		val submittedInput: String?,
		val reservedClearGeneration: Long,
	) : IConsoleOutputSlot {
		val anchor = TimelineItem.SlotAnchor(this)
		@Volatile
		var released: Boolean = false

		override fun release() {
			owner.releaseSlot(this)
		}
	}

	private class SlotBinding(
		val slot: RecordingSlot,
		var initialEchoConsumed: Boolean = false,
	)

	private class RecordingEntry(
		initialText: String,
		private val target: CopyOnWriteArrayList<String>,
	) : IConsoleOutputEntry {
		@Volatile
		private var currentText: String = initialText
		@Volatile
		private var valid: Boolean = true

		override val isValid: Boolean
			get() = valid

		override var type: Int = 0
		override var text: String?
			get() = if (valid) currentText else ""
			set(value) {
				if (!valid) return
				val safe = value ?: ""
				currentText = safe
				target.add(safe)
			}

		fun invalidate() {
			valid = false
		}
	}
}
