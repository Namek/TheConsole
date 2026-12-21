package net.namekdev.theconsole.view.components

import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.event.Event
import javafx.event.EventHandler
import javafx.fxml.FXML
import javafx.fxml.FXMLLoader
import javafx.scene.Scene
import javafx.scene.control.Tab
import javafx.scene.control.TabPane
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyCodeCombination
import javafx.scene.input.KeyCombination
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseEvent
import javafx.scene.layout.AnchorPane
import javafx.stage.Window
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.ResetCommandLineHandlerEvent
import net.namekdev.theconsole.events.ScriptsFolderClickEvent
import net.namekdev.theconsole.state.api.IConsoleContextManager
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor
import net.namekdev.theconsole.view.utils.FontSizeController
import net.namekdev.theconsole.view.utils.FontSizeController.FontSizeAction

class ConsoleView : AnchorPane() {
	private lateinit var consoleContextManager: IConsoleContextManager
	private var fontSizeController = FontSizeController()

	@field:FXML
	lateinit var tabPane: TabPane

	private val combCtrlE = KeyCodeCombination(KeyCode.E, KeyCombination.CONTROL_DOWN)

	private val onWindowFocusedChanged = ChangeListener<Boolean> { _, _, isFocused ->
		if (isFocused) {
			Platform.runLater { focusInput() }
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
		if (evt.isControlDown && evt.code == KeyCode.W) {
			if (tabPane.tabs.size > 1) {
				closeCurrentTab()
			}
		}

		if (evt.isControlDown && evt.code == KeyCode.T) {
			val newTab = createTab()
			tabPane.selectionModel.select(newTab)
		}
	}

	private val onKeyPressFilter = EventHandler<KeyEvent> { evt ->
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
	fun init(consoleContextManager: IConsoleContextManager, viewSettings: ISectionAccessor? = null) {
		this.consoleContextManager = consoleContextManager
		this.fontSizeController = FontSizeController(viewSettings)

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
		widthProperty().addListener { _ ->
			btnOpenFolder.layoutX = width - btnOpenFolder.width - 10
		}
		children.add(btnOpenFolder)

		btnOpenFolder.addEventHandler(MouseEvent.MOUSE_CLICKED) {
			Events.post(ScriptsFolderClickEvent(btnOpenFolder))
		}

		addEventHandler(KeyEvent.KEY_RELEASED) { evt ->
			if (combCtrlE.match(evt)) {
				Events.post(ResetCommandLineHandlerEvent())
			}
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
}
