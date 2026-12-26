package net.namekdev.theconsole

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javafx.application.Platform
import javafx.embed.swing.JFXPanel
import javax.swing.SwingUtilities
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.utils.SingleInstanceLock
import net.namekdev.theconsole.view.ConsoleApp

object Main {
	private const val MSG_OPEN = "open"

	@Volatile
	private var app: ConsoleApp? = null
	private var instanceLock: SingleInstanceLock? = null
	private val exiting = AtomicBoolean(false)

	@JvmStatic
	fun main(args: Array<String>) {
		try {
			instanceLock = SingleInstanceLock.tryAcquire(PathUtils.appSettingsDir) { msg ->
				if (MSG_OPEN == msg) {
					app?.show()
				}
			}
		} catch (exc: IOException) {
			exc.printStackTrace()
		}

		if (instanceLock == null) {
			// one instance is already running, inform it to open and exit
			SingleInstanceLock.sendMessage(PathUtils.appSettingsDir, MSG_OPEN)
			return
		}

		Runtime.getRuntime().addShutdownHook(Thread({
			app?.dispose()
			instanceLock?.close()
		}, "TheConsole-Shutdown"))

		SwingUtilities.invokeLater {
			// initialize JavaFX toolkit inside Swing
			JFXPanel()

			Platform.runLater {
				val visible = args.any { it == "-showOnStart" }
				app = ConsoleApp(visible) { shutdownAndExit() }
			}
		}
	}

	private fun shutdownAndExit() {
		if (!exiting.compareAndSet(false, true)) return
		try {
			instanceLock?.close()
		} finally {
			Platform.exit()
			System.exit(0)
		}
	}
}
