package net.namekdev.theconsole.view.utils

import javafx.application.Platform
import javafx.event.EventHandler
import javafx.scene.input.Clipboard
import javafx.scene.input.ClipboardContent
import javafx.scene.input.MouseEvent
import javafx.scene.web.WebView

/**
 * This util listens for mouse events to copy selected text when mouse up event comes in.
 */
class WebViewSelectionToClipboard(
	private val web: WebView,
	private var onTextCopiedHandler: Runnable?,
) {
	private var lastCopiedText: String? = null

	private val onMouseReleasedHandler = EventHandler<MouseEvent> {
		copySelectedTextToClipboard()
	}

	init {
		web.addEventFilter(MouseEvent.MOUSE_RELEASED, onMouseReleasedHandler)
	}

	fun dispose() {
		web.removeEventFilter(MouseEvent.MOUSE_RELEASED, onMouseReleasedHandler)
		onTextCopiedHandler = null
	}

	private fun copySelectedTextToClipboard() {
		Platform.runLater {
			val text = web.engine.executeScript("window.getSelection().toString()") as? String
			val textToCopy = text?.trim()

			if (!textToCopy.isNullOrEmpty() && textToCopy != lastCopiedText) {
				val content = ClipboardContent()
				content.putString(textToCopy)
				Clipboard.getSystemClipboard().setContent(content)
				lastCopiedText = textToCopy
				onTextCopiedHandler?.run()
			}
		}
	}
}
