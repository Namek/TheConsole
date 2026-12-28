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
import net.namekdev.theconsole.view.api.IObservablePromptInput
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

	@Volatile
	private var keyPressHandler: EventHandler<KeyEvent>? = null
	@Volatile
	private var inputChangeListener: Runnable? = null
	private var pendingSceneFocusListener: ChangeListener<Scene>? = null
	private val promptInputCaretWatcher: TextFieldCaretWatcher
	private val webViewSelectionWatcher: WebViewSelectionToClipboard

	private val promptStateLock = Any()
	private var latestText: String = ""
	private var latestCaretPos: Int = 0
	private var pendingTextSeq: Long = 0L
	private var pendingCaretSeq: Long = 0L
	private var hasPendingText: Boolean = false
	private var hasPendingCaret: Boolean = false
	private var pendingTextValue: String = ""
	private var pendingCaretValue: Int = 0

	private val promptTextListener = ChangeListener<String> { _, _, newText ->
		synchronized(promptStateLock) {
			latestText = newText.orEmpty()
		}
		inputChangeListener?.run()
	}

	private val promptCaretListener = ChangeListener<Number> { _, _, newPos ->
		synchronized(promptStateLock) {
			latestCaretPos = newPos?.toInt() ?: 0
		}
		inputChangeListener?.run()
	}

	private val onWebViewInteractionFinished = EventHandler<Event> {
		Platform.runLater {
			if (isSelected) {
				focusInput()
			}
		}
	}

	val consolePromptInput: IConsolePromptInput = object : IObservablePromptInput {
		override var text: String?
			get() = if (Platform.isFxApplicationThread()) {
				synchronized(promptStateLock) {
					if (hasPendingText) pendingTextValue else promptInput.text.orEmpty()
				}
			} else {
				synchronized(promptStateLock) {
					if (hasPendingText) pendingTextValue else latestText
				}
			}
			set(value) {
				val safeValue = value ?: ""
				val seq = synchronized(promptStateLock) {
					pendingTextSeq++
					hasPendingText = true
					pendingTextValue = safeValue
					latestText = safeValue
					pendingTextSeq
				}

				val applyOnFx = Runnable {
					val textToApply = synchronized(promptStateLock) {
						if (pendingTextSeq != seq) return@Runnable
						hasPendingText = false
						pendingTextValue
					}
					promptInput.text = textToApply
				}

				if (Platform.isFxApplicationThread()) {
					applyOnFx.run()
				} else {
					Platform.runLater(applyOnFx)
				}
			}

		override var cursorPosition: Int
			get() = if (Platform.isFxApplicationThread()) {
				synchronized(promptStateLock) {
					if (hasPendingCaret) pendingCaretValue else promptInput.caretPosition
				}
			} else {
				synchronized(promptStateLock) {
					if (hasPendingCaret) pendingCaretValue else latestCaretPos
				}
			}
			set(pos) {
				val seq = synchronized(promptStateLock) {
					pendingCaretSeq++
					hasPendingCaret = true
					pendingCaretValue = pos
					latestCaretPos = pos
					pendingCaretSeq
				}

				val applyOnFx = Runnable {
					val posToApply = synchronized(promptStateLock) {
						if (pendingCaretSeq != seq) return@Runnable
						hasPendingCaret = false
						pendingCaretValue
					}
					val textLen = promptInput.text.orEmpty().length
					promptInput.positionCaret(posToApply.coerceIn(0, textLen))
					val actualCaret = promptInput.caretPosition
					synchronized(promptStateLock) {
						if (pendingCaretSeq == seq && !hasPendingCaret) {
							latestCaretPos = actualCaret
						}
					}
				}

				if (Platform.isFxApplicationThread()) {
					applyOnFx.run()
				} else {
					Platform.runLater(applyOnFx)
				}
			}

		override fun setKeyPressHandler(handler: EventHandler<KeyEvent>?) {
			keyPressHandler = handler
		}

		override fun setInputChangeListener(listener: Runnable?) {
			inputChangeListener = listener
		}
	}

	init {
		val tabLoader = FXMLLoader(javaClass.getResource("ConsoleTab.fxml"))
		tabLoader.setController(this)
		content = tabLoader.load<Node>()

		pane.stylesheets.add(javaClass.getResource("ConsoleTab.css")!!.toExternalForm())

		consoleOutput = ConsoleOutput(webView)

		synchronized(promptStateLock) {
			latestText = promptInput.text.orEmpty()
			latestCaretPos = promptInput.caretPosition
		}
		promptInput.textProperty().addListener(promptTextListener)
		promptInput.caretPositionProperty().addListener(promptCaretListener)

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
		inputChangeListener = null
		promptInput.textProperty().removeListener(promptTextListener)
		promptInput.caretPositionProperty().removeListener(promptCaretListener)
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
