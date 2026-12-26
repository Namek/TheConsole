package net.namekdev.theconsole.view

import java.awt.EventQueue
import java.util.concurrent.atomic.AtomicBoolean
import javafx.application.Platform
import javafx.embed.swing.JFXPanel
import javafx.scene.Scene
import javax.swing.JFrame
import net.namekdev.theconsole.view.screen.AwtScreenProvider
import net.namekdev.theconsole.view.screen.ScreenLayoutCalculator

class UndecoratedUtilityWindow(scene: Scene) : JFrame() {
	val fxContainer: JFXPanel = JFXPanel()
	private val fxLayoutRefreshPending = AtomicBoolean(false)

	init {
		fxContainer.scene = scene
		contentPane.add(fxContainer)

		val initialScreen = AwtScreenProvider().getPrimaryScreen()
		if (initialScreen != null) {
			val initialBounds = ScreenLayoutCalculator.computeDropDownBounds(
				initialScreen,
				ScreenLayoutCalculator.DEFAULT_HEIGHT_RATIO,
			)
			setBounds(initialBounds.x, initialBounds.y, initialBounds.width, initialBounds.height)
		} else {
			setBounds(0, 0, 800, 360)
		}

		title = "The Console"
		AppIcons.swingWindowIcons().takeIf { it.isNotEmpty() }?.let { iconImages = it }
		type = Type.UTILITY
		isUndecorated = true
		isAlwaysOnTop = true
		defaultCloseOperation = DO_NOTHING_ON_CLOSE
	}

	fun refreshEmbeddedFxForDpiChange() {
		val refreshSwing = Runnable {
			fxContainer.revalidate()
			fxContainer.repaint()
		}
		if (EventQueue.isDispatchThread()) {
			refreshSwing.run()
		} else {
			EventQueue.invokeLater(refreshSwing)
		}

		if (fxLayoutRefreshPending.compareAndSet(false, true)) {
			try {
				Platform.runLater {
					fxLayoutRefreshPending.set(false)
					fxContainer.scene?.root?.requestLayout()
				}
			} catch (_: IllegalStateException) {
				fxLayoutRefreshPending.set(false)
			}
		}
	}
}
