package net.namekdev.theconsole.view.utils

import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.scene.control.IndexRange
import javafx.scene.control.TextField

/**
 * This class is a hack around JavaFX TextField to bring
 * back previous text selection or caret position after
 * refocused by TAB key.
 * By default whole TextField content is selected, this code prevents from it.
 *
 * See:
 * - https://bugs.openjdk.java.net/browse/JDK-8092126
 * - http://stackoverflow.com/questions/14965318/javafx-method-selectall-just-works-by-focus-with-keyboard
 */
class TextFieldCaretWatcher(
	private val field: TextField,
) {
	private var oldSelection: IndexRange? = null
	private var oldCaretPos: Int = 0

	private val focusedListener = ChangeListener<Boolean> { _, wasFocused, isFocused ->
		val justLostFocus = wasFocused && !isFocused
		val justGainedFocus = !wasFocused && isFocused

		if (justLostFocus) {
			oldCaretPos = field.caretPosition
			oldSelection = field.selection
		} else if (justGainedFocus) {
			// HACK JavaFX: runLater because text selection occurs after this event
			Platform.runLater {
				bringBackState()
			}
		}
	}

	init {
		field.focusedProperty().addListener(focusedListener)
	}

	fun dispose() {
		field.focusedProperty().removeListener(focusedListener)
	}

	private fun bringBackState() {
		val selection = oldSelection
		if (selection != null && selection.length > 0) {
			field.selectRange(selection.start, oldCaretPos)
		} else {
			field.selectRange(oldCaretPos, oldCaretPos)
		}
	}
}
