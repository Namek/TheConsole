package net.namekdev.theconsole.view.settings

import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.Scene
import javafx.scene.control.Button
import javafx.scene.control.ComboBox
import javafx.scene.control.Label
import javafx.scene.control.ListCell
import javafx.scene.control.RadioButton
import javafx.scene.control.Slider
import javafx.scene.control.ToggleGroup
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseButton
import javafx.scene.layout.BorderPane
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.Region
import javafx.scene.layout.VBox
import javafx.stage.Screen
import javafx.stage.Stage
import javafx.stage.StageStyle
import kotlin.math.abs
import kotlin.math.roundToInt
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.AppIcons
import net.namekdev.theconsole.view.ConsoleAppWindowController
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.hotkey.GlobalHotkey
import net.namekdev.theconsole.view.hotkey.HotkeyKeyMapper
import net.namekdev.theconsole.view.screen.ChosenScreenFallback
import net.namekdev.theconsole.view.screen.CursorVisibleBehavior
import net.namekdev.theconsole.view.screen.ScreenInfo
import net.namekdev.theconsole.view.screen.ScreenLayoutCalculator
import net.namekdev.theconsole.view.screen.ScreenMatcher
import net.namekdev.theconsole.view.screen.ScreenMode
import net.namekdev.theconsole.view.utils.WindowSettingsController

