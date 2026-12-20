package net.namekdev.theconsole.view.components

import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.event.Event
import javafx.event.EventHandler
import javafx.fxml.FXML
import javafx.fxml.FXMLLoader
import javafx.scene.Scene
import javafx.scene.control.TextField
import javafx.scene.input.DragEvent
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseEvent
import javafx.scene.layout.BorderPane
import javafx.scene.web.WebView
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.view.api.IConsolePromptInput
import net.namekdev.theconsole.view.utils.TextFieldCaretWatcher
import net.namekdev.theconsole.view.utils.WebViewSelectionToClipboard

class ConsoleTab extends RenamableTab {
	package var IConsoleContext context
	public val ConsoleOutput consoleOutput

	@FXML private BorderPane pane
	@FXML private WebView webView
	@FXML private TextField promptInput

	var EventHandler<KeyEvent> keyPressHandler
	var ChangeListener<Scene> pendingSceneFocusListener
	val TextFieldCaretWatcher promptInputCaretWatcher
	val WebViewSelectionToClipboard webViewSelectionWatcher


	new() {
		val tabLoader = new FXMLLoader(getClass().getResource("ConsoleTab.fxml"))
		tabLoader.controller = this
		this.content = tabLoader.load()

		pane.getStylesheets().add(getClass().getResource("ConsoleTab.css").toExternalForm())

		consoleOutput = new ConsoleOutput(webView)

		// Intercept TAB before TextField's InputMap handles focus traversal
		promptInput.addEventFilter(KeyEvent.KEY_PRESSED, new EventHandler<KeyEvent>() {
			override handle(KeyEvent event) {
				if (event.code == KeyCode.TAB) {
					try {
						if (!event.controlDown && !event.altDown && !event.metaDown && keyPressHandler !== null) {
							keyPressHandler.handle(event)
						}
					}
					finally {
						event.consume()
					}
				}
			}
		})

		promptInput.onKeyPressed = new EventHandler<KeyEvent>() {
			override handle(KeyEvent event) {
				if (keyPressHandler !== null) {
					keyPressHandler.handle(event)
				}
			}
		}

		promptInputCaretWatcher = new TextFieldCaretWatcher(promptInput)
		webViewSelectionWatcher = new WebViewSelectionToClipboard(webView, null)

		// Return focus to promptInput after clicking output, selecting text, or dragging the scrollbar
		webView.addEventFilter(MouseEvent.MOUSE_RELEASED, onWebViewInteractionFinished)
		webView.addEventFilter(DragEvent.DRAG_DONE, onWebViewInteractionFinished)
	}

	val EventHandler<Event> onWebViewInteractionFinished = [
		Platform.runLater [
			if (selected) {
				focusInput()
			}
		]
	]

	def void dispose() {
		clearPendingSceneFocusListener()
		webView.removeEventFilter(MouseEvent.MOUSE_RELEASED, onWebViewInteractionFinished)
		webView.removeEventFilter(DragEvent.DRAG_DONE, onWebViewInteractionFinished)
		promptInputCaretWatcher.dispose()
		webViewSelectionWatcher.dispose()
	}

	def void focusInput() {
		val Runnable focusAction = [
			if (promptInput.scene !== null) {
				clearPendingSceneFocusListener()
				promptInput.requestFocus()
			}
			else if (pendingSceneFocusListener === null) {
				pendingSceneFocusListener = [ov, oldScene, newScene |
					if (newScene !== null) {
						clearPendingSceneFocusListener()
						Platform.runLater [
							if (selected) {
								promptInput.requestFocus()
							}
						]
					}
				]
				promptInput.sceneProperty.addListener(pendingSceneFocusListener)
			}
		]

		if (Platform.isFxApplicationThread) {
			focusAction.run()
		}
		else {
			Platform.runLater(focusAction)
		}
	}

	def private void clearPendingSceneFocusListener() {
		if (pendingSceneFocusListener !== null) {
			promptInput.sceneProperty.removeListener(pendingSceneFocusListener)
			pendingSceneFocusListener = null
		}
	}

	def void setFontSize(int fontSize) {
		val Runnable applyPromptStyle = [
			promptInput.style = "-fx-font-size: " + fontSize + "px;"
		]

		if (Platform.isFxApplicationThread) {
			applyPromptStyle.run()
		}
		else {
			Platform.runLater(applyPromptStyle)
		}

		consoleOutput.fontSize = fontSize
	}


	public val consolePromptInput = new IConsolePromptInput {
		volatile var boolean hasTextToSet = false
		volatile var boolean hasCursorPosToSet = false
		var String tmpTextToSet
		var int tmpCursorPosToSet

		override getText() {
			return if (hasTextToSet) tmpTextToSet else promptInput.text
		}

		override setText(String text) {
			hasTextToSet = true
			tmpTextToSet = text

			Platform.runLater [
				promptInput.text = text
				hasTextToSet = false
				tmpTextToSet = null
			]
		}

		override getCursorPosition() {
			return if (hasCursorPosToSet) tmpCursorPosToSet else promptInput.caretPosition
		}

		override setCursorPosition(int pos) {
			hasCursorPosToSet = true
			tmpCursorPosToSet = pos

			Platform.runLater [
				promptInput.positionCaret(pos)
				hasCursorPosToSet = false
				tmpCursorPosToSet = -1
			]
		}

		override setKeyPressHandler(EventHandler<KeyEvent> handler) {
			keyPressHandler = handler
		}
	}
}