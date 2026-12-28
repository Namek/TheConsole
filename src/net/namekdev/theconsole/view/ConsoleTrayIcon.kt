package net.namekdev.theconsole.view

import java.awt.AWTException
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.view.hotkey.GlobalHotkey

class ConsoleTrayIcon internal constructor(
	private val onToggleConsole: () -> Unit,
	private val onOpenScriptsFolder: () -> Unit,
	private val onOpenSettings: () -> Unit,
	private val onExit: () -> Unit,
	initialHotkey: GlobalHotkey = GlobalHotkey.DEFAULT,
	private val onInstallError: (String, Throwable) -> Unit = { _, _ -> },
	private val isMac: Boolean = PathUtils.IS_MAC,
	private val trayAdapter: TrayAdapter = AwtSystemTrayAdapter(),
	private val imageProvider: () -> Image? = { AppIcons.trayIconImage() },
) {
	internal interface TrayHandle {
		val isInstalled: Boolean
		fun updateTooltip(tooltip: String)
		fun updateToggleLabel(label: String)
		fun remove()
	}

	internal interface NativeTrayBindings {
		fun updateTooltip(tooltip: String)
		fun updateToggleLabel(label: String)
		fun remove()
	}

	internal interface TrayAdapter {
		fun isSupported(): Boolean
		fun install(
			image: Image,
			tooltip: String,
			toggleLabel: String,
			toggleOnLeftClick: Boolean,
			onToggleConsole: () -> Unit,
			onOpenScriptsFolder: () -> Unit,
			onOpenSettings: () -> Unit,
			onExit: () -> Unit,
			onError: (String, Throwable) -> Unit,
		): TrayHandle?
	}

	private val disposed = AtomicBoolean(false)
	private val handleRef = AtomicReference<TrayHandle?>(null)
	@Volatile
	private var currentHotkey: GlobalHotkey = initialHotkey

	val isInstalled: Boolean
		get() = !disposed.get() && (handleRef.get()?.isInstalled == true)

	fun install(): Boolean {
		if (disposed.get() || !trayAdapter.isSupported()) {
			return false
		}
		val image = imageProvider() ?: return false
		val hotkey = currentHotkey
		val handle = trayAdapter.install(
			image = image,
			tooltip = formatTooltip(hotkey, isMac),
			toggleLabel = formatToggleMenuLabel(hotkey, isMac),
			toggleOnLeftClick = !isMac,
			onToggleConsole = onToggleConsole,
			onOpenScriptsFolder = onOpenScriptsFolder,
			onOpenSettings = onOpenSettings,
			onExit = onExit,
			onError = onInstallError,
		) ?: return false

		if (disposed.get()) {
			handle.remove()
			return false
		}

		handleRef.getAndSet(handle)?.remove()
		return true
	}

	fun updateHotkey(hotkey: GlobalHotkey) {
		currentHotkey = hotkey
		if (disposed.get()) return
		handleRef.get()?.let { handle ->
			handle.updateTooltip(formatTooltip(hotkey, isMac))
			handle.updateToggleLabel(formatToggleMenuLabel(hotkey, isMac))
		}
	}

	fun dispose() {
		if (!disposed.compareAndSet(false, true)) return
		handleRef.getAndSet(null)?.remove()
	}

	internal class AwtSystemTrayAdapter internal constructor(
		private val isSupportedCheck: () -> Boolean = { !GraphicsEnvironment.isHeadless() && SystemTray.isSupported() },
		private val isOnEdt: () -> Boolean = { EventQueue.isDispatchThread() },
		private val dispatchLater: (Runnable) -> Unit = { EventQueue.invokeLater(it) },
		private val removeTimeoutMs: Long = REMOVE_TIMEOUT_MS,
		private val createAndAddNativeIcon: (
			image: Image,
			tooltip: String,
			toggleLabel: String,
			toggleOnLeftClick: Boolean,
			onToggleConsole: () -> Unit,
			onOpenScriptsFolder: () -> Unit,
			onOpenSettings: () -> Unit,
			onExit: () -> Unit,
		) -> NativeTrayBindings = ::createAndAddAwtTrayIcon,
	) : TrayAdapter {
		override fun isSupported(): Boolean = isSupportedCheck()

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
		): TrayHandle? {
			if (!isSupported()) return null

			val removed = AtomicBoolean(false)
			val installed = AtomicBoolean(false)
			val bindingsRef = AtomicReference<NativeTrayBindings?>(null)
			val latestTooltip = AtomicReference(tooltip)
			val latestToggleLabel = AtomicReference(toggleLabel)

			val addTask = Runnable {
				if (removed.get()) return@Runnable
				try {
					val bindings = createAndAddNativeIcon(
						image,
						latestTooltip.get(),
						latestToggleLabel.get(),
						toggleOnLeftClick,
						onToggleConsole,
						onOpenScriptsFolder,
						onOpenSettings,
						onExit,
					)
					if (removed.get()) {
						try {
							bindings.remove()
						} catch (_: Exception) {
						}
						return@Runnable
					}
					bindingsRef.set(bindings)
					installed.set(true)
					// Re-sync in case a hotkey update landed concurrently during native icon creation.
					bindings.updateTooltip(latestTooltip.get())
					bindings.updateToggleLabel(latestToggleLabel.get())
				} catch (exc: AWTException) {
					installed.set(false)
					onError(formatInstallError(exc), exc)
				} catch (exc: UnsupportedOperationException) {
					installed.set(false)
					onError(formatInstallError(exc), exc)
				} catch (exc: SecurityException) {
					installed.set(false)
					onError(formatInstallError(exc), exc)
				}
			}

			if (isOnEdt()) {
				addTask.run()
				if (!installed.get()) return null
			} else {
				dispatchLater(addTask)
			}

			return object : TrayHandle {
				override val isInstalled: Boolean
					get() = installed.get() && !removed.get()

				override fun updateTooltip(tooltip: String) {
					latestTooltip.set(tooltip)
					runOnEdtAsync {
						if (!removed.get()) {
							bindingsRef.get()?.updateTooltip(latestTooltip.get())
						}
					}
				}

				override fun updateToggleLabel(label: String) {
					latestToggleLabel.set(label)
					runOnEdtAsync {
						if (!removed.get()) {
							bindingsRef.get()?.updateToggleLabel(latestToggleLabel.get())
						}
					}
				}

				override fun remove() {
					if (!removed.compareAndSet(false, true)) return
					installed.set(false)
					removeOnEdtBounded(
						onEdt = isOnEdt(),
						dispatchLater = dispatchLater,
						timeoutMillis = removeTimeoutMs,
					) {
						bindingsRef.getAndSet(null)?.let { bindings ->
							try {
								bindings.remove()
							} catch (_: Exception) {
							}
						}
					}
				}
			}
		}

		private fun runOnEdtAsync(action: () -> Unit) {
			if (isOnEdt()) {
				action()
			} else {
				dispatchLater(Runnable { action() })
			}
		}

		companion object {
			private fun formatInstallError(exc: Throwable): String =
				"System tray icon unavailable: ${exc.message ?: exc.javaClass.simpleName}"

			private fun createAndAddAwtTrayIcon(
				image: Image,
				tooltip: String,
				toggleLabel: String,
				toggleOnLeftClick: Boolean,
				onToggleConsole: () -> Unit,
				onOpenScriptsFolder: () -> Unit,
				onOpenSettings: () -> Unit,
				onExit: () -> Unit,
			): NativeTrayBindings {
				val toggleItem = MenuItem(toggleLabel).apply {
					addActionListener { onToggleConsole() }
				}
				val scriptsItem = MenuItem("Open Scripts Folder").apply {
					addActionListener { onOpenScriptsFolder() }
				}
				val settingsItem = MenuItem("Settings...").apply {
					addActionListener { onOpenSettings() }
				}
				val exitItem = MenuItem("Exit").apply {
					addActionListener { onExit() }
				}

				val popup = PopupMenu("The Console").apply {
					add(toggleItem)
					add(scriptsItem)
					add(settingsItem)
					addSeparator()
					add(exitItem)
				}

				val trayIcon = TrayIcon(image, tooltip, popup).apply {
					isImageAutoSize = true
					if (toggleOnLeftClick) {
						addMouseListener(object : MouseAdapter() {
							override fun mouseClicked(e: MouseEvent) {
								if (e.button == MouseEvent.BUTTON1 && !e.isPopupTrigger && e.clickCount == 1) {
									onToggleConsole()
								}
							}
						})
					}
				}

				SystemTray.getSystemTray().add(trayIcon)

				return object : NativeTrayBindings {
					override fun updateTooltip(tooltip: String) {
						trayIcon.toolTip = tooltip
					}

					override fun updateToggleLabel(label: String) {
						toggleItem.label = label
					}

					override fun remove() {
						SystemTray.getSystemTray().remove(trayIcon)
					}
				}
			}
		}
	}

	companion object {
		internal const val REMOVE_TIMEOUT_MS = 500L

		fun formatTooltip(hotkey: GlobalHotkey, isMac: Boolean = PathUtils.IS_MAC): String =
			"The Console (${hotkey.displayString(isMac)})"

		fun formatToggleMenuLabel(hotkey: GlobalHotkey, isMac: Boolean = PathUtils.IS_MAC): String =
			"Show / Hide Console (${hotkey.displayString(isMac)})"

		internal fun removeOnEdtBounded(
			onEdt: Boolean,
			dispatchLater: (Runnable) -> Unit,
			timeoutMillis: Long = REMOVE_TIMEOUT_MS,
			removeAction: () -> Unit,
		): Boolean {
			if (onEdt) {
				removeAction()
				return true
			}
			val latch = CountDownLatch(1)
			dispatchLater(Runnable {
				try {
					removeAction()
				} finally {
					latch.countDown()
				}
			})
			return try {
				latch.await(timeoutMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
			} catch (_: InterruptedException) {
				Thread.currentThread().interrupt()
				false
			}
		}
	}
}