class SettingsWindow(
	private val windowSettings: WindowSettingsController,
	private val windowController: IWindowController,
	private val onShowingChanged: (Boolean) -> Unit = {},
	private val onHotkeyCaptureChanged: (Boolean) -> Unit = {},
) {
	private data class ScreenSnapshot(
		val screens: List<ScreenInfo>,
		val current: ScreenInfo?,
	)

	@Volatile
	private var stage: Stage? = null
	private val settingsSubscription = AtomicReference<AutoCloseable?>(null)
	private var syncingUi = false
	private var capturingHotkey = false
	private var lastAppliedHeightPct = (ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO * 100.0).roundToInt()
	private var lastAppliedOpacityPct = (WindowSettingsController.DEFAULT_OPACITY * 100.0f).roundToInt()
	private var heightDragScreen: ScreenInfo? = null
	private var selfUpdatingSlider = false
	private var suppressNextFocusRefresh = false
	private var lastShowNanos = 0L
	@Volatile
	private var stageShowing = false

	// Custom title bar drag state
	private var dragOffsetX = 0.0
	private var dragOffsetY = 0.0

	// Controls synced with state
	private lateinit var modeCursorRadio: RadioButton
	private lateinit var modePrimaryRadio: RadioButton
	private lateinit var modeChosenRadio: RadioButton

	private lateinit var cursorOptionsBox: VBox
	private lateinit var strictToggleRadio: RadioButton
	private lateinit var summonOrHideRadio: RadioButton

	private lateinit var chosenOptionsBox: VBox
	private lateinit var chosenScreenCombo: ComboBox<ScreenInfo>
	private lateinit var refreshScreensButton: Button
	private lateinit var chosenDisconnectedLabel: Label
	private lateinit var fallbackCombo: ComboBox<ChosenScreenFallback>

	private lateinit var heightScreenLabel: Label
	private lateinit var heightSlider: Slider
	private lateinit var heightValueLabel: Label

	private lateinit var opacitySlider: Slider
	private lateinit var opacityValueLabel: Label

	private lateinit var hotkeyBadgeLabel: Label
	private lateinit var hotkeyChangeButton: Button
	private lateinit var hotkeyHintLabel: Label

	val isShowing: Boolean
		get() = stage?.isShowing == true

	fun show() {
		val action = Runnable {
			val snapshot = captureScreenSnapshot()
			val existing = stage
			if (existing != null) {
				refreshFromState(snapshot)
				fitStageToContent(existing)
				if (!existing.isShowing) {
					positionOnCurrentScreen(existing, snapshot)
					suppressNextFocusRefresh = true
					lastShowNanos = System.nanoTime()
					existing.show()
					stageShowing = true
					fitStageToContent(existing)
					positionOnCurrentScreen(existing, snapshot)
					onShowingChanged(true)
				} else {
					suppressNextFocusRefresh = true
					lastShowNanos = System.nanoTime()
				}
				existing.toFront()
				existing.requestFocus()
				return@Runnable
			}

			val created = buildStage()
			stage = created
			settingsSubscription.getAndSet(
				windowSettings.addChangeListener {
					if (selfUpdatingSlider || !stageShowing) return@addChangeListener
					Platform.runLater {
						val s = stage
						if (s != null && s.isShowing && !syncingUi && !heightSlider.isValueChanging && !opacitySlider.isValueChanging) {
							refreshFromState()
						}
					}
				}
			)?.let { previous ->
				try {
					previous.close()
				} catch (_: Exception) {
				}
			}
			refreshFromState(snapshot)
			fitStageToContent(created)
			positionOnCurrentScreen(created, snapshot)
			suppressNextFocusRefresh = true
			lastShowNanos = System.nanoTime()
			created.show()
			stageShowing = true
			fitStageToContent(created)
			positionOnCurrentScreen(created, snapshot)
			onShowingChanged(true)
			created.toFront()
			created.requestFocus()
		}

		if (Platform.isFxApplicationThread()) {
			action.run()
		} else {
			Platform.runLater(action)
		}
	}

	fun close() {
		val action = Runnable {
			stopHotkeyCapture()
			stage?.close()
		}
		if (Platform.isFxApplicationThread()) {
			action.run()
		} else {
			try {
				Platform.runLater(action)
			} catch (_: IllegalStateException) {
			}
		}
	}

	fun dispose() {
		stageShowing = false
		settingsSubscription.getAndSet(null)?.let {
			try {
				it.close()
			} catch (_: Exception) {
			}
		}
		val disposeStageOnFx = Runnable {
			stopHotkeyCapture()
			val currentStage = stage
			stage = null
			currentStage?.close()
		}
		if (Platform.isFxApplicationThread()) {
			disposeStageOnFx.run()
		} else {
			try {
				Platform.runLater(disposeStageOnFx)
			} catch (_: IllegalStateException) {
				stage = null
			}
		}
	}

	private fun buildStage(): Stage {
		val newStage = Stage(StageStyle.UNDECORATED).apply {
			title = WINDOW_TITLE
			AppIcons.fxWindowIcons().takeIf { it.isNotEmpty() }?.let { icons.setAll(it) }
			isAlwaysOnTop = true
			isResizable = false
		}

		val root = BorderPane().apply {
			styleClass.add("settings-root")
			prefWidth = WINDOW_WIDTH
			minWidth = WINDOW_WIDTH
			maxWidth = WINDOW_WIDTH
		}

		root.top = buildHeader(newStage)
		root.center = buildContent()
		root.bottom = buildFooter()

		val scene = Scene(root)
		javaClass.getResource("SettingsWindow.css")?.toExternalForm()?.let {
			scene.stylesheets.add(it)
		}

		scene.addEventFilter(KeyEvent.KEY_PRESSED) { evt ->
			if (capturingHotkey) {
				handleHotkeyCaptureKey(evt)
				evt.consume()
			} else if (evt.code == KeyCode.ESCAPE) {
				newStage.close()
				evt.consume()
			}
		}

		newStage.scene = scene
		newStage.focusedProperty().addListener { _, _, isFocused ->
			if (!isFocused) {
				stopHotkeyCapture()
				return@addListener
			}
			if (suppressNextFocusRefresh) {
				suppressNextFocusRefresh = false
				if (System.nanoTime() - lastShowNanos < SHOW_FOCUS_SUPPRESS_WINDOW_NANOS) {
					return@addListener
				}
			}
			if (!syncingUi) {
				refreshFromState()
			}
		}
		newStage.setOnHidden {
			stageShowing = false
			heightDragScreen = null
			stopHotkeyCapture()
			onShowingChanged(false)
		}

		return newStage
	}

	private fun buildHeader(targetStage: Stage): HBox {
		val title = Label(WINDOW_TITLE).apply {
			styleClass.add("settings-title")
		}

		val spacer = Region().apply {
			HBox.setHgrow(this, Priority.ALWAYS)
		}

		val closeBtn = Button("×").apply {
			styleClass.add("window-close-btn")
			isFocusTraversable = false
			setOnAction { targetStage.close() }
		}

		return HBox(10.0, title, spacer, closeBtn).apply {
			styleClass.add("settings-header")
			alignment = Pos.CENTER_LEFT
			setOnMousePressed { evt ->
				if (evt.button == MouseButton.PRIMARY) {
					dragOffsetX = evt.screenX - targetStage.x
					dragOffsetY = evt.screenY - targetStage.y
				}
			}
			setOnMouseDragged { evt ->
				if (evt.button == MouseButton.PRIMARY) {
					targetStage.x = evt.screenX - dragOffsetX
					targetStage.y = evt.screenY - dragOffsetY
				}
			}
		}
	}

	private fun buildContent(): VBox {
		return VBox(10.0, buildDisplaySection(), buildWindowSizeSection(), buildHotkeySection()).apply {
			padding = Insets(12.0, 16.0, 12.0, 16.0)
		}
	}

	private fun buildDisplaySection(): VBox {
		val sectionTitle = Label("DISPLAY & MULTI-SCREEN").apply {
			styleClass.add("section-title")
		}

		val modeGroup = ToggleGroup()
		modeCursorRadio = createRadio(modeGroup)
		modePrimaryRadio = createRadio(modeGroup)
		modeChosenRadio = createRadio(modeGroup)

		val modeCursorRow = radioOptionRow(
			modeCursorRadio,
			"Follow mouse cursor",
			"Opens on the monitor where your mouse cursor currently is.",
		)
		val modePrimaryRow = radioOptionRow(
			modePrimaryRadio,
			"Primary screen",
			"Always opens on your operating system's primary monitor.",
		)
		val modeChosenRow = radioOptionRow(
			modeChosenRadio,
			"Chosen screen",
			"Always opens on a specific monitor you pick below.",
		)

		modeGroup.selectedToggleProperty().addListener { _, _, newToggle ->
			if (syncingUi || newToggle == null) return@addListener
			val mode = when (newToggle) {
				modeCursorRadio -> ScreenMode.CURSOR
				modePrimaryRadio -> ScreenMode.PRIMARY
				modeChosenRadio -> ScreenMode.CHOSEN
				else -> return@addListener
			}
			windowSettings.setScreenMode(mode)
			val snapshot = if (mode == ScreenMode.CHOSEN) captureScreenSnapshot() else null
			if (mode == ScreenMode.CHOSEN && windowSettings.chosenScreen == null) {
				val initial = snapshot?.current ?: snapshot?.screens?.firstOrNull()
				if (initial != null) {
					windowSettings.setChosenScreen(initial.fingerprint)
				}
			}
			updateConditionalVisibility()
			if (snapshot != null) {
				refreshChosenScreenControls(snapshot.screens)
			} else {
				refreshChosenScreenControls()
			}
			stage?.let { fitStageToContent(it) }
			if (mode == ScreenMode.PRIMARY) {
				windowController.moveToPrimaryScreen()
			} else if (mode == ScreenMode.CHOSEN) {
				val matched = ScreenMatcher.findMatch(windowSettings.chosenScreen, snapshot!!.screens)
				if (matched != null) {
					windowController.setScreen(matched.index)
				}
			}
		}

		// Cursor mode sub-options (Strict toggle vs Summon or hide)
		val cursorBehaviorGroup = ToggleGroup()
		strictToggleRadio = createRadio(cursorBehaviorGroup)
		summonOrHideRadio = createRadio(cursorBehaviorGroup)

		val strictRow = radioOptionRow(
			strictToggleRadio,
			"Strict toggle",
			"Pressing the hotkey always hides the console when it is open.",
		)
		val summonRow = radioOptionRow(
			summonOrHideRadio,
			"Summon or hide",
			"Moves to the cursor's screen if open elsewhere; hides if already there.",
		)

		cursorBehaviorGroup.selectedToggleProperty().addListener { _, _, newToggle ->
			if (syncingUi || newToggle == null) return@addListener
			val behavior = when (newToggle) {
				strictToggleRadio -> CursorVisibleBehavior.STRICT_TOGGLE
				summonOrHideRadio -> CursorVisibleBehavior.SUMMON_OR_HIDE
				else -> return@addListener
			}
			windowSettings.setCursorVisibleBehavior(behavior)
		}

		cursorOptionsBox = VBox(
			5.0,
			Label("When already visible").apply { styleClass.add("option-title") },
			strictRow,
			summonRow,
		).apply {
			styleClass.add("sub-option-box")
		}

		// Chosen screen sub-options (Screen picker + Disconnected fallback)
		chosenScreenCombo = ComboBox<ScreenInfo>().apply {
			styleClass.add("settings-combo")
			maxWidth = Double.MAX_VALUE
			buttonCell = createScreenCell()
			setCellFactory { createScreenCell() }
			valueProperty().addListener { _, _, selected ->
				if (syncingUi || selected == null) return@addListener
				windowSettings.setChosenScreen(selected.fingerprint)
				windowController.setScreen(selected.index)
				refreshChosenScreenControls()
				stage?.let { fitStageToContent(it) }
			}
		}
		HBox.setHgrow(chosenScreenCombo, Priority.ALWAYS)

		refreshScreensButton = Button("Refresh").apply {
			styleClass.add("btn-secondary")
			setOnAction {
				val snapshot = captureScreenSnapshot()
				refreshChosenScreenControls(snapshot.screens)
				refreshHeightControls(snapshot.current)
				stage?.let { fitStageToContent(it) }
			}
		}

		val chosenRow = HBox(8.0, chosenScreenCombo, refreshScreensButton).apply {
			alignment = Pos.CENTER_LEFT
		}

		chosenDisconnectedLabel = Label().apply {
			styleClass.add("option-warning")
			isWrapText = true
			isVisible = false
			isManaged = false
		}

		fallbackCombo = ComboBox<ChosenScreenFallback>().apply {
			styleClass.add("settings-combo")
			items.setAll(ChosenScreenFallback.PRIMARY, ChosenScreenFallback.CURSOR)
			maxWidth = Double.MAX_VALUE
			buttonCell = createFallbackCell()
			setCellFactory { createFallbackCell() }
			valueProperty().addListener { _, _, selected ->
				if (syncingUi || selected == null) return@addListener
				windowSettings.setChosenScreenFallback(selected)
			}
		}

		chosenOptionsBox = VBox(
			7.0,
			VBox(
				3.0,
				Label("Chosen monitor").apply { styleClass.add("option-title") },
				chosenRow,
				descLabel("The specific monitor where the console will always open."),
				chosenDisconnectedLabel,
			),
			VBox(
				3.0,
				Label("Fallback if disconnected").apply { styleClass.add("option-title") },
				fallbackCombo,
				descLabel("Used whenever the chosen monitor is unplugged (Primary by default)."),
			),
		).apply {
			styleClass.add("sub-option-box")
		}

		return VBox(
			7.0,
			sectionTitle,
			modeCursorRow,
			modePrimaryRow,
			modeChosenRow,
			cursorOptionsBox,
			chosenOptionsBox,
		).apply {
			styleClass.add("settings-card")
		}
	}

	private fun buildWindowSizeSection(): VBox {
		val sectionTitle = Label("WINDOW SIZE & APPEARANCE").apply {
			styleClass.add("section-title")
		}

		heightScreenLabel = Label("Height for current screen").apply {
			styleClass.add("option-title")
		}
		heightValueLabel = Label("40%").apply {
			styleClass.add("value-pill")
			minWidth = 40.0
			alignment = Pos.CENTER_RIGHT
		}
		val resetHeightButton = Button("Reset (40%)").apply {
			styleClass.add("btn-secondary")
			setOnAction {
				windowController.resetHeightForCurrentScreen()
				refreshHeightControls()
			}
		}
		heightSlider = Slider(
			ScreenLayoutCalculator.MIN_HEIGHT_RATIO * 100.0,
			ScreenLayoutCalculator.MAX_HEIGHT_RATIO * 100.0,
			ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO * 100.0,
		).apply {
			styleClass.add("settings-slider")
			isSnapToTicks = false
			HBox.setHgrow(this, Priority.ALWAYS)
			valueProperty().addListener { _, _, newVal ->
				val pct = newVal.toDouble().roundToInt()
				heightValueLabel.text = "$pct%"
				if (syncingUi) {
					lastAppliedHeightPct = pct
					return@addListener
				}
				if (pct == lastAppliedHeightPct) {
					return@addListener
				}
				lastAppliedHeightPct = pct
				val ratio = pct / 100.0
				if (isValueChanging) {
					val target = heightDragScreen ?: windowController.currentScreen?.also { heightDragScreen = it }
					if (target != null) {
						previewWindowHeight(target, ratio)
					}
				} else {
					commitWindowHeight(windowController.currentScreen, ratio)
				}
			}
			valueChangingProperty().addListener { _, wasChanging, isChanging ->
				if (!wasChanging && isChanging) {
					heightDragScreen = windowController.currentScreen
				} else if (wasChanging && !isChanging) {
					val target = heightDragScreen ?: windowController.currentScreen
					heightDragScreen = null
					if (!syncingUi) {
						val pct = value.roundToInt()
						lastAppliedHeightPct = pct
						commitWindowHeight(target, pct / 100.0)
					}
				}
			}
		}

		val heightRow = HBox(10.0, heightSlider, heightValueLabel, resetHeightButton).apply {
			alignment = Pos.CENTER_LEFT
		}
		val heightDesc = descLabel("Remembered per screen. You can also drag the bottom edge of the console.")

		opacityValueLabel = Label("85%").apply {
			styleClass.add("value-pill")
			minWidth = 40.0
			alignment = Pos.CENTER_RIGHT
		}
		opacitySlider = Slider(
			WindowSettingsController.MIN_OPACITY * 100.0,
			WindowSettingsController.MAX_OPACITY * 100.0,
			WindowSettingsController.DEFAULT_OPACITY * 100.0,
		).apply {
			styleClass.add("settings-slider")
			HBox.setHgrow(this, Priority.ALWAYS)
			valueProperty().addListener { _, _, newVal ->
				val pct = newVal.toDouble().roundToInt()
				opacityValueLabel.text = "$pct%"
				if (syncingUi) {
					lastAppliedOpacityPct = pct
					return@addListener
				}
				if (pct == lastAppliedOpacityPct) {
					return@addListener
				}
				lastAppliedOpacityPct = pct
				val opacity = pct / 100.0f
				windowController.opacity = opacity
				if (!isValueChanging) {
					commitWindowOpacity(opacity)
				}
			}
			valueChangingProperty().addListener { _, wasChanging, isChanging ->
				if (wasChanging && !isChanging && !syncingUi) {
					val pct = value.roundToInt()
					lastAppliedOpacityPct = pct
					commitWindowOpacity(pct / 100.0f)
				}
			}
		}
		val opacityRow = HBox(10.0, opacitySlider, opacityValueLabel).apply {
			alignment = Pos.CENTER_LEFT
		}
		val opacityDesc = descLabel("Transparency of the drop-down console window.")

		return VBox(
			8.0,
			sectionTitle,
			VBox(3.0, heightScreenLabel, heightRow, heightDesc),
			VBox(3.0, Label("Window opacity").apply { styleClass.add("option-title") }, opacityRow, opacityDesc),
		).apply {
			styleClass.add("settings-card")
		}
	}

	private fun buildHotkeySection(): VBox {
		val sectionTitle = Label("GLOBAL HOTKEY").apply {
			styleClass.add("section-title")
		}

		hotkeyBadgeLabel = Label(GlobalHotkey.DEFAULT.displayString()).apply {
			styleClass.add("hotkey-badge")
			minWidth = 136.0
			alignment = Pos.CENTER
		}

		hotkeyChangeButton = Button("Change...").apply {
			styleClass.add("btn-secondary")
			setOnAction {
				if (capturingHotkey) {
					stopHotkeyCapture()
				} else {
					startHotkeyCapture()
				}
			}
		}

		val hotkeyResetButton = Button("Reset Default").apply {
			styleClass.add("btn-secondary")
			setOnAction {
				stopHotkeyCapture()
				windowSettings.setGlobalHotkey(GlobalHotkey.DEFAULT)
				refreshHotkeyControls()
			}
		}

		hotkeyHintLabel = Label().apply {
			styleClass.add("option-warning")
			isWrapText = true
			isVisible = false
			isManaged = false
		}

		val row = HBox(10.0, hotkeyBadgeLabel, hotkeyChangeButton, hotkeyResetButton).apply {
			alignment = Pos.CENTER_LEFT
		}
		val desc = descLabel("System-wide shortcut to toggle the console from any app (default: Ctrl+`).")

		return VBox(
			5.0,
			sectionTitle,
			Label("Toggle console shortcut").apply { styleClass.add("option-title") },
			row,
			desc,
			hotkeyHintLabel,
		).apply {
			styleClass.add("settings-card")
		}
	}

	private fun buildFooter(): HBox {
		val resetAllButton = Button("Reset All Defaults").apply {
			styleClass.add("btn-secondary")
			setOnAction {
				stopHotkeyCapture()
				windowSettings.resetDefaults()
				windowController.opacity = windowSettings.opacity
				windowController.resetHeightForCurrentScreen()
				refreshFromState()
			}
		}

		val spacer = Region().apply {
			HBox.setHgrow(this, Priority.ALWAYS)
		}

		val escHint = Label("Press Esc to close").apply {
			styleClass.add("settings-subtitle")
		}

		return HBox(10.0, resetAllButton, spacer, escHint).apply {
			styleClass.add("settings-footer")
			alignment = Pos.CENTER_LEFT
		}
	}

	private fun createRadio(group: ToggleGroup): RadioButton = RadioButton().apply {
		styleClass.add("settings-radio")
		toggleGroup = group
	}

	private fun radioOptionRow(radio: RadioButton, title: String, description: String): HBox {
		val titleLabel = Label(title).apply {
			styleClass.add("option-title")
		}
		val desc = descLabel(description)
		val textColumn = VBox(1.0, titleLabel, desc).apply {
			HBox.setHgrow(this, Priority.ALWAYS)
		}
		val radioHolder = VBox(radio).apply {
			alignment = Pos.TOP_CENTER
			padding = Insets(2.0, 0.0, 0.0, 0.0)
		}
		return HBox(9.0, radioHolder, textColumn).apply {
			styleClass.add("radio-row")
			alignment = Pos.TOP_LEFT
			setOnMouseClicked { evt ->
				if (evt.button == MouseButton.PRIMARY) {
					radio.fire()
				}
			}
		}
	}

	private fun startHotkeyCapture() {
		capturingHotkey = true
		onHotkeyCaptureChanged(true)
		hotkeyBadgeLabel.text = "Press keys..."
		if (!hotkeyBadgeLabel.styleClass.contains("hotkey-badge-recording")) {
			hotkeyBadgeLabel.styleClass.add("hotkey-badge-recording")
		}
		hotkeyChangeButton.text = "Cancel"
		hotkeyHintLabel.text = "Press a modifier + key (or F1–F12). Press Esc to cancel."
		hotkeyHintLabel.isVisible = true
		hotkeyHintLabel.isManaged = true
		stage?.let { fitStageToContent(it) }
	}

	private fun stopHotkeyCapture() {
		if (!capturingHotkey) return
		capturingHotkey = false
		onHotkeyCaptureChanged(false)
		hotkeyBadgeLabel.styleClass.remove("hotkey-badge-recording")
		hotkeyChangeButton.text = "Change..."
		hotkeyHintLabel.isVisible = false
		hotkeyHintLabel.isManaged = false
		refreshHotkeyControls()
		stage?.let { fitStageToContent(it) }
	}

	private fun handleHotkeyCaptureKey(evt: KeyEvent) {
		val code = evt.code ?: return
		if (code == KeyCode.ESCAPE) {
			stopHotkeyCapture()
			return
		}
		if (HotkeyKeyMapper.isModifierOnly(code)) {
			return
		}

		val captured = HotkeyKeyMapper.fromFxKeyEvent(evt)
		if (captured == null) {
			hotkeyHintLabel.text = "Include at least one modifier (Ctrl, Alt, Shift, Cmd/Super) or use F1–F12."
			hotkeyHintLabel.isVisible = true
			hotkeyHintLabel.isManaged = true
			stage?.let { fitStageToContent(it) }
			return
		}

		windowSettings.setGlobalHotkey(captured)
		stopHotkeyCapture()
	}

	private fun previewWindowHeight(screen: ScreenInfo, ratio: Double) {
		if (windowController is ConsoleAppWindowController) {
			windowController.previewHeightRatio(screen, ratio)
		} else {
			val bounds = ScreenLayoutCalculator.computeDropDownBounds(screen, ratio)
			windowController.setSize(bounds.width, bounds.height)
		}
	}

	private fun commitWindowHeight(screen: ScreenInfo?, ratio: Double) {
		selfUpdatingSlider = true
		try {
			if (screen != null) {
				windowSettings.setHeightRatio(screen, ratio)
				if (windowController is ConsoleAppWindowController) {
					windowController.previewHeightRatio(screen, ratio)
				} else {
					windowController.setHeightRatioForCurrentScreen(ratio)
				}
			} else {
				windowController.setHeightRatioForCurrentScreen(ratio)
			}
		} finally {
			selfUpdatingSlider = false
		}
	}

	private fun commitWindowOpacity(opacity: Float) {
		selfUpdatingSlider = true
		try {
			windowSettings.setOpacity(opacity)
		} finally {
			selfUpdatingSlider = false
		}
	}

	private fun captureScreenSnapshot(): ScreenSnapshot {
		val screens = windowController.screens
		val current = if (windowController is ConsoleAppWindowController) {
			windowController.detectCurrentScreen(screens)
		} else {
			windowController.currentScreen
		}
		return ScreenSnapshot(screens, current)
	}

	private fun refreshFromState(snapshot: ScreenSnapshot = captureScreenSnapshot()) {
		val prevCursorVis = cursorOptionsBox.isVisible
		val prevChosenVis = chosenOptionsBox.isVisible
		val prevDisconnectedVis = chosenDisconnectedLabel.isVisible
		val prevDisconnectedText = chosenDisconnectedLabel.text

		syncingUi = true
		try {
			when (windowSettings.screenMode) {
				ScreenMode.CURSOR -> modeCursorRadio.isSelected = true
				ScreenMode.PRIMARY -> modePrimaryRadio.isSelected = true
				ScreenMode.CHOSEN -> modeChosenRadio.isSelected = true
			}

			when (windowSettings.cursorVisibleBehavior) {
				CursorVisibleBehavior.STRICT_TOGGLE -> strictToggleRadio.isSelected = true
				CursorVisibleBehavior.SUMMON_OR_HIDE -> summonOrHideRadio.isSelected = true
			}

			updateConditionalVisibility()
			refreshChosenScreenControls(snapshot.screens)
			refreshHeightControls(snapshot.current)

			val opacityPct = (windowSettings.opacity * 100.0f).roundToInt()
			lastAppliedOpacityPct = opacityPct
			opacitySlider.value = opacityPct.toDouble()
			opacityValueLabel.text = "$opacityPct%"

			refreshHotkeyControls()
		} finally {
			syncingUi = false
		}

		val layoutChanged = prevCursorVis != cursorOptionsBox.isVisible ||
			prevChosenVis != chosenOptionsBox.isVisible ||
			prevDisconnectedVis != chosenDisconnectedLabel.isVisible ||
			prevDisconnectedText != chosenDisconnectedLabel.text
		if (layoutChanged) {
			stage?.let { fitStageToContent(it) }
		}
	}

	private fun updateConditionalVisibility() {
		val mode = windowSettings.screenMode
		val showCursor = (mode == ScreenMode.CURSOR)
		cursorOptionsBox.isVisible = showCursor
		cursorOptionsBox.isManaged = showCursor

		val showChosen = (mode == ScreenMode.CHOSEN)
		chosenOptionsBox.isVisible = showChosen
		chosenOptionsBox.isManaged = showChosen
	}

	private fun refreshChosenScreenControls(screens: List<ScreenInfo> = windowController.screens) {
		val prevSync = syncingUi
		syncingUi = true
		try {
			chosenScreenCombo.items.setAll(screens)

			val savedFp = windowSettings.chosenScreen
			val matched = ScreenMatcher.findMatch(savedFp, screens)
			if (matched != null) {
				chosenScreenCombo.value = matched
				chosenDisconnectedLabel.isVisible = false
				chosenDisconnectedLabel.isManaged = false
			} else if (savedFp != null) {
				chosenScreenCombo.value = null
				chosenDisconnectedLabel.text =
					"Saved monitor (${savedFp.describe()}) is disconnected — using fallback until reconnected."
				chosenDisconnectedLabel.isVisible = true
				chosenDisconnectedLabel.isManaged = true
			} else {
				chosenScreenCombo.value = screens.firstOrNull { it.primary } ?: screens.firstOrNull()
				chosenDisconnectedLabel.isVisible = false
				chosenDisconnectedLabel.isManaged = false
			}

			fallbackCombo.value = windowSettings.chosenScreenFallback
		} finally {
			syncingUi = prevSync
		}
	}

	private fun refreshHeightControls(current: ScreenInfo? = windowController.currentScreen) {
		val prevSync = syncingUi
		syncingUi = true
		try {
			heightScreenLabel.text = if (current != null) {
				"Height for ${current.displayLabel()}"
			} else {
				"Height for current screen"
			}
			val ratio = if (windowController is ConsoleAppWindowController && current != null) {
				windowSettings.getHeightRatio(current)
			} else {
				windowController.getHeightRatioForCurrentScreen()
			}
			val pct = (ratio * 100.0).roundToInt()
			lastAppliedHeightPct = pct
			heightSlider.value = pct.toDouble()
			heightValueLabel.text = "$pct%"
		} finally {
			syncingUi = prevSync
		}
	}

	private fun refreshHotkeyControls() {
		if (!capturingHotkey) {
			hotkeyBadgeLabel.text = windowSettings.globalHotkey.displayString()
		}
	}

	private fun fitStageToContent(targetStage: Stage) {
		val scene = targetStage.scene ?: return
		scene.root.applyCss()
		scene.root.layout()
		targetStage.sizeToScene()
	}

	private fun positionOnCurrentScreen(
		targetStage: Stage,
		snapshot: ScreenSnapshot = captureScreenSnapshot(),
	) {
		val fxScreens = Screen.getScreens()
		if (fxScreens.isEmpty()) return

		val current = snapshot.current
		val awtScreens = snapshot.screens
		val sortedFxScreens = fxScreens.sortedWith(compareBy<Screen>({ it.bounds.minX }, { it.bounds.minY }))
		val fxScreen = when {
			current != null && current.primary -> Screen.getPrimary()
			current != null && sortedFxScreens.size == awtScreens.size && current.index in sortedFxScreens.indices ->
				sortedFxScreens[current.index]
			current != null -> {
				val approxLogicalX = if (PathUtils.IS_MAC) current.x.toDouble() else current.x / current.scaleX
				val approxLogicalY = if (PathUtils.IS_MAC) current.y.toDouble() else current.y / current.scaleY
				sortedFxScreens.minByOrNull { s ->
					abs(s.bounds.minX - approxLogicalX) + abs(s.bounds.minY - approxLogicalY) +
						abs(s.bounds.width - current.width) + abs(s.bounds.height - current.height)
				} ?: Screen.getPrimary()
			}
			else -> Screen.getPrimary()
		}

		val vb = fxScreen.visualBounds
		val w = targetStage.width.takeIf { it > 0 && !it.isNaN() } ?: WINDOW_WIDTH
		val h = targetStage.height.takeIf { it > 0 && !it.isNaN() } ?: 640.0
		targetStage.x = vb.minX + ((vb.width - w) / 2.0).coerceAtLeast(0.0)
		targetStage.y = vb.minY + ((vb.height - h) / 2.0).coerceAtLeast(0.0)
	}

	private fun createScreenCell(): ListCell<ScreenInfo> = object : ListCell<ScreenInfo>() {
		override fun updateItem(item: ScreenInfo?, empty: Boolean) {
			super.updateItem(item, empty)
			text = if (empty || item == null) null else item.displayLabel()
		}
	}

	private fun createFallbackCell(): ListCell<ChosenScreenFallback> = object : ListCell<ChosenScreenFallback>() {
		override fun updateItem(item: ChosenScreenFallback?, empty: Boolean) {
			super.updateItem(item, empty)
			text = when {
				empty || item == null -> null
				item == ChosenScreenFallback.PRIMARY -> "Primary screen (default)"
				item == ChosenScreenFallback.CURSOR -> "Follow mouse cursor"
				else -> item.key
			}
		}
	}

	private fun descLabel(text: String): Label = Label(text).apply {
		styleClass.add("option-desc")
		isWrapText = true
	}

	companion object {
		const val WINDOW_TITLE = "TheConsole: Settings"
		private const val WINDOW_WIDTH = 590.0
		private const val SHOW_FOCUS_SUPPRESS_WINDOW_NANOS = 500_000_000L
	}
}
