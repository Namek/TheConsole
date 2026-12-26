package net.namekdev.theconsole.view.components

import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.event.Event
import javafx.event.EventHandler
import javafx.fxml.FXML
import javafx.fxml.FXMLLoader
import javafx.scene.Cursor
import javafx.scene.Scene
import javafx.scene.control.Tab
import javafx.scene.control.TabPane
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyCodeCombination
import javafx.scene.input.KeyCombination
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseButton
import javafx.scene.input.MouseEvent
import javafx.scene.layout.AnchorPane
import javafx.scene.layout.StackPane
import javafx.stage.Window
import kotlin.math.roundToInt
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.OpenSettingsEvent
import net.namekdev.theconsole.events.ResetCommandLineHandlerEvent
import net.namekdev.theconsole.events.ScriptsFolderClickEvent
import net.namekdev.theconsole.state.api.IConsoleContextManager
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor
import net.namekdev.theconsole.view.IWindowResizeHandler
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.utils.FontSizeController
import net.namekdev.theconsole.view.utils.FontSizeController.FontSizeAction

class ConsoleView : AnchorPane() {
	private lateinit var consoleContextManager: IConsoleContextManager
	private var fontSizeController = FontSizeController()
	private var windowController: IWindowController? = null
	private val resizeHandler: IWindowResizeHandler?
		get() = windowController as? IWindowResizeHandler

	@field:FXML
	lateinit var tabPane: TabPane

	@field:FXML
	lateinit var resizeHandle: StackPane

	private val combCtrlE = KeyCodeCombination(KeyCode.E, KeyCombination.CONTROL_DOWN)

	// Tracks whether a primary-button bottom-edge drag is currently active
	private var resizing = false

	private val onWindowFocusedChanged = ChangeListener<Boolean> { _, _, isFocused ->
		if (isFocused) {
			Platform.runLater { focusInput() }
		} else if (resizing) {
			resizing = false
			resizeHandler?.cancelResize()
		}
	}

	private val onSceneWindowChanged = ChangeListener<Window> { _, oldWindow, newWindow ->
		oldWindow?.focusedProperty()?.removeListener(onWindowFocusedChanged)
		if (newWindow != null) {
			newWindow.focusedProperty().addListener(onWindowFocusedChanged)
			if (newWindow.isFocused) {
				Platform.runLater { focusInput() }
			}
		}
	}

	private val onSceneChanged = ChangeListener<Scene> { _, oldScene, newScene ->
		if (oldScene != null) {
			oldScene.windowProperty().removeListener(onSceneWindowChanged)
			oldScene.window?.focusedProperty()?.removeListener(onWindowFocusedChanged)
		}
		if (newScene != null) {
			newScene.windowProperty().addListener(onSceneWindowChanged)
			if (newScene.window != null) {
				onSceneWindowChanged.changed(newScene.windowProperty(), null, newScene.window)
			}
		}
	}

	private val onSwitchTabHandler = ChangeListener<Tab> { _, _, newTab ->
		if (newTab is ConsoleTab) {
			consoleContextManager.setCurrentTabByContext(newTab.context)
			Platform.runLater { newTab.focusInput() }
		}
	}

	private val onTabCloseRequestHandler = EventHandler<Event> { evt ->
		if (tabPane.tabs.size < 2) {
			// don't close the last one!
			evt.consume()
			return@EventHandler
		}

		val tab = evt.source as ConsoleTab
		consoleContextManager.destroyContext(tab.context)
		tab.dispose()
	}

	private val onKeyPressHandler = EventHandler<KeyEvent> { evt ->
		if (evt.isControlDown && !evt.isAltDown && !evt.isMetaDown && evt.code == KeyCode.W) {
			if (tabPane.tabs.size > 1) {
				closeCurrentTab()
			}
		}

		if (evt.isControlDown && !evt.isAltDown && !evt.isMetaDown && evt.code == KeyCode.T) {
			val newTab = createTab()
			tabPane.selectionModel.select(newTab)
		}
	}

