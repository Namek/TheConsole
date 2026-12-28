package net.namekdev.theconsole.view

import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import java.awt.AWTException
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.image.BufferedImage
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger
import javafx.scene.Scene
import javafx.scene.layout.Pane
import javax.swing.WindowConstants
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.view.hotkey.GlobalHotkey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleTrayIconTest {
	private class FakeTrayHandle(
		override var isInstalled: Boolean = true,
	) : ConsoleTrayIcon.TrayHandle {
		var tooltip: String = ""
		var toggleLabel: String = ""
		var removeCount: Int = 0

		override fun updateTooltip(tooltip: String) {
			this.tooltip = tooltip
		}

		override fun updateToggleLabel(label: String) {
			this.toggleLabel = label
		}

		override fun remove() {
			isInstalled = false
			removeCount++
		}
	}

	private class FakeTrayAdapter(
		private val supported: Boolean = true,
	) : ConsoleTrayIcon.TrayAdapter {
		var installCalls = 0
		var lastToggleOnLeftClick: Boolean? = null
		var handle: FakeTrayHandle? = null
		var toggleAction: (() -> Unit)? = null
		var scriptsAction: (() -> Unit)? = null
		var settingsAction: (() -> Unit)? = null
		var exitAction: (() -> Unit)? = null

		override fun isSupported(): Boolean = supported

		override fun install(
			image: Image,
			tooltip: String,
			toggleLabel: String,
			toggleOnLeftClick: Boolean,
			onToggleConsole: () -> Unit,
			onOpenScriptsFolder: () -> Unit,
			onOpenSettings: () -> Unit,
			onExit: () -> Unit,
			onError: (String, Throwable) -> Unit,
		): ConsoleTrayIcon.TrayHandle? {
			if (!supported) return null
			installCalls++
			lastToggleOnLeftClick = toggleOnLeftClick
			toggleAction = onToggleConsole
			scriptsAction = onOpenScriptsFolder
			settingsAction = onOpenSettings
			exitAction = onExit
			return FakeTrayHandle().also {
				it.tooltip = tooltip
				it.toggleLabel = toggleLabel
				handle = it
			}
		}
	}

	private fun dummyImage(): Image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)

	@Test
	fun installsWithFormattedTooltipMenuAndLeftClickToggleOnWindows() {
		val adapter = FakeTrayAdapter()
		var toggles = 0
		var scripts = 0
		var settings = 0
		var exits = 0

		val tray = ConsoleTrayIcon(
			onToggleConsole = { toggles++ },
			onOpenScriptsFolder = { scripts++ },
			onOpenSettings = { settings++ },
			onExit = { exits++ },
			initialHotkey = GlobalHotkey.DEFAULT,
			isMac = false,
			trayAdapter = adapter,
			imageProvider = { dummyImage() },
		)

		assertTrue(tray.install())
		assertTrue(tray.isInstalled)
		assertEquals(1, adapter.installCalls)
		assertEquals(true, adapter.lastToggleOnLeftClick)
		assertEquals("The Console (Ctrl+`)", adapter.handle!!.tooltip)
		assertEquals("Show / Hide Console (Ctrl+`)", adapter.handle!!.toggleLabel)

		adapter.toggleAction!!.invoke()
		adapter.scriptsAction!!.invoke()
		adapter.settingsAction!!.invoke()
		adapter.exitAction!!.invoke()
		assertEquals(1, toggles)
		assertEquals(1, scripts)
		assertEquals(1, settings)
		assertEquals(1, exits)

		tray.dispose()
		tray.dispose() // idempotent
		assertFalse(tray.isInstalled)
		assertEquals(1, adapter.handle!!.removeCount)
	}

	@Test
	fun disablesLeftClickToggleOnMacOsSoMenuBarPopupOpensCleanly() {
		val adapter = FakeTrayAdapter()
		val tray = ConsoleTrayIcon(
			onToggleConsole = {},
			onOpenScriptsFolder = {},
			onOpenSettings = {},
			onExit = {},
			isMac = true,
			trayAdapter = adapter,
			imageProvider = { dummyImage() },
		)

		assertTrue(tray.install())
		assertEquals(false, adapter.lastToggleOnLeftClick)

		tray.updateHotkey(
			GlobalHotkey(
				ctrl = false,
				alt = true,
				shift = false,
				meta = false,
				keyCode = NativeKeyEvent.VC_SPACE,
			)
		)
		assertEquals("The Console (Option+Space)", adapter.handle!!.tooltip)
		assertEquals("Show / Hide Console (Option+Space)", adapter.handle!!.toggleLabel)
	}

	@Test
	fun updatesTooltipAndMenuLabelWhenHotkeyChanges() {
		val adapter = FakeTrayAdapter()
		val tray = ConsoleTrayIcon(
			onToggleConsole = {},
			onOpenScriptsFolder = {},
			onOpenSettings = {},
			onExit = {},
			initialHotkey = GlobalHotkey.DEFAULT,
			isMac = false,
			trayAdapter = adapter,
			imageProvider = { dummyImage() },
		)

		assertTrue(tray.install())
		val newHotkey = GlobalHotkey(
			ctrl = false,
			alt = true,
			shift = false,
			meta = false,
			keyCode = NativeKeyEvent.VC_SPACE,
		)
		tray.updateHotkey(newHotkey)

		assertEquals("The Console (Alt+Space)", adapter.handle!!.tooltip)
		assertEquals("Show / Hide Console (Alt+Space)", adapter.handle!!.toggleLabel)
	}

	@Test
	fun gracefullyNoOpsWhenSystemTrayUnsupportedOrImageMissing() {
		val unsupported = FakeTrayAdapter(supported = false)
		val tray1 = ConsoleTrayIcon(
			onToggleConsole = {},
			onOpenScriptsFolder = {},
			onOpenSettings = {},
			onExit = {},
			trayAdapter = unsupported,
			imageProvider = { dummyImage() },
		)
		assertFalse(tray1.install())
		assertFalse(tray1.isInstalled)

		val supported = FakeTrayAdapter(supported = true)
		val tray2 = ConsoleTrayIcon(
			onToggleConsole = {},
			onOpenScriptsFolder = {},
			onOpenSettings = {},
			onExit = {},
			trayAdapter = supported,
			imageProvider = { null },
		)
		assertFalse(tray2.install())
		assertFalse(tray2.isInstalled)
		assertEquals(0, supported.installCalls)
	}

	@Test
	fun boundedEdtRemovalRunsImmediatelyWhenAlreadyOnEdt() {
		var dispatched = false
		var removed = 0
		val completed = ConsoleTrayIcon.removeOnEdtBounded(
			onEdt = true,
			dispatchLater = { dispatched = true },
			timeoutMillis = 50L,
		) {
			removed++
		}

		assertTrue(completed)
		assertFalse(dispatched)
		assertEquals(1, removed)
	}

	@Test
	fun boundedEdtRemovalCompletesWhenDispatcherPumps() {
		val removed = AtomicInteger(0)
		val completed = ConsoleTrayIcon.removeOnEdtBounded(
			onEdt = false,
			dispatchLater = { task ->
				Thread({ task.run() }, "fake-edt").start()
			},
			timeoutMillis = 500L,
		) {
			removed.incrementAndGet()
		}

		assertTrue(completed)
		assertEquals(1, removed.get())
	}

	@Test
	fun boundedEdtRemovalDoesNotDeadlockWhenEdtIsBlocked() {
		var queuedTask: Runnable? = null
		val startNanos = System.nanoTime()
		val completed = ConsoleTrayIcon.removeOnEdtBounded(
			onEdt = false,
			dispatchLater = { task -> queuedTask = task }, // simulates blocked/stopped EDT
			timeoutMillis = 50L,
		) {
			// never invoked while EDT is blocked
		}
		val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

		assertFalse(completed)
		assertTrue("Expected removal task to be queued", queuedTask != null)
		assertTrue("Bounded wait took unexpectedly long: ${elapsedMs}ms", elapsedMs < 500L)
	}

	@Test
	fun undecoratedUtilityWindowDoesNotUseExitOnClose() {
		if (GraphicsEnvironment.isHeadless()) return
		FxTestSupport.initJavaFxToolkit()
		val scene = FxTestSupport.runOnFxThread { Scene(Pane()) }
		var closeOp = -1
		EventQueue.invokeAndWait {
			val win = UndecoratedUtilityWindow(scene)
			try {
				closeOp = win.defaultCloseOperation
			} finally {
				win.dispose()
			}
		}
		assertEquals(WindowConstants.DO_NOTHING_ON_CLOSE, closeOp)
	}

	@Test
	fun awtAdapterConstructsNativeIconOnEdtAndPreservesPreInstallHotkeyUpdates() {
		val edtQueue = ArrayDeque<Runnable>()
		var onEdt = false
		var createdOnEdt = false
		var createdCount = 0
		var currentTooltip = ""
		var currentToggleLabel = ""
		var removedCount = 0

		val adapter = ConsoleTrayIcon.AwtSystemTrayAdapter(
			isSupportedCheck = { true },
			isOnEdt = { onEdt },
			dispatchLater = { edtQueue.addLast(it) },
			removeTimeoutMs = 50L,
			createAndAddNativeIcon = { _, tooltip, toggleLabel, _, _, _, _, _ ->
				createdOnEdt = onEdt
				createdCount++
				currentTooltip = tooltip
				currentToggleLabel = toggleLabel
				object : ConsoleTrayIcon.NativeTrayBindings {
					override fun updateTooltip(tooltip: String) {
						currentTooltip = tooltip
					}

					override fun updateToggleLabel(label: String) {
						currentToggleLabel = label
					}

					override fun remove() {
						removedCount++
					}
				}
			},
		)

		val tray = ConsoleTrayIcon(
			onToggleConsole = {},
			onOpenScriptsFolder = {},
			onOpenSettings = {},
			onExit = {},
			initialHotkey = GlobalHotkey.DEFAULT,
			isMac = false,
			trayAdapter = adapter,
			imageProvider = { dummyImage() },
		)

		assertTrue(tray.install())
		// Off-EDT install must not construct AWT components yet and must not claim installed prematurely.
		assertEquals(0, createdCount)
		assertFalse(tray.isInstalled)

		// Update hotkey before the queued EDT install task runs.
		val updatedHotkey = GlobalHotkey(
			ctrl = false,
			alt = true,
			shift = false,
			meta = false,
			keyCode = NativeKeyEvent.VC_SPACE,
		)
		tray.updateHotkey(updatedHotkey)
		assertFalse(tray.isInstalled)

		// Pump the simulated AWT EDT queue.
		onEdt = true
		while (edtQueue.isNotEmpty()) {
			edtQueue.removeFirst().run()
		}
		onEdt = false

		assertTrue(createdOnEdt)
		assertEquals(1, createdCount)
		assertTrue(tray.isInstalled)
		assertEquals("The Console (Alt+Space)", currentTooltip)
		assertEquals("Show / Hide Console (Alt+Space)", currentToggleLabel)

		// Dispose on EDT and verify native removal runs once.
		onEdt = true
		tray.dispose()
		onEdt = false
		assertFalse(tray.isInstalled)
		assertEquals(1, removedCount)
	}

	@Test
	fun awtAdapterReportsDeferredInstallFailureAndKeepsIsInstalledFalse() {
		val edtQueue = ArrayDeque<Runnable>()
		var onEdt = false
		val errors = mutableListOf<Pair<String, Throwable>>()

		val adapter = ConsoleTrayIcon.AwtSystemTrayAdapter(
			isSupportedCheck = { true },
			isOnEdt = { onEdt },
			dispatchLater = { edtQueue.addLast(it) },
			createAndAddNativeIcon = { _, _, _, _, _, _, _, _ ->
				throw AWTException("tray not ready")
			},
		)

		val tray = ConsoleTrayIcon(
			onToggleConsole = {},
			onOpenScriptsFolder = {},
			onOpenSettings = {},
			onExit = {},
			onInstallError = { msg, err -> errors.add(msg to err) },
			trayAdapter = adapter,
			imageProvider = { dummyImage() },
		)

		assertTrue(tray.install())
		assertFalse(tray.isInstalled)
		assertTrue(errors.isEmpty())

		onEdt = true
		while (edtQueue.isNotEmpty()) {
			edtQueue.removeFirst().run()
		}
		onEdt = false

		assertFalse(tray.isInstalled)
		assertEquals(1, errors.size)
		assertTrue(errors[0].first.contains("tray not ready"))
		assertTrue(errors[0].second is AWTException)
	}

	@Test
	fun awtAdapterSkipsNativeCreationWhenDisposedBeforeEdtTaskRuns() {
		val edtQueue = ArrayDeque<Runnable>()
		var onEdt = false
		var createdCount = 0

		val adapter = ConsoleTrayIcon.AwtSystemTrayAdapter(
			isSupportedCheck = { true },
			isOnEdt = { onEdt },
			dispatchLater = { edtQueue.addLast(it) },
			removeTimeoutMs = 10L,
			createAndAddNativeIcon = { _, _, _, _, _, _, _, _ ->
				createdCount++
				object : ConsoleTrayIcon.NativeTrayBindings {
					override fun updateTooltip(tooltip: String) {}
					override fun updateToggleLabel(label: String) {}
					override fun remove() {}
				}
			},
		)

		val tray = ConsoleTrayIcon(
			onToggleConsole = {},
			onOpenScriptsFolder = {},
			onOpenSettings = {},
			onExit = {},
			trayAdapter = adapter,
			imageProvider = { dummyImage() },
		)

		assertTrue(tray.install())
		tray.dispose()

		onEdt = true
		while (edtQueue.isNotEmpty()) {
			edtQueue.removeFirst().run()
		}
		onEdt = false

		assertEquals(0, createdCount)
		assertFalse(tray.isInstalled)
	}
}
