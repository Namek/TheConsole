package net.namekdev.theconsole.view.utils

import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

class FontSizeController {
	public static val int DEFAULT_FONT_SIZE = 16
	public static val int MIN_FONT_SIZE = 8
	public static val int MAX_FONT_SIZE = 64
	public static val int FONT_SIZE_STEP = 2
	public static val String FONT_SIZE_KEY = "fontSize"

	enum FontSizeAction {
		NONE,
		INCREASE,
		DECREASE,
		RESET
	}

	val ISectionAccessor storage
	var int fontSize = DEFAULT_FONT_SIZE

	new() {
		this(null)
	}

	new(ISectionAccessor storage) {
		this.storage = storage
		loadFromStorage()
	}

	def int getFontSize() {
		return fontSize
	}

	def boolean increase() {
		return setFontSize(fontSize + FONT_SIZE_STEP)
	}

	def boolean decrease() {
		return setFontSize(fontSize - FONT_SIZE_STEP)
	}

	def boolean reset() {
		return setFontSize(DEFAULT_FONT_SIZE)
	}

	def boolean setFontSize(int newSize) {
		val clamped = clamp(newSize)
		if (clamped == fontSize) {
			return false
		}

		fontSize = clamped
		saveToStorage()
		return true
	}

	def static FontSizeAction resolveHotkeyAction(KeyEvent evt) {
		if (evt === null || !evt.controlDown || evt.altDown || evt.metaDown) {
			return FontSizeAction.NONE
		}

		switch (evt.code) {
			case KeyCode.EQUALS,
			case KeyCode.PLUS,
			case KeyCode.ADD:
				return FontSizeAction.INCREASE
			case KeyCode.MINUS,
			case KeyCode.SUBTRACT:
				return if (!evt.shiftDown) FontSizeAction.DECREASE else FontSizeAction.NONE
			case KeyCode.DIGIT0,
			case KeyCode.NUMPAD0:
				return if (!evt.shiftDown) FontSizeAction.RESET else FontSizeAction.NONE
			case KeyCode.UNDEFINED: {
				val text = evt.text
				if ("=".equals(text) || "+".equals(text)) {
					return FontSizeAction.INCREASE
				}
				if ("-".equals(text) && !evt.shiftDown) {
					return FontSizeAction.DECREASE
				}
				if ("0".equals(text) && !evt.shiftDown) {
					return FontSizeAction.RESET
				}
				return FontSizeAction.NONE
			}
			default:
				return FontSizeAction.NONE
		}
	}

	def private static int clamp(int size) {
		return Math.max(MIN_FONT_SIZE, Math.min(MAX_FONT_SIZE, size))
	}

	def private void loadFromStorage() {
		if (storage === null || !storage.has(FONT_SIZE_KEY)) {
			return
		}

		try {
			val jsonValue = storage.root.get(FONT_SIZE_KEY)
			if (jsonValue !== null) {
				if (jsonValue.isNumber) {
					fontSize = clamp(jsonValue.asInt)
				}
				else if (jsonValue.isString) {
					fontSize = clamp(Integer.parseInt(jsonValue.asString.trim))
				}
			}
		}
		catch (RuntimeException exc) {
			fontSize = DEFAULT_FONT_SIZE
		}
	}

	def private void saveToStorage() {
		if (storage !== null) {
			storage.root.set(FONT_SIZE_KEY, fontSize)
			storage.save()
		}
	}
}
