package net.namekdev.theconsole.view.components

import java.util.regex.Pattern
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

class ConsoleView extends AnchorPane {
	IConsoleContextManager consoleContextManager
	FontSizeController fontSizeController = new FontSizeController()
	@FXML public TabPane tabPane

	val combCtrlE = new KeyCodeCombination(KeyCode.E, KeyCombination.CONTROL_DOWN)


	public new() {
	}

	def void init(IConsoleContextManager consoleContextManager) {
		init(consoleContextManager, null)
	}

	def void init(IConsoleContextManager consoleContextManager, ISectionAccessor viewSettings) {
		this.consoleContextManager = consoleContextManager
		this.fontSizeController = new FontSizeController(viewSettings)

		val loader = new FXMLLoader(getClass().getResource("ConsoleView.fxml"))
		loader.setRoot(this)
		loader.setController(this)
		loader.load()

		getStylesheets().add(getClass().getResource("ConsoleView.css").toExternalForm())

		tabPane.getSelectionModel().selectedItemProperty.addListener(onSwitchTabHandler)

		sceneProperty.addListener(onSceneChanged)
		if (scene !== null) {
			onSceneChanged.changed(sceneProperty, null, scene)
		}

		addEventHandler(KeyEvent.KEY_PRESSED, onKeyPressHandler)
		addEventFilter(KeyEvent.KEY_PRESSED, onKeyPressFilter)


		val btnOpenFolder = new ScriptsFolderButton()
		btnOpenFolder.layoutY = 5
		widthProperty.addListener [
			btnOpenFolder.layoutX = width - btnOpenFolder.width - 10
		]
		children.add(btnOpenFolder)

		btnOpenFolder.addEventHandler(MouseEvent.MOUSE_CLICKED, [
			Events.post(new ScriptsFolderClickEvent(btnOpenFolder))
		])

		addEventHandler(KeyEvent.KEY_RELEASED, [evt |
			if (combCtrlE.match(evt)) {
				Events.post(new ResetCommandLineHandlerEvent())
			}
		])
	}

	def createTab() {
		val tab = new ConsoleTab()
		tab.fontSize = fontSizeController.fontSize
		val ctx = consoleContextManager.createContext(tab.consolePromptInput, tab.consoleOutput)
		tab.context = ctx

		tab.onCloseRequest = onTabCloseRequestHandler

		// determine name for new tab
		{
			val numberedTabRegex = Pattern.compile("tab\\s*(\\d+)")
			val tabNumbers = tabPane.tabs
				.map[(it as ConsoleTab).headerText]
				.map[numberedTabRegex.matcher(it.toLowerCase)]
				.filter[it.find() && it.groupCount == 1]
				.map[it.group(1)].map[Integer.parseInt(it)]
				.sort

			val newTabNumber = if (tabNumbers.empty) 1 else tabNumbers.last + 1
			tab.headerText = "Tab " + newTabNumber
		}

		tabPane.tabs.add(tab)

		return tab
	}

	def closeCurrentTab() {
		val tab = tabPane.selectionModel.selectedItem as ConsoleTab
		tabPane.tabs.remove(tab)
		consoleContextManager.destroyContext(tab.context)
		tab.dispose()
	}

	def void focusInput() {
		val Runnable focusAction = [
			val selectedTab = tabPane.selectionModel.selectedItem
			if (selectedTab instanceof ConsoleTab) {
				selectedTab.focusInput()
			}
		]

		if (Platform.isFxApplicationThread) {
			focusAction.run()
		}
		else {
			Platform.runLater(focusAction)
		}
	}

	val ChangeListener<Boolean> onWindowFocusedChanged = [ov, wasFocused, isFocused |
		if (isFocused) {
			Platform.runLater [ focusInput() ]
		}
	]

	val ChangeListener<Window> onSceneWindowChanged = [ov, oldWindow, newWindow |
		if (oldWindow !== null) {
			oldWindow.focusedProperty.removeListener(onWindowFocusedChanged)
		}
		if (newWindow !== null) {
			newWindow.focusedProperty.addListener(onWindowFocusedChanged)
			if (newWindow.isFocused) {
				Platform.runLater [ focusInput() ]
			}
		}
	]

	val ChangeListener<Scene> onSceneChanged = [ov, oldScene, newScene |
		if (oldScene !== null) {
			oldScene.windowProperty.removeListener(onSceneWindowChanged)
			if (oldScene.window !== null) {
				oldScene.window.focusedProperty.removeListener(onWindowFocusedChanged)
			}
		}
		if (newScene !== null) {
			newScene.windowProperty.addListener(onSceneWindowChanged)
			if (newScene.window !== null) {
				onSceneWindowChanged.changed(newScene.windowProperty, null, newScene.window)
			}
		}
	]

	val ChangeListener<Tab> onSwitchTabHandler = [ov, oldTab, newTab |
		if (newTab instanceof ConsoleTab) {
			consoleContextManager.currentTabByContext = newTab.context

			Platform.runLater[ newTab.focusInput() ]
		}
	]

	val EventHandler<Event> onTabCloseRequestHandler = [evt|
		if (tabPane.tabs.size < 2) {
			// don't close the last one!
			evt.consume()
			return
		}

		val tab = evt.source as ConsoleTab
		consoleContextManager.destroyContext(tab.context)
	]

	val EventHandler<KeyEvent> onKeyPressHandler = [evt|
		if (evt.controlDown && evt.code == KeyCode.W) {
			if (tabPane.tabs.length > 1) {
				closeCurrentTab()
			}
		}

		if (evt.controlDown && evt.code == KeyCode.T) {
			val newTab = createTab()
			tabPane.selectionModel.select(newTab)
		}
	]

	def int getFontSize() {
		return fontSizeController.fontSize
	}

	def boolean increaseFontSize() {
		val changed = fontSizeController.increase()
		if (changed) {
			applyFontSizeToAllTabs()
		}
		return changed
	}

	def boolean decreaseFontSize() {
		val changed = fontSizeController.decrease()
		if (changed) {
			applyFontSizeToAllTabs()
		}
		return changed
	}

	def boolean resetFontSize() {
		val changed = fontSizeController.reset()
		if (changed) {
			applyFontSizeToAllTabs()
		}
		return changed
	}

	def private void applyFontSizeToAllTabs() {
		val fontSize = fontSizeController.fontSize
		for (tab : tabPane.tabs) {
			if (tab instanceof ConsoleTab) {
				tab.fontSize = fontSize
			}
		}
	}

	val EventHandler<KeyEvent> onKeyPressFilter = [evt |
		switch (FontSizeController.resolveHotkeyAction(evt)) {
			case FontSizeAction.INCREASE: {
				increaseFontSize()
				evt.consume()
			}
			case FontSizeAction.DECREASE: {
				decreaseFontSize()
				evt.consume()
			}
			case FontSizeAction.RESET: {
				resetFontSize()
				evt.consume()
			}
			default: {
			}
		}
	]
}