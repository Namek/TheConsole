package net.namekdev.theconsole.view.utils

import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.utils.FontSizeController.FontSizeAction
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.*

class FontSizeControllerTest {
	@Rule
	public val TemporaryFolder tempFolder = new TemporaryFolder()

	@Test
	def void defaultFontSizeAndStepping() {
		val controller = new FontSizeController()
		assertEquals(FontSizeController.DEFAULT_FONT_SIZE, controller.fontSize)

		assertTrue(controller.increase())
		assertEquals(18, controller.fontSize)

		assertTrue(controller.increase())
		assertEquals(20, controller.fontSize)

		assertTrue(controller.decrease())
		assertEquals(18, controller.fontSize)

		assertTrue(controller.reset())
		assertEquals(FontSizeController.DEFAULT_FONT_SIZE, controller.fontSize)

		assertFalse(controller.reset())
	}

	@Test
	def void clampsAtMinAndMaxBounds() {
		val controller = new FontSizeController()

		assertTrue(controller.setFontSize(FontSizeController.MAX_FONT_SIZE + 50))
		assertEquals(FontSizeController.MAX_FONT_SIZE, controller.fontSize)
		assertFalse(controller.increase())
		assertEquals(FontSizeController.MAX_FONT_SIZE, controller.fontSize)

		assertTrue(controller.setFontSize(FontSizeController.MIN_FONT_SIZE - 50))
		assertEquals(FontSizeController.MIN_FONT_SIZE, controller.fontSize)
		assertFalse(controller.decrease())
		assertEquals(FontSizeController.MIN_FONT_SIZE, controller.fontSize)
	}

	@Test
	def void resolvesCommonFontSizeHotkeys() {
		assertEquals(FontSizeAction.INCREASE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.EQUALS, "=", false, true, false, false)))
		assertEquals(FontSizeAction.INCREASE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.EQUALS, "+", true, true, false, false)))
		assertEquals(FontSizeAction.INCREASE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.PLUS, "+", false, true, false, false)))
		assertEquals(FontSizeAction.INCREASE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.ADD, "+", false, true, false, false)))

		assertEquals(FontSizeAction.DECREASE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.MINUS, "-", false, true, false, false)))
		assertEquals(FontSizeAction.DECREASE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.SUBTRACT, "-", false, true, false, false)))

		assertEquals(FontSizeAction.RESET, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.DIGIT0, "0", false, true, false, false)))
		assertEquals(FontSizeAction.RESET, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.NUMPAD0, "0", false, true, false, false)))
	}

	@Test
	def void ignoresNonMatchingOrAltGrKeyEvents() {
		// Without Ctrl
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.EQUALS, "=", false, false, false, false)))
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.MINUS, "-", false, false, false, false)))
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.DIGIT0, "0", false, false, false, false)))

		// AltGr on Windows (Ctrl + Alt)
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.EQUALS, "=", false, true, true, false)))
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.MINUS, "-", false, true, true, false)))

		// Ctrl + Meta
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.EQUALS, "=", false, true, false, true)))

		// Ctrl + Shift + 0 / Ctrl + Shift + -
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.DIGIT0, ")", true, true, false, false)))
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.MINUS, "_", true, true, false, false)))

		// Unrelated key
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(keyPressed(KeyCode.T, "t", false, true, false, false)))
		assertEquals(FontSizeAction.NONE, FontSizeController.resolveHotkeyAction(null))
	}

	@Test
	def void persistsAndRestoresFontSizeFromDatabase() {
		val settingsFile = tempFolder.newFile("settings.db")

		val db1 = new Database()
		db1.load(settingsFile.absolutePath)
		val controller1 = new FontSizeController(db1.viewSection)
		assertEquals(16, controller1.fontSize)

		assertTrue(controller1.increase())
		assertTrue(controller1.increase())
		assertEquals(20, controller1.fontSize)

		val db2 = new Database()
		db2.load(settingsFile.absolutePath)
		val controller2 = new FontSizeController(db2.viewSection)
		assertEquals(20, controller2.fontSize)
	}

	@Test
	def void handlesClampedStringAndInvalidStoredValues() {
		val settingsFile = tempFolder.newFile("settings-edge.db")
		val db = new Database()
		db.load(settingsFile.absolutePath)

		db.viewSection.root.set(FontSizeController.FONT_SIZE_KEY, 999)
		assertEquals(FontSizeController.MAX_FONT_SIZE, new FontSizeController(db.viewSection).fontSize)

		db.viewSection.root.set(FontSizeController.FONT_SIZE_KEY, 2)
		assertEquals(FontSizeController.MIN_FONT_SIZE, new FontSizeController(db.viewSection).fontSize)

		db.viewSection.root.set(FontSizeController.FONT_SIZE_KEY, "24")
		assertEquals(24, new FontSizeController(db.viewSection).fontSize)

		db.viewSection.root.set(FontSizeController.FONT_SIZE_KEY, "invalid")
		assertEquals(FontSizeController.DEFAULT_FONT_SIZE, new FontSizeController(db.viewSection).fontSize)
	}

	def private static KeyEvent keyPressed(KeyCode code, String text, boolean shift, boolean ctrl, boolean alt, boolean meta) {
		return new KeyEvent(
			KeyEvent.KEY_PRESSED,
			"",
			text,
			code,
			shift,
			ctrl,
			alt,
			meta
		)
	}
}
