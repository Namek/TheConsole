package net.namekdev.theconsole.view

import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javafx.event.Event
import javafx.scene.Scene
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseButton
import javafx.scene.input.MouseEvent
import net.namekdev.theconsole.events.Events
import net.namekdev.theconsole.events.OpenSettingsEvent
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.FxTestSupport.createStubContextManager
import net.namekdev.theconsole.testutil.FxTestSupport.flushFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.runOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.runVoidOnFxThread
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.components.ConsoleView
import net.namekdev.theconsole.view.screen.AwtScreenProvider
import net.namekdev.theconsole.view.screen.ScreenLayoutCalculator
import net.namekdev.theconsole.view.utils.WindowSettingsController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class ConsoleMultiScreenFxTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	private var activeWindow: UndecoratedUtilityWindow? = null
	private var activeController: ConsoleAppWindowController? = null

	@After
	fun tearDown() {
		activeController?.let {
			it.dispose()
			activeController = null
		}
		activeWindow?.let { win ->
			activeWindow = null
			runVoidOnEdt { win.dispose() }
		}
	}

	@Test
	fun placesWindowAtFortyPercentOnRealDisplaysAndPersistsBottomEdgeResizeAndShortcuts() {
		Assume.assumeFalse(GraphicsEnvironment.isHeadless())

		val screenProvider = AwtScreenProvider()
		val liveScreens = screenProvider.getScreens()
		Assume.assumeTrue("Need at least one screen", liveScreens.isNotEmpty())

		val db = Database()
		db.load(tempFolder.newFile("multiscreen-fx.db").absolutePath)
		val settings = WindowSettingsController(db.viewSection)

		val consoleView = runOnFxThread {
			val view = ConsoleView()
			val scene = Scene(view)
			val window = UndecoratedUtilityWindow(scene)
			val controller = ConsoleAppWindowController(
				window = window,
				fxContainer = window.fxContainer,
				onFocusInput = { view.focusInput() },
				robot = null,
				screenProvider = screenProvider,
				settings = settings,
			)
			activeWindow = window
			activeController = controller

			view.init(createStubContextManager(), db.viewSection, controller)
			view.createTab()
			controller.isVisible = true
			view
		}

		val window = activeWindow!!
		val controller = activeController!!
		flushEdt()
		flushFxThread()

		assertEquals(
			"Only ConsoleAppWindowController should register a graphicsConfiguration listener",
			1,
			runOnEdt { window.getPropertyChangeListeners("graphicsConfiguration").size },
		)

		val primary = screenProvider.getPrimaryScreen()!!
		controller.moveToPrimaryScreen()
		flushEdt()

		val expectedPrimaryBounds = ScreenLayoutCalculator.computeDropDownBounds(
			primary,
			ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO,
		)
		assertEquals("Initial primary width should match usable width", expectedPrimaryBounds.width, runOnEdt { window.width })
		assertEquals("Initial primary height should be 40% of usable height", expectedPrimaryBounds.height, runOnEdt { window.height })

		// Exercise bottom-edge drag resize via ConsoleAppWindowController resize lifecycle (deterministic across OSes)
		val targetHeight = (primary.usableHeight * 0.55).toInt()
		val (dragScreen, _) = controller.beginUserResize()
		controller.updateUserResizeHeight(dragScreen!!, targetHeight)
		controller.endUserResize(dragScreen, targetHeight)
		flushEdt()
		assertEquals(0.55, settings.getHeightRatio(primary), 0.02)
		assertEquals(ScreenLayoutCalculator.clampWindowHeight(primary, targetHeight), runOnEdt { window.height })

		// Double-clicking the JavaFX resizeHandle resets height back to 40%
		runVoidOnFxThread {
			Event.fireEvent(
				consoleView.resizeHandle,
				MouseEvent(
					MouseEvent.MOUSE_PRESSED,
					10.0, 3.0, 10.0, 3.0,
					MouseButton.PRIMARY, 2,
					false, false, false, false,
					true, false, false, false, false, false, null,
				),
			)
		}
		flushFxThread()
		flushEdt()
		assertEquals(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO, settings.getHeightRatio(primary), 0.001)
		assertEquals(expectedPrimaryBounds.height, runOnEdt { window.height })

		// Ctrl+, triggers OpenSettingsEvent
		val settingsOpened = AtomicBoolean(false)
		val sub = Events.subscribe<OpenSettingsEvent> { settingsOpened.set(true) }
		try {
			runVoidOnFxThread {
				Event.fireEvent(
					consoleView,
					KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.COMMA, false, true, false, false),
				)
			}
			flushFxThread()
			assertTrue("Ctrl+, should post OpenSettingsEvent", settingsOpened.get())
		} finally {
			sub.close()
		}

		// If multiple physical monitors are attached, verify switching across all of them works cleanly
		if (liveScreens.size >= 2) {
			for (screen in liveScreens) {
				controller.setScreen(screen.index)
				flushEdt()
				val expected = ScreenLayoutCalculator.computeDropDownBounds(screen, settings.getHeightRatio(screen))
				assertEquals("X on screen ${screen.index} (${screen.id})", expected.x, runOnEdt { window.x })
				assertEquals("Y on screen ${screen.index} (${screen.id})", expected.y, runOnEdt { window.y })
				assertEquals("Width on screen ${screen.index} (${screen.id})", expected.width, runOnEdt { window.width })
				assertEquals("Height on screen ${screen.index} (${screen.id})", expected.height, runOnEdt { window.height })
			}
		}
	}

	@Test
	fun screenSwitchShortcutsAvoidAltGrCollisionAndConsumeOnlyOnSuccess() {
		val wc = mock(IWindowController::class.java)
		`when`(wc.setScreen(1)).thenReturn(true)
		`when`(wc.setScreen(8)).thenReturn(false)
		`when`(wc.moveToPreviousScreen()).thenReturn(true)
		`when`(wc.moveToNextScreen()).thenReturn(false)

		val unhandledCodes = mutableListOf<KeyCode>()
		val view = runOnFxThread {
			ConsoleView().also {
				it.init(createStubContextManager(), null, wc)
				it.addEventHandler(KeyEvent.KEY_PRESSED) { evt ->
					unhandledCodes.add(evt.code)
				}
			}
		}
		try {
			// 1. Ctrl+Alt+DIGIT (Windows AltGr) must NOT call setScreen and must NOT be consumed
			val altGrEvt = KeyEvent(KeyEvent.KEY_PRESSED, "@", "", KeyCode.DIGIT2, false, true, true, false)
			runVoidOnFxThread { Event.fireEvent(view, altGrEvt) }
			assertEquals("Ctrl+Alt+digit (AltGr) must reach handlers unconsumed", listOf(KeyCode.DIGIT2), unhandledCodes)
			verify(wc, never()).setScreen(anyInt())
			unhandledCodes.clear()

			// 2. Ctrl+Alt+Shift+DIGIT switches screen and consumes when setScreen succeeds
			val validDigitEvt = KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DIGIT2, true, true, true, false)
			runVoidOnFxThread { Event.fireEvent(view, validDigitEvt) }
			assertTrue("Ctrl+Alt+Shift+digit should be consumed when setScreen succeeds", unhandledCodes.isEmpty())
			verify(wc).setScreen(1)

			// 3. Ctrl+Alt+Shift+DIGIT with out-of-range screen must NOT be consumed
			val outOfRangeEvt = KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DIGIT9, true, true, true, false)
			runVoidOnFxThread { Event.fireEvent(view, outOfRangeEvt) }
			assertEquals("Out-of-range screen digit must not be consumed", listOf(KeyCode.DIGIT9), unhandledCodes)
			verify(wc).setScreen(8)
			unhandledCodes.clear()

			// 4. Ctrl+Alt+Left/Right consume only when move succeeds
			val prevEvt = KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.LEFT, false, true, true, false)
			runVoidOnFxThread { Event.fireEvent(view, prevEvt) }
			assertTrue("Ctrl+Alt+Left should be consumed when moveToPreviousScreen succeeds", unhandledCodes.isEmpty())
			verify(wc).moveToPreviousScreen()

			val nextEvt = KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.RIGHT, false, true, true, false)
			runVoidOnFxThread { Event.fireEvent(view, nextEvt) }
			assertEquals("Ctrl+Alt+Right must not be consumed when moveToNextScreen returns false", listOf(KeyCode.RIGHT), unhandledCodes)
			verify(wc).moveToNextScreen()
		} finally {
			runVoidOnFxThread { view.dispose() }
		}
	}

	@Test
	fun secondaryMouseReleaseDoesNotAbortPrimaryBottomEdgeResizeDrag() {
		val calls = mutableListOf<String>()
		val wc = object : IWindowController by mock(IWindowController::class.java), IWindowResizeHandler {
			override fun beginResize(fallbackPointerY: Int): Boolean {
				calls.add("begin:$fallbackPointerY")
				return true
			}

			override fun updateResize(fallbackPointerY: Int) {
				calls.add("update:$fallbackPointerY")
			}

			override fun endResize(fallbackPointerY: Int) {
				calls.add("end:$fallbackPointerY")
			}

			override fun cancelResize() {
				calls.add("cancel")
			}

			override fun resetHeight() {
				calls.add("reset")
			}
		}

		val view = runOnFxThread {
			ConsoleView().also {
				it.init(createStubContextManager(), null, wc)
			}
		}
		try {
			fun mouseEvt(type: javafx.event.EventType<MouseEvent>, button: MouseButton, screenY: Double) = MouseEvent(
				type,
				10.0, 3.0, 10.0, screenY,
				button, 1,
				false, false, false, false,
				button == MouseButton.PRIMARY, false, button == MouseButton.SECONDARY,
				false, false, false, null,
			)

			runVoidOnFxThread {
				Event.fireEvent(view.resizeHandle, mouseEvt(MouseEvent.MOUSE_PRESSED, MouseButton.PRIMARY, 400.0))
				Event.fireEvent(view.resizeHandle, mouseEvt(MouseEvent.MOUSE_DRAGGED, MouseButton.PRIMARY, 480.0))
				// Releasing right/middle button during primary drag must be ignored (must NOT end drag)
				Event.fireEvent(view.resizeHandle, mouseEvt(MouseEvent.MOUSE_RELEASED, MouseButton.SECONDARY, 480.0))
				Event.fireEvent(view.resizeHandle, mouseEvt(MouseEvent.MOUSE_RELEASED, MouseButton.MIDDLE, 480.0))
				Event.fireEvent(view.resizeHandle, mouseEvt(MouseEvent.MOUSE_DRAGGED, MouseButton.PRIMARY, 540.0))
				Event.fireEvent(view.resizeHandle, mouseEvt(MouseEvent.MOUSE_RELEASED, MouseButton.PRIMARY, 540.0))
			}

			assertEquals(
				listOf("begin:400", "update:480", "update:540", "end:540"),
				calls,
			)
		} finally {
			runVoidOnFxThread { view.dispose() }
		}
	}

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()

		private fun flushEdt() = runVoidOnEdt {}

		private fun runVoidOnEdt(action: () -> Unit) {
			runOnEdt {
				action()
				null
			}
		}

		private fun <T> runOnEdt(action: () -> T): T {
			val latch = CountDownLatch(1)
			val result = AtomicReference<T>()
			val error = AtomicReference<Throwable>()
			EventQueue.invokeLater {
				try {
					result.set(action())
				} catch (t: Throwable) {
					error.set(t)
				} finally {
					latch.countDown()
				}
			}
			assertTrue("Timed out waiting for EDT", latch.await(10, TimeUnit.SECONDS))
			error.get()?.let { throw AssertionError("Exception on EDT", it) }
			return result.get()
		}
	}
}