	private val onKeyPressFilter = EventHandler<KeyEvent> { evt ->
		// Open settings via Ctrl+,
		if (evt.isControlDown && !evt.isAltDown && !evt.isShiftDown && !evt.isMetaDown && evt.code == KeyCode.COMMA) {
			Events.post(OpenSettingsEvent())
			evt.consume()
			return@EventHandler
		}

		// Move between screens via Ctrl+Alt+Left/Right (previous/next)
		if (evt.isControlDown && evt.isAltDown && !evt.isShiftDown && !evt.isMetaDown) {
			val wc = windowController
			if (wc != null) {
				when (evt.code) {
					KeyCode.LEFT -> {
						if (wc.moveToPreviousScreen()) {
							evt.consume()
						}
						return@EventHandler
					}

					KeyCode.RIGHT -> {
						if (wc.moveToNextScreen()) {
							evt.consume()
						}
						return@EventHandler
					}

					else -> {}
				}
			}
		}

		// Jump to a numbered screen via Ctrl+Alt+Shift+1..9 (avoids Windows AltGr == Ctrl+Alt collision on digits)
		if (evt.isControlDown && evt.isAltDown && evt.isShiftDown && !evt.isMetaDown) {
			val wc = windowController
			if (wc != null) {
				val screenIndex = digitKeyToZeroBasedIndex(evt.code)
				if (screenIndex != null) {
					if (wc.setScreen(screenIndex)) {
						evt.consume()
					}
					return@EventHandler
				}
			}
		}

		when (FontSizeController.resolveHotkeyAction(evt)) {
			FontSizeAction.INCREASE -> {
				increaseFontSize()
				evt.consume()
			}

			FontSizeAction.DECREASE -> {
				decreaseFontSize()
				evt.consume()
			}

			FontSizeAction.RESET -> {
				resetFontSize()
				evt.consume()
			}

			FontSizeAction.NONE -> {}
		}
	}

	@JvmOverloads
	fun init(
		consoleContextManager: IConsoleContextManager,
		viewSettings: ISectionAccessor? = null,
		windowController: IWindowController? = null,
	) {
		this.consoleContextManager = consoleContextManager
		this.fontSizeController = FontSizeController(viewSettings)
		this.windowController = windowController

		val loader = FXMLLoader(javaClass.getResource("ConsoleView.fxml"))
		loader.setRoot(this)
		loader.setController(this)
		loader.load<Any>()

		stylesheets.add(javaClass.getResource("ConsoleView.css")!!.toExternalForm())

		tabPane.selectionModel.selectedItemProperty().addListener(onSwitchTabHandler)

		sceneProperty().addListener(onSceneChanged)
		if (scene != null) {
			onSceneChanged.changed(sceneProperty(), null, scene)
		}

		addEventHandler(KeyEvent.KEY_PRESSED, onKeyPressHandler)
		addEventFilter(KeyEvent.KEY_PRESSED, onKeyPressFilter)

		val btnOpenFolder = ScriptsFolderButton().apply {
			layoutY = 5.0
		}
		val btnSettings = SettingsButton().apply {
			layoutY = 5.0
		}

		val positionHeaderButtons = {
			val settingsWidth = if (btnSettings.width > 0) btnSettings.width else btnSettings.prefWidth
			val folderWidth = if (btnOpenFolder.width > 0) btnOpenFolder.width else btnOpenFolder.prefWidth
			btnSettings.layoutX = width - settingsWidth - 10
			btnOpenFolder.layoutX = btnSettings.layoutX - folderWidth - 8
		}
		widthProperty().addListener { _ -> positionHeaderButtons() }
		btnSettings.widthProperty().addListener { _ -> positionHeaderButtons() }
		btnOpenFolder.widthProperty().addListener { _ -> positionHeaderButtons() }
		children.addAll(btnOpenFolder, btnSettings)

		btnOpenFolder.addEventHandler(MouseEvent.MOUSE_CLICKED) {
			Events.post(ScriptsFolderClickEvent(btnOpenFolder))
		}
		btnSettings.addEventHandler(MouseEvent.MOUSE_CLICKED) {
			Events.post(OpenSettingsEvent())
		}

		setupBottomEdgeResize()

		addEventHandler(KeyEvent.KEY_RELEASED) { evt ->
			if (combCtrlE.match(evt)) {
				Events.post(ResetCommandLineHandlerEvent())
			}
		}
	}

