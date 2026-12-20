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
class WebViewSelectionToClipboard {
	val WebView web
	var Runnable onTextCopiedHandler
	var String lastCopiedText = null

	new(WebView web, Runnable onTextCopiedHandler) {
		this.web = web
		web.addEventFilter(MouseEvent.MOUSE_RELEASED, onMouseReleasedHandler)
		this.onTextCopiedHandler = onTextCopiedHandler
	}

	def void dispose() {
		web.removeEventFilter(MouseEvent.MOUSE_RELEASED, onMouseReleasedHandler)
		this.onTextCopiedHandler = null
	}

	private def void copySelectedTextToClipboard() {
		Platform.runLater [
			val script = 'window.getSelection().toString()'
			val text = web.engine.executeScript(script) as String
			val textToCopy = if (text !== null) text.trim else null

			if (textToCopy !== null && !textToCopy.equals("") && !textToCopy.equals(lastCopiedText)) {
				val content = new ClipboardContent()
				content.putString(textToCopy)
				Clipboard.systemClipboard.setContent(content)
				lastCopiedText = textToCopy
				if (onTextCopiedHandler !== null) {
					onTextCopiedHandler.run()
				}
			}
		]
	}

	val EventHandler<MouseEvent> onMouseReleasedHandler = [
		copySelectedTextToClipboard()
	]
}