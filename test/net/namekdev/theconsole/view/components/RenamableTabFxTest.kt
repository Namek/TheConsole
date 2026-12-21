package net.namekdev.theconsole.view.components

import javafx.event.ActionEvent
import javafx.event.Event
import javafx.scene.Scene
import javafx.scene.control.Button
import javafx.scene.control.Label
import javafx.scene.control.TabPane
import javafx.scene.control.TextField
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseButton
import javafx.scene.input.MouseEvent
import javafx.scene.layout.VBox
import javafx.stage.Stage
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.FxTestSupport.flushFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.getPrivateField
import net.namekdev.theconsole.testutil.FxTestSupport.runOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.runVoidOnFxThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class RenamableTabFxTest {
	@Test
	fun escapeCancelsEditEvenWhenTextFieldHasRealSceneFocus() {
		withHostedTab { host ->
			val label = host.label
			val textField = host.textField
			val tab = host.tab

			runVoidOnFxThread {
				tab.headerText = "Original"
				Event.fireEvent(label, doubleClick(label))
				host.root.applyCss()
				host.root.layout()
			}
			flushFxThread()

			runVoidOnFxThread {
				assertSame("Double-click should switch tab graphic to TextField", textField, tab.graphic)
				assertTrue("TextField should hold real focus in showing Stage", textField.isFocused)
				textField.text = "Cancelled Edit"

				val escapeEvent = KeyEvent(
					textField,
					textField,
					KeyEvent.KEY_PRESSED,
					"",
					"",
					KeyCode.ESCAPE,
					false,
					false,
					false,
					false,
				)
				Event.fireEvent(textField, escapeEvent)
				assertTrue("ESCAPE event should be consumed", escapeEvent.isConsumed)
			}
			flushFxThread()

			runVoidOnFxThread {
				assertSame("ESCAPE should restore Label as tab graphic", label, tab.graphic)
				assertEquals("ESCAPE must cancel edit and keep original headerText", "Original", tab.headerText)
				assertEquals("Original", textField.text)
			}
		}
	}

	@Test
	fun enterAndFocusLossCommitEditedHeaderText() {
		withHostedTab { host ->
			val label = host.label
			val textField = host.textField
			val tab = host.tab

			// 1) Commit via ENTER (onAction)
			runVoidOnFxThread {
				tab.headerText = "Initial"
				Event.fireEvent(label, doubleClick(label))
				host.root.applyCss()
				host.root.layout()
			}
			flushFxThread()

			runVoidOnFxThread {
				assertSame(textField, tab.graphic)
				textField.text = "Renamed Via Enter"
				Event.fireEvent(textField, ActionEvent(textField, textField))
			}
			flushFxThread()

			runVoidOnFxThread {
				assertSame(label, tab.graphic)
				assertEquals("Renamed Via Enter", tab.headerText)
			}

			// 2) Commit via focus loss
			runVoidOnFxThread {
				Event.fireEvent(label, doubleClick(label))
				host.root.applyCss()
				host.root.layout()
			}
			flushFxThread()

			runVoidOnFxThread {
				assertSame(textField, tab.graphic)
				assertTrue("TextField should hold focus before blur", textField.isFocused)
				textField.text = "Renamed Via Blur"
				host.otherFocusable.requestFocus()
			}
			flushFxThread()

			runVoidOnFxThread {
				assertSame(label, tab.graphic)
				assertEquals("Renamed Via Blur", tab.headerText)
			}
		}
	}

	private fun withHostedTab(block: (HostedTab) -> Unit) {
		val host = runOnFxThread {
			val tab = RenamableTab()
			val tabPane = TabPane(tab)
			val otherFocusable = Button("Other")
			val root = VBox(tabPane, otherFocusable)
			val stage = Stage()
			stage.opacity = 0.0
			stage.scene = Scene(root, 400.0, 200.0)
			stage.show()
			root.applyCss()
			root.layout()

			val label = getPrivateField(tab, "label") as Label
			val textField = getPrivateField(tab, "textField") as TextField
			HostedTab(stage, root, tab, label, textField, otherFocusable)
		}
		flushFxThread()

		try {
			block(host)
		} finally {
			runVoidOnFxThread { host.stage.close() }
			flushFxThread()
		}
	}

	private class HostedTab(
		val stage: Stage,
		val root: VBox,
		val tab: RenamableTab,
		val label: Label,
		val textField: TextField,
		val otherFocusable: Button,
	)

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()

		private fun doubleClick(target: Label): MouseEvent = MouseEvent(
			target,
			target,
			MouseEvent.MOUSE_CLICKED,
			0.0,
			0.0,
			0.0,
			0.0,
			MouseButton.PRIMARY,
			2,
			false,
			false,
			false,
			false,
			false,
			false,
			false,
			true,
			false,
			true,
			null,
		)
	}
}
