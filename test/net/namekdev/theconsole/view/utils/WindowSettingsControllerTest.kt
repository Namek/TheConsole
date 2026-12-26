package net.namekdev.theconsole.view.utils

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import net.namekdev.theconsole.utils.Database
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor
import net.namekdev.theconsole.view.hotkey.GlobalHotkey
import net.namekdev.theconsole.view.screen.ChosenScreenFallback
import net.namekdev.theconsole.view.screen.CursorVisibleBehavior
import net.namekdev.theconsole.view.screen.ScreenInfo
import net.namekdev.theconsole.view.screen.ScreenLayoutCalculator
import net.namekdev.theconsole.view.screen.ScreenMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class WindowSettingsControllerTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	private val screenA = ScreenInfo(
		index = 0,
		id = "\\Display0",
		primary = true,
		x = 0,
		y = 0,
		width = 2048,
		height = 1152,
		usableX = 0,
		usableY = 0,
		usableWidth = 2048,
		usableHeight = 1104,
		scaleX = 1.5,
		scaleY = 1.5,
	)

	private val screenB = ScreenInfo(
		index = 1,
		id = "\\Display1",
		primary = false,
		x = -1920,
		y = 0,
		width = 1920,
		height = 1080,
		usableX = -1920,
		usableY = 0,
		usableWidth = 1920,
		usableHeight = 1080,
		scaleX = 1.0,
		scaleY = 1.0,
	)

	@Test
	fun defaultsAreSensibleWithoutStorage() {
		val controller = WindowSettingsController()
		assertEquals(WindowSettingsController.DEFAULT_OPACITY, controller.opacity, 0.001f)
		assertEquals(ScreenMode.CURSOR, controller.screenMode)
		assertEquals(CursorVisibleBehavior.STRICT_TOGGLE, controller.cursorVisibleBehavior)
		assertEquals(ChosenScreenFallback.PRIMARY, controller.chosenScreenFallback)
		assertNull(controller.chosenScreen)
		assertEquals(GlobalHotkey.DEFAULT, controller.globalHotkey)
		assertEquals(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO, controller.getHeightRatio(screenA), 0.0001)
	}

	@Test
	fun persistsAndReloadsAllSettingsAndPerScreenHeights() {
		val dbFile = tempFolder.newFile("window-settings.db")
		val db1 = Database()
		db1.load(dbFile.absolutePath)

		val changes = AtomicInteger(0)
		val c1 = WindowSettingsController(db1.viewSection)
		val sub = c1.addChangeListener { changes.incrementAndGet() }

		val customHotkey = GlobalHotkey(NativeKeyEvent.VC_SPACE, ctrl = true, alt = true, shift = false, meta = false)
		c1.setOpacity(0.72f)
		c1.setScreenMode(ScreenMode.CHOSEN)
		c1.setCursorVisibleBehavior(CursorVisibleBehavior.SUMMON_OR_HIDE)
		c1.setChosenScreenFallback(ChosenScreenFallback.CURSOR)
		c1.setChosenScreen(screenB.fingerprint)
		c1.setGlobalHotkey(customHotkey)
		c1.setHeightRatio(screenA, 0.62)
		c1.setHeightRatio(screenB, 0.28)
		sub.close()

		assertTrue("Change listener should have fired for updates", changes.get() >= 8)

		val db2 = Database()
		db2.load(dbFile.absolutePath)
		val c2 = WindowSettingsController(db2.viewSection)

		assertEquals(0.72f, c2.opacity, 0.001f)
		assertEquals(ScreenMode.CHOSEN, c2.screenMode)
		assertEquals(CursorVisibleBehavior.SUMMON_OR_HIDE, c2.cursorVisibleBehavior)
		assertEquals(ChosenScreenFallback.CURSOR, c2.chosenScreenFallback)
		assertEquals(screenB.fingerprint, c2.chosenScreen)
		assertEquals(customHotkey, c2.globalHotkey)
		assertEquals(0.62, c2.getHeightRatio(screenA), 0.0001)
		assertEquals(0.28, c2.getHeightRatio(screenB), 0.0001)

		// Even if screenA is renumbered by OS, same geometry still retrieves its height
		val renumberedA = screenA.copy(id = "\\Display9")
		assertEquals(0.62, c2.getHeightRatio(renumberedA), 0.0001)
	}

	@Test
	fun resetHeightAndResetDefaultsWorkAndPersist() {
		val dbFile = tempFolder.newFile("window-reset.db")
		val db = Database()
		db.load(dbFile.absolutePath)

		val c = WindowSettingsController(db.viewSection)
		c.setHeightRatio(screenA, 0.75)
		c.setHeightRatio(screenB, 0.30)
		c.resetHeightRatio(screenA)

		assertEquals(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO, c.getHeightRatio(screenA), 0.0001)
		assertEquals(0.30, c.getHeightRatio(screenB), 0.0001)

		c.setScreenMode(ScreenMode.PRIMARY)
		c.setOpacity(0.50f)
		c.resetDefaults()

		assertEquals(ScreenMode.CURSOR, c.screenMode)
		assertEquals(WindowSettingsController.DEFAULT_OPACITY, c.opacity, 0.001f)
		assertEquals(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO, c.getHeightRatio(screenB), 0.0001)
		assertEquals(GlobalHotkey.DEFAULT, c.globalHotkey)
	}

	@Test
	fun clampsCorruptAndOutOfRangeValues() {
		val dbFile = tempFolder.newFile("window-corrupt.db")
		val db = Database()
		db.load(dbFile.absolutePath)
		val section = db.viewSection.getSection(WindowSettingsController.WINDOW_SECTION_KEY, true)
		section.root.set(WindowSettingsController.OPACITY_KEY, 99.0f)
		section.root.set(WindowSettingsController.SCREEN_MODE_KEY, "nonexistent-mode")
		section.root.set(WindowSettingsController.CURSOR_VISIBLE_BEHAVIOR_KEY, "garbage")
		section.root.set(WindowSettingsController.CHOSEN_SCREEN_FALLBACK_KEY, "nope")
		section.save()

		val db2 = Database()
		db2.load(dbFile.absolutePath)
		val c = WindowSettingsController(db2.viewSection)
		assertEquals(WindowSettingsController.MAX_OPACITY, c.opacity, 0.001f)
		assertEquals(ScreenMode.CURSOR, c.screenMode)
		assertEquals(CursorVisibleBehavior.STRICT_TOGGLE, c.cursorVisibleBehavior)
		assertEquals(ChosenScreenFallback.PRIMARY, c.chosenScreenFallback)
	}

	@Test
	fun readersDoNotBlockWhileStorageSaveIsInProgress() {
		val saveEntered = CountDownLatch(1)
		val allowSaveFinish = CountDownLatch(1)

		val windowRoot = Json.`object`()
		val windowSection = mock(ISectionAccessor::class.java)
		val viewSection = mock(ISectionAccessor::class.java)
		`when`(windowSection.root).thenReturn(windowRoot)
		`when`(windowSection.withRootLocked(anyRootAction())).thenAnswer { inv ->
			inv.getArgument<(JsonObject) -> Any?>(0).invoke(windowRoot)
		}
		`when`(viewSection.getSection(WindowSettingsController.WINDOW_SECTION_KEY, true)).thenReturn(windowSection)
		doAnswer {
			saveEntered.countDown()
			assertTrue("Timed out waiting to release save()", allowSaveFinish.await(5, TimeUnit.SECONDS))
			null
		}.`when`(windowSection).save()

		val controller = WindowSettingsController(viewSection)
		val executor = Executors.newSingleThreadExecutor()
		try {
			val writeFuture = executor.submit {
				controller.setScreenMode(ScreenMode.PRIMARY)
			}
			assertTrue("Expected save() to be entered", saveEntered.await(5, TimeUnit.SECONDS))

			// Readers must not be blocked on WindowSettingsController's lock while section.save() runs
			assertEquals(ScreenMode.PRIMARY, controller.screenMode)
			assertEquals(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO, controller.getHeightRatio(screenA), 0.0001)

			allowSaveFinish.countDown()
			writeFuture.get(5, TimeUnit.SECONDS)
		} finally {
			allowSaveFinish.countDown()
			executor.shutdownNow()
		}
	}

	@Test
	fun x11SharedIdsDoNotLeakHeightsAndResolutionChangeSupportsResetAndReplaceWithoutDuplicates() {
		val dbFile = tempFolder.newFile("window-x11-rescaled.db")
		val db = Database()
		db.load(dbFile.absolutePath)
		val c = WindowSettingsController(db.viewSection)

		// (c) Two X11 ":0.0" monitors must not leak saved height to an unresized monitor
		val x11Monitor1 = screenA.copy(id = ":0.0", x = 0, y = 0, width = 1920, height = 1080)
		val x11Monitor2 = screenB.copy(id = ":0.0", x = 1920, y = 0, width = 1920, height = 1080)
		c.setHeightRatio(x11Monitor1, 0.65)
		assertEquals(0.65, c.getHeightRatio(x11Monitor1), 0.0001)
		assertEquals(
			"Unresized second X11 :0.0 monitor must keep default height ratio",
			ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO,
			c.getHeightRatio(x11Monitor2),
			0.0001,
		)

		// (d) Changing resolution/scaling on a monitor allows resetHeightRatio and setHeightRatio without duplicates
		val dbFile2 = tempFolder.newFile("window-rescaled.db")
		val db2 = Database()
		db2.load(dbFile2.absolutePath)
		val c2 = WindowSettingsController(db2.viewSection)
		val windowRoot = db2.viewSection.getSection(WindowSettingsController.WINDOW_SECTION_KEY, true).root

		c2.setHeightRatio(screenA, 0.62)
		val rescaledScreenA = screenA.copy(width = 2560, height = 1440, usableWidth = 2560, usableHeight = 1392)

		assertEquals(0.62, c2.getHeightRatio(rescaledScreenA), 0.0001)

		// Replacing height after resolution change updates in-place (no duplicate entries)
		assertTrue(c2.setHeightRatio(rescaledScreenA, 0.52))
		assertEquals(0.52, c2.getHeightRatio(rescaledScreenA), 0.0001)
		assertEquals(1, windowRoot.get(WindowSettingsController.SCREEN_HEIGHTS_KEY).asArray().size())

		// Resetting height after another resolution change cleanly removes the matched entry
		val rescaledAgain = screenA.copy(width = 3840, height = 2160, usableWidth = 3840, usableHeight = 2112)
		assertTrue(c2.resetHeightRatio(rescaledAgain))
		assertEquals(ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO, c2.getHeightRatio(rescaledAgain), 0.0001)
		assertEquals(0, windowRoot.get(WindowSettingsController.SCREEN_HEIGHTS_KEY).asArray().size())
	}

	@Test
	fun malformedChosenScreenDecimalOrOverflowDoesNotDropHotkeyOrScreenHeights() {
		val dbFile = tempFolder.newFile("window-malformed-numbers.db")
		val customHotkey = GlobalHotkey(NativeKeyEvent.VC_SPACE, ctrl = true, alt = true, shift = false, meta = false)

		val db1 = Database()
		db1.load(dbFile.absolutePath)
		val windowSection = db1.viewSection.getSection(WindowSettingsController.WINDOW_SECTION_KEY, true)
		windowSection.withRootLocked { root ->
			root.set(WindowSettingsController.OPACITY_KEY, 0.70f)
			root.set(WindowSettingsController.SCREEN_MODE_KEY, ScreenMode.CHOSEN.key)
			// Decimal and 64-bit overflow values cause minimal-json JsonValue.asInt() to throw NumberFormatException
			root.set(
				WindowSettingsController.CHOSEN_SCREEN_KEY,
				Json.`object`()
					.add("id", "\\Display1")
					.add("x", 10.5)
					.add("y", 0)
					.add("width", 9999999999999L)
					.add("height", 1080),
			)
			root.set(WindowSettingsController.GLOBAL_HOTKEY_KEY, customHotkey.toJson())
			root.set(
				WindowSettingsController.SCREEN_HEIGHTS_KEY,
				Json.array()
					.add(
						Json.`object`()
							.add(
								"screen",
								Json.`object`()
									.add("id", "\\Broken")
									.add("x", 1.25)
									.add("y", 0)
									.add("width", 1920)
									.add("height", 1080),
							)
							.add("heightRatio", 0.55),
					)
					.add(
						Json.`object`()
							.add("screen", screenA.fingerprint.toJson())
							.add("heightRatio", 0.64),
					),
			)
		}
		windowSection.save()

		val db2 = Database()
		db2.load(dbFile.absolutePath)
		val loaded = WindowSettingsController(db2.viewSection)

		assertEquals(0.70f, loaded.opacity, 0.001f)
		assertEquals(ScreenMode.CHOSEN, loaded.screenMode)
		assertNull("Malformed chosenScreen must fall back to null", loaded.chosenScreen)
		assertEquals("Valid globalHotkey after malformed chosenScreen must still load", customHotkey, loaded.globalHotkey)
		assertEquals("Valid screenHeights entry must still load", 0.64, loaded.getHeightRatio(screenA), 0.0001)

		// GlobalHotkey.fromJson must also guard decimal/overflow keyCode safely
		assertNull(
			GlobalHotkey.fromJson(
				Json.`object`()
					.add("keyCode", 57.5)
					.add("ctrl", true),
			)
		)
	}

	@Test
	fun concurrentWindowSettingsUpdatesAndDatabaseSavesDoNotThrowOrCorruptJson() {
		val dbFile = tempFolder.newFile("window-concurrent.db")
		val db = Database()
		db.load(dbFile.absolutePath)
		val controller = WindowSettingsController(db.viewSection)

		val failure = AtomicReference<Throwable?>(null)
		val startLatch = CountDownLatch(1)
		val executor = Executors.newFixedThreadPool(3)
		try {
			val f1 = executor.submit {
				try {
					startLatch.await(5, TimeUnit.SECONDS)
					for (i in 0 until 80) {
						controller.setOpacity(0.30f + (i % 60) / 100.0f)
						controller.setScreenMode(if (i % 2 == 0) ScreenMode.CURSOR else ScreenMode.CHOSEN)
						controller.setChosenScreen(if (i % 2 == 0) screenA.fingerprint else null)
					}
				} catch (t: Throwable) {
					failure.compareAndSet(null, t)
				}
			}
			val f2 = executor.submit {
				try {
					startLatch.await(5, TimeUnit.SECONDS)
					for (i in 0 until 80) {
						controller.setHeightRatio(screenA, 0.25 + (i % 50) / 100.0)
						controller.setHeightRatio(screenB, 0.30 + (i % 40) / 100.0)
						if (i % 5 == 0) {
							controller.resetHeightRatio(screenB)
						}
					}
				} catch (t: Throwable) {
					failure.compareAndSet(null, t)
				}
			}
			val f3 = executor.submit {
				try {
					startLatch.await(5, TimeUnit.SECONDS)
					val aliases = db.aliasesSection
					for (i in 0 until 80) {
						aliases.set("alias_$i", "cmd_$i")
						db.save()
					}
				} catch (t: Throwable) {
					failure.compareAndSet(null, t)
				}
			}

			startLatch.countDown()
			f1.get(30, TimeUnit.SECONDS)
			f2.get(30, TimeUnit.SECONDS)
			f3.get(30, TimeUnit.SECONDS)

			assertNull("Unexpected concurrent exception: ${failure.get()}", failure.get())

			// Reload saved DB from disk to verify valid, uncorrupted JSON
			val reloadedDb = Database()
			reloadedDb.load(dbFile.absolutePath)
			val reloadedController = WindowSettingsController(reloadedDb.viewSection)
			assertTrue(reloadedController.opacity in WindowSettingsController.MIN_OPACITY..WindowSettingsController.MAX_OPACITY)
			assertTrue(reloadedController.getHeightRatio(screenA) in ScreenLayoutCalculator.MIN_HEIGHT_RATIO..ScreenLayoutCalculator.MAX_HEIGHT_RATIO)
		} finally {
			executor.shutdownNow()
		}
	}

	private fun anyRootAction(): (JsonObject) -> Any? {
		any<(JsonObject) -> Any?>()
		return { null }
	}
}
