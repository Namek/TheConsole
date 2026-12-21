package net.namekdev.theconsole.view.components

import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.event.Event
import javafx.event.EventHandler
import javafx.fxml.FXML
import javafx.fxml.FXMLLoader
import javafx.scene.Node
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

class ConsoleTab : RenamableTab() {
	internal lateinit var context: IConsoleContext
	val consoleOutput: ConsoleOutput

	@field:FXML
	private lateinit var pane: BorderPane
	@field:FXML
	private lateinit var webView: WebView
	@field:FXML
	private lateinit var promptInput: TextField

	private var keyPressHandler: EventHandler<KeyEvent>? = null
	private var pendingSceneFocusListener: ChangeListener<Scene>? = null
	private val promptInputCaretWatcher: TextFieldCaretWatcher
	private val webViewSelectionWatcher: WebViewSelectionToClipboard

	private val onWebViewInteractionFinished = EventHandler<Event> {
		Platform.runLater {
			if (isSelected) {
				focusInput()
			}
		}
	}

	val consolePromptInput: IConsolePromptInput = object : IConsolePromptInput {
		@Volatile
		private var hasTextToSet = false
		@Volatile
		private var hasCursorPosToSet = false
		private var tmpTextToSet: String? = null
		private var tmpCursorPosToSet = 0

		override var text: String?
			get() = if (hasTextToSet) tmpTextToSet.orEmpty() else promptInput.text.orEmpty()
			set(value) {
				val safeValue = value ?: ""
				hasTextToSet = true
				tmpTextToSet = safeValue

				Platform.runLater {
					promptInput.text = safeValue
					hasTextToSet = false
					tmpTextToSet = null
				}
			}

		override var cursorPosition: Int
			get() = if (hasCursorPosToSet) tmpCursorPosToSet else promptInput.caretPosition
			set(pos) {
				hasCursorPosToSet = true
				tmpCursorPosToSet = pos

				Platform.runLater {
					promptInput.positionCaret(pos)
					hasCursorPosToSet = false
					tmpCursorPosToSet = -1
				}
			}

		override fun setKeyPressHandler(handler: EventHandler<KeyEvent>?) {
			keyPressHandler = handler
		}
	}

	init {
		val tabLoader = FXMLLoader(javaClass.getResource("ConsoleTab.fxml"))
		tabLoader.setController(this)
		content = tabLoader.load<Node>()

		pane.stylesheets.add(javaClass.getResource("ConsoleTab.css")!!.toExternalForm())

		consoleOutput = ConsoleOutput(webView)

		// Intercept TAB before TextField's InputMap handles focus traversal
		promptInput.addEventFilter(KeyEvent.KEY_PRESSED) { event ->
			if (event.code == KeyCode.TAB) {
				try {
					if (!event.isControlDown && !event.isAltDown && !event.isMetaDown) {
						keyPressHandler?.handle(event)
					}
				} finally {
					event.consume()
				}
			}
		}

		promptInput.onKeyPressed = EventHandler { event ->
			keyPressHandler?.handle(event)
		}

		promptInputCaretWatcher = TextFieldCaretWatcher(promptInput)
		webViewSelectionWatcher = WebViewSelectionToClipboard(webView, null)

		// Return focus to promptInput after clicking output, selecting text, or dragging the scrollbar
		webView.addEventFilter(MouseEvent.MOUSE_RELEASED, onWebViewInteractionFinished)
		webView.addEventFilter(DragEvent.DRAG_DONE, onWebViewInteractionFinished)
	}

	fun dispose() {
		clearPendingSceneFocusListener()
		webView.removeEventFilter(MouseEvent.MOUSE_RELEASED, onWebViewInteractionFinished)
		webView.removeEventFilter(DragEvent.DRAG_DONE, onWebViewInteractionFinished)
		promptInputCaretWatcher.dispose()
		webViewSelectionWatcher.dispose()
		consoleOutput.dispose()
	}

	fun focusInput() {
		val focusAction = Runnable {
			if (promptInput.scene != null) {
				clearPendingSceneFocusListener()
				promptInput.requestFocus()
			} else if (pendingSceneFocusListener == null) {
				pendingSceneFocusListener = ChangeListener { _, _, newScene ->
					if (newScene != null) {
						clearPendingSceneFocusListener()
						Platform.runLater {
							if (isSelected) {
								promptInput.requestFocus()
							}
						}
					}
				}
				promptInput.sceneProperty().addListener(pendingSceneFocusListener)
			}
		}

		if (Platform.isFxApplicationThread()) {
			focusAction.run()
		} else {
			Platform.runLater(focusAction)
		}
	}

	private fun clearPendingSceneFocusListener() {
		pendingSceneFocusListener?.let {
			promptInput.sceneProperty().removeListener(it)
			pendingSceneFocusListener = null
		}
	}

	fun setFontSize(fontSize: Int) {
		val applyPromptStyle = Runnable {
			promptInput.style = "-fx-font-size: ${fontSize}px;"
		}

		if (Platform.isFxApplicationThread()) {
			applyPromptStyle.run()
		} else {
			Platform.runLater(applyPromptStyle)
		}

		consoleOutput.fontSize = fontSize
	}
}
