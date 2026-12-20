package net.namekdev.theconsole

import java.io.IOException
import java.util.Arrays
import javafx.application.Platform
import javafx.embed.swing.JFXPanel
import javax.swing.SwingUtilities
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.utils.SingleInstanceLock
import net.namekdev.theconsole.view.ConsoleApp

class Main {
	static val MSG_OPEN = "open"

	static volatile ConsoleApp app
	static SingleInstanceLock instanceLock

	def static void main(String[] args) {
		try {
			instanceLock = SingleInstanceLock.tryAcquire(PathUtils.appSettingsDir, [msg |
				if (MSG_OPEN.equals(msg) && app !== null) {
					app.show()
				}
			])
		}
		catch (IOException exc) {
			exc.printStackTrace()
		}

		if (instanceLock === null) {
			// one instance is already running, inform it to open and exit
			SingleInstanceLock.sendMessage(PathUtils.appSettingsDir, MSG_OPEN)
			return
		}

		Runtime.getRuntime().addShutdownHook(new Thread([
			if (app !== null) {
				app.dispose()
			}
			if (instanceLock !== null) {
				instanceLock.close()
			}
		], "TheConsole-Shutdown"))

		SwingUtilities.invokeLater [
			// initialize JavaFX toolkit inside Swing
			new JFXPanel()

			Platform.runLater [
				val visible = Arrays.asList(args).exists[arg | arg.equals('-showOnStart')]
				app = new ConsoleApp(visible)
			]
		]
	}
}
