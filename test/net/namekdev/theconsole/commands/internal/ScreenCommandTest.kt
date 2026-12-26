package net.namekdev.theconsole.commands.internal

import net.namekdev.theconsole.scripts.execution.ScriptAssertError
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.view.api.IWindowController
import net.namekdev.theconsole.view.screen.ChosenScreenFallback
import net.namekdev.theconsole.view.screen.CursorVisibleBehavior
import net.namekdev.theconsole.view.screen.ScreenInfo
import net.namekdev.theconsole.view.screen.ScreenMode
import net.namekdev.theconsole.view.utils.WindowSettingsController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class ScreenCommandTest {
	private val s0 = ScreenInfo(0, "\\Display0", true, 0, 0, 1920, 1080, 0, 0, 1920, 1040, 1.0, 1.0)
	private val s1 = ScreenInfo(1, "\\Display1", false, 1920, 0, 2560, 1440, 1920, 0, 2560, 1440, 1.5, 1.5)

	@Test
	fun listsStatusAndUpdatesTypedSettingsDirectlyWhenAvailable() {
		val wc = mock(IWindowController::class.java)
		val settings = WindowSettingsController()
		`when`(wc.screens).thenReturn(listOf(s0, s1))
		`when`(wc.currentScreen).thenReturn(s0)
		`when`(wc.getHeightRatioForCurrentScreen()).thenReturn(0.40)
		`when`(wc.setScreen(1)).thenReturn(true)
		`when`(wc.moveToNextScreen()).thenReturn(true)
		`when`(wc.pinScreen(1)).thenReturn(true)

		val output = RecordingConsoleOutput()
		val ctx = ConsoleContext(wc, StubPromptInput(), output)
		val cmd = ScreenCommand(wc, settings)

		val status = cmd.run(ctx, emptyArray()) as String
		assertTrue(status.contains("Mode: cursor"))
		assertTrue(status.contains("Connected screens: 2"))

		val list = cmd.run(ctx, arrayOf("list")) as String
		assertTrue(list.contains("#0 [primary, active]"))
		assertTrue(list.contains("#1 \\Display1"))

		cmd.run(ctx, arrayOf("set", "1"))
		verify(wc).setScreen(1)

		cmd.run(ctx, arrayOf("next"))
		verify(wc).moveToNextScreen()

		cmd.run(ctx, arrayOf("mode", "chosen"))
		assertEquals(ScreenMode.CHOSEN, settings.screenMode)
		assertEquals("Screen mode: chosen", cmd.run(ctx, arrayOf("mode")))
		verify(wc, never()).screenMode = anyString()

		cmd.run(ctx, arrayOf("toggle-mode", "summon-or-hide"))
		assertEquals(CursorVisibleBehavior.SUMMON_OR_HIDE, settings.cursorVisibleBehavior)
		assertEquals("Cursor visible behavior: summon-or-hide", cmd.run(ctx, arrayOf("toggle-mode")))
		verify(wc, never()).cursorVisibleBehavior = anyString()

		cmd.run(ctx, arrayOf("fallback", "cursor"))
		assertEquals(ChosenScreenFallback.CURSOR, settings.chosenScreenFallback)
		assertEquals("Chosen screen fallback: cursor", cmd.run(ctx, arrayOf("fallback")))
		verify(wc, never()).chosenScreenFallback = anyString()

		cmd.run(ctx, arrayOf("pin", "1"))
		verify(wc).pinScreen(1)

		cmd.run(ctx, arrayOf("height", "55"))
		verify(wc).setHeightRatioForCurrentScreen(0.55)

		cmd.run(ctx, arrayOf("height", "reset"))
		verify(wc).resetHeightForCurrentScreen()
	}

	@Test
	fun fallsBackToWindowControllerWhenWindowSettingsIsNull() {
		val wc = mock(IWindowController::class.java)
		`when`(wc.screens).thenReturn(listOf(s0, s1))
		`when`(wc.currentScreen).thenReturn(s0)
		`when`(wc.screenMode).thenReturn("cursor")
		`when`(wc.cursorVisibleBehavior).thenReturn("strict-toggle")
		`when`(wc.chosenScreenFallback).thenReturn("primary")

		val ctx = ConsoleContext(wc, StubPromptInput(), RecordingConsoleOutput())
		val cmd = ScreenCommand(wc, windowSettings = null)

		cmd.run(ctx, arrayOf("mode", "chosen"))
		verify(wc).screenMode = ScreenMode.CHOSEN.key

		cmd.run(ctx, arrayOf("toggle-mode", "summon-or-hide"))
		verify(wc).cursorVisibleBehavior = CursorVisibleBehavior.SUMMON_OR_HIDE.key

		cmd.run(ctx, arrayOf("fallback", "cursor"))
		verify(wc).chosenScreenFallback = ChosenScreenFallback.CURSOR.key
	}

	@Test
	fun completesSubcommandsAndArguments() {
		val wc = mock(IWindowController::class.java)
		`when`(wc.screens).thenReturn(listOf(s0, s1))
		val ctx = ConsoleContext(wc, StubPromptInput(), RecordingConsoleOutput())
		val cmd = ScreenCommand(wc)

		val modeOpts = cmd.completeArgument(ctx, listOf("mode"), "c")
		assertEquals(listOf("cursor", "chosen"), modeOpts.toList())

		val toggleOpts = cmd.completeArgument(ctx, listOf("toggle-mode"), "")
		assertEquals(listOf("strict-toggle", "summon-or-hide"), toggleOpts.toList())

		val fallbackOpts = cmd.completeArgument(ctx, listOf("fallback"), "")
		assertEquals(listOf("primary", "cursor"), fallbackOpts.toList())

		val setOpts = cmd.completeArgument(ctx, listOf("set"), "")
		assertEquals(listOf("primary", "cursor", "0", "1"), setOpts.toList())
	}

	@Test
	fun handlesPercentHeightEdgeCasesRejectsInvalidHeightsAndMatchesStatusCaseInsensitively() {
		val wc = mock(IWindowController::class.java)
		val settings = WindowSettingsController()
		`when`(wc.screens).thenReturn(listOf(s0, s1))
		`when`(wc.currentScreen).thenReturn(s0)
		`when`(wc.getHeightRatioForCurrentScreen()).thenReturn(0.40)

		val output = RecordingConsoleOutput()
		val ctx = ConsoleContext(wc, StubPromptInput(), output)
		val cmd = ScreenCommand(wc, settings)

		// Case-insensitive "STATUS" subcommand
		val status = cmd.run(ctx, arrayOf("STATUS")) as String
		assertTrue(status.contains("Mode: cursor"))
		assertTrue(status.contains("Connected screens: 2"))

		// Explicit percent signs on small numbers divide by 100 (clamped to 15%, NOT 100% / 50%)
		cmd.run(ctx, arrayOf("height", "1%"))
		verify(wc).setHeightRatioForCurrentScreen(0.01)
		assertTrue(output.texts.last().contains("15%"))

		cmd.run(ctx, arrayOf("height", "0.5%"))
		verify(wc).setHeightRatioForCurrentScreen(0.005)
		assertTrue(output.texts.last().contains("15%"))

		// Non-finite and non-positive values must fail with assertion error and not touch windowController
		val wcInvalid = mock(IWindowController::class.java)
		val ctxInvalid = ConsoleContext(wcInvalid, StubPromptInput(), RecordingConsoleOutput())
		val cmdInvalid = ScreenCommand(wcInvalid, settings)

		for (bad in listOf("NaN", "Infinity", "-Infinity", "0", "0%", "-5", "-5%")) {
			try {
				cmdInvalid.run(ctxInvalid, arrayOf("height", bad))
				fail("Expected error for invalid height '$bad'")
			} catch (_: ScriptAssertError) {
				// Expected assertion failure from jsUtils.assertError
			}
		}
		verify(wcInvalid, never()).setHeightRatioForCurrentScreen(anyDouble())
	}
}
