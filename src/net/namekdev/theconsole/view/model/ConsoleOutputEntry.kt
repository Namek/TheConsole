package net.namekdev.theconsole.view.model

import java.util.concurrent.atomic.AtomicBoolean
import javafx.application.Platform
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import net.namekdev.theconsole.view.components.ConsoleOutput
import org.w3c.dom.Element
import org.w3c.dom.Text

class ConsoleOutputEntry @JvmOverloads constructor(
	private val consoleOutput: ConsoleOutput,
	initialText: String = "",
) : IConsoleOutputEntry {
	@JvmField
	var entryNode: Element? = null
	@JvmField
	@Volatile
	var textNode: Text? = null

	@Volatile
	private var cachedText: String = initialText
	@Volatile
	private var isDisposed = false
	private var lastRenderedText: String? = null
	private val domUpdateScheduled = AtomicBoolean(false)
	private val applyDomUpdateRunnable = Runnable { applyScheduledDomUpdate() }
	override var type: Int = 0

	override val isValid: Boolean
		get() = !isDisposed

	internal val currentText: String
		get() = cachedText

	internal fun attachDomNodes(entryNode: Element, textNode: Text, renderedText: String) {
		this.entryNode = entryNode
		this.lastRenderedText = renderedText
		this.textNode = textNode
		val latestText = cachedText
		if (latestText != renderedText) {
			textNode.textContent = latestText
			this.lastRenderedText = latestText
		}
	}

	override var text: String?
		get() {
			if (isDisposed) return ""
			val node = textNode
			return if (node != null && Platform.isFxApplicationThread()) {
				node.textContent ?: cachedText
			} else {
				cachedText
			}
		}
		set(value) {
			if (isDisposed) return
			val safeValue = value ?: ""
			cachedText = safeValue

			if (textNode != null) {
				if (Platform.isFxApplicationThread()) {
					applyDomUpdateOnFxThread()
				} else {
					scheduleDomUpdate()
				}
			}
		}

	private fun scheduleDomUpdate() {
		if (domUpdateScheduled.compareAndSet(false, true)) {
			Platform.runLater(applyDomUpdateRunnable)
		}
	}

	private fun applyScheduledDomUpdate() {
		// Clear scheduled flag before reading volatile cachedText (Dekker ordering):
		// any concurrent background write to cachedText that misses the read below is
		// guaranteed to observe domUpdateScheduled == false and schedule a follow-up pulse.
		domUpdateScheduled.set(false)
		applyDomUpdateOnFxThread()
	}

	private fun applyDomUpdateOnFxThread() {
		if (isDisposed) return
		val node = textNode ?: return
		val latestText = cachedText
		if (latestText == lastRenderedText) return

		val shouldScroll = consoleOutput.isScrolledToBottom()
		node.textContent = latestText
		lastRenderedText = latestText
		if (shouldScroll) {
			consoleOutput.scrollToBottom()
		}
	}

	fun dispose() {
		isDisposed = true
		entryNode = null
		textNode = null
		lastRenderedText = null
	}
}