	private fun setupBottomEdgeResize() {
		resizeHandle.cursor = Cursor.V_RESIZE

		resizeHandle.addEventHandler(MouseEvent.MOUSE_PRESSED) { evt ->
			if (evt.button != MouseButton.PRIMARY) return@addEventHandler
			val handler = resizeHandler

			if (evt.clickCount >= 2) {
				if (handler != null) {
					handler.resetHeight()
				} else {
					windowController?.resetHeightForCurrentScreen()
				}
				evt.consume()
				return@addEventHandler
			}

			if (handler != null) {
				resizing = handler.beginResize(evt.screenY.roundToInt())
				evt.consume()
			}
		}

		resizeHandle.addEventHandler(MouseEvent.MOUSE_DRAGGED) { evt ->
			if (!resizing) return@addEventHandler
			val handler = resizeHandler
			if (handler == null) {
				resizing = false
				return@addEventHandler
			}
			handler.updateResize(evt.screenY.roundToInt())
			evt.consume()
		}

		resizeHandle.addEventHandler(MouseEvent.MOUSE_RELEASED) { evt ->
			if (evt.button != MouseButton.PRIMARY) return@addEventHandler
			if (!resizing) return@addEventHandler
			resizing = false
			resizeHandler?.endResize(evt.screenY.roundToInt())
			evt.consume()
		}
	}

	fun createTab(): ConsoleTab {
		val tab = ConsoleTab()
		tab.setFontSize(fontSizeController.fontSize)
		val ctx = consoleContextManager.createContext(tab.consolePromptInput, tab.consoleOutput)
		tab.context = ctx

		tab.onCloseRequest = onTabCloseRequestHandler

		// determine name for new tab
		val numberedTabRegex = Regex("""tab\s*(\d+)""")
		val maxTabNumber = tabPane.tabs
			.filterIsInstance<ConsoleTab>()
			.mapNotNull { numberedTabRegex.find(it.headerText.lowercase())?.groupValues?.get(1)?.toIntOrNull() }
			.maxOrNull() ?: 0
		tab.headerText = "Tab ${maxTabNumber + 1}"

		tabPane.tabs.add(tab)

		return tab
	}

	fun closeCurrentTab() {
		val tab = tabPane.selectionModel.selectedItem as? ConsoleTab ?: return
		tabPane.tabs.remove(tab)
		consoleContextManager.destroyContext(tab.context)
		tab.dispose()
	}

	fun dispose() {
		val disposeAction = Runnable {
			if (resizing) {
				resizing = false
				resizeHandler?.cancelResize()
			}
			if (::tabPane.isInitialized) {
				for (tab in ArrayList(tabPane.tabs)) {
					if (tab is ConsoleTab) {
						tab.dispose()
					}
				}
			}
		}

		if (Platform.isFxApplicationThread()) {
			disposeAction.run()
		} else {
			try {
				Platform.runLater(disposeAction)
			} catch (_: IllegalStateException) {
			}
		}
	}

	fun focusInput() {
		val focusAction = Runnable {
			val selectedTab = tabPane.selectionModel.selectedItem
			if (selectedTab is ConsoleTab) {
				selectedTab.focusInput()
			}
		}

		if (Platform.isFxApplicationThread()) {
			focusAction.run()
		} else {
			Platform.runLater(focusAction)
		}
	}

	val fontSize: Int
		get() = fontSizeController.fontSize

	fun increaseFontSize(): Boolean {
		val changed = fontSizeController.increase()
		if (changed) {
			applyFontSizeToAllTabs()
		}
		return changed
	}

	fun decreaseFontSize(): Boolean {
		val changed = fontSizeController.decrease()
		if (changed) {
			applyFontSizeToAllTabs()
		}
		return changed
	}

	fun resetFontSize(): Boolean {
		val changed = fontSizeController.reset()
		if (changed) {
			applyFontSizeToAllTabs()
		}
		return changed
	}

	private fun applyFontSizeToAllTabs() {
		val size = fontSizeController.fontSize
		for (tab in tabPane.tabs) {
			if (tab is ConsoleTab) {
				tab.setFontSize(size)
			}
		}
	}

	companion object {
		private fun digitKeyToZeroBasedIndex(code: KeyCode?): Int? = when (code) {
			KeyCode.DIGIT1, KeyCode.NUMPAD1 -> 0
			KeyCode.DIGIT2, KeyCode.NUMPAD2 -> 1
			KeyCode.DIGIT3, KeyCode.NUMPAD3 -> 2
			KeyCode.DIGIT4, KeyCode.NUMPAD4 -> 3
			KeyCode.DIGIT5, KeyCode.NUMPAD5 -> 4
			KeyCode.DIGIT6, KeyCode.NUMPAD6 -> 5
			KeyCode.DIGIT7, KeyCode.NUMPAD7 -> 6
			KeyCode.DIGIT8, KeyCode.NUMPAD8 -> 7
			KeyCode.DIGIT9, KeyCode.NUMPAD9 -> 8
			else -> null
		}
	}
}
