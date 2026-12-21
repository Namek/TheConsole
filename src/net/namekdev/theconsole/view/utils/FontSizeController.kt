package net.namekdev.theconsole.view.utils

import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

class FontSizeController @JvmOverloads constructor(
	private val storage: ISectionAccessor? = null,
) {
	enum class FontSizeAction {
		NONE,
		INCREASE,
		DECREASE,
		RESET,
	}

	private var currentFontSize: Int = DEFAULT_FONT_SIZE

	init {
		loadFromStorage()
	}

	val fontSize: Int
		get() = currentFontSize

	fun increase(): Boolean = setFontSize(currentFontSize + FONT_SIZE_STEP)

	fun decrease(): Boolean = setFontSize(currentFontSize - FONT_SIZE_STEP)

	fun reset(): Boolean = setFontSize(DEFAULT_FONT_SIZE)

	fun setFontSize(newSize: Int): Boolean {
		val clamped = clamp(newSize)
		if (clamped == currentFontSize) {
			return false
		}

		currentFontSize = clamped
		saveToStorage()
		return true
	}

	private fun loadFromStorage() {
		val section = storage ?: return
		if (!section.has(FONT_SIZE_KEY)) {
			return
		}

		try {
			val jsonValue = section.root.get(FONT_SIZE_KEY)
			if (jsonValue != null) {
				when {
					jsonValue.isNumber -> currentFontSize = clamp(jsonValue.asInt())
					jsonValue.isString -> currentFontSize = clamp(jsonValue.asString().trim().toInt())
				}
			}
		} catch (_: RuntimeException) {
			currentFontSize = DEFAULT_FONT_SIZE
		}
	}

	private fun saveToStorage() {
		val section = storage ?: return
		section.root.set(FONT_SIZE_KEY, currentFontSize)
		section.save()
	}

	companion object {
		const val DEFAULT_FONT_SIZE = 16
		const val MIN_FONT_SIZE = 8
		const val MAX_FONT_SIZE = 64
		const val FONT_SIZE_STEP = 2
		const val FONT_SIZE_KEY = "fontSize"

		@JvmStatic
		fun resolveHotkeyAction(evt: KeyEvent?): FontSizeAction {
			if (evt == null || !evt.isControlDown || evt.isAltDown || evt.isMetaDown) {
				return FontSizeAction.NONE
			}

			return when (evt.code) {
				KeyCode.EQUALS,
				KeyCode.PLUS,
				KeyCode.ADD -> FontSizeAction.INCREASE

				KeyCode.MINUS,
				KeyCode.SUBTRACT -> if (!evt.isShiftDown) FontSizeAction.DECREASE else FontSizeAction.NONE

				KeyCode.DIGIT0,
				KeyCode.NUMPAD0 -> if (!evt.isShiftDown) FontSizeAction.RESET else FontSizeAction.NONE

				KeyCode.UNDEFINED -> {
					when (evt.text) {
						"=", "+" -> FontSizeAction.INCREASE
						"-" -> if (!evt.isShiftDown) FontSizeAction.DECREASE else FontSizeAction.NONE
						"0" -> if (!evt.isShiftDown) FontSizeAction.RESET else FontSizeAction.NONE
						else -> FontSizeAction.NONE
					}
				}

				else -> FontSizeAction.NONE
			}
		}

		private fun clamp(size: Int): Int = size.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
	}
}
