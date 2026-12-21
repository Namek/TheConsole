package net.namekdev.theconsole.testutil

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import javafx.concurrent.Worker
import javafx.embed.swing.JFXPanel
import javafx.scene.web.WebView
import net.namekdev.theconsole.state.api.ConsoleContextListener
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.state.api.IConsoleContextManager
import net.namekdev.theconsole.state.logging.AppLogs
import net.namekdev.theconsole.view.api.IConsoleOutput
import net.namekdev.theconsole.view.api.IConsolePromptInput
import org.junit.Assert.assertTrue
import org.mockito.Mockito.mock

object FxTestSupport {
	fun initJavaFxToolkit() {
		JFXPanel()
		Platform.setImplicitExit(false)
	}

	fun <T> runOnFxThread(action: () -> T): T {
		val latch = CountDownLatch(1)
		val result = AtomicReference<T>()
		val error = AtomicReference<Throwable>()

		Platform.runLater {
			try {
				result.set(action())
			} catch (t: Throwable) {
				error.set(t)
			} finally {
				latch.countDown()
			}
		}

		assertTrue("Timed out waiting for FX thread", latch.await(10, TimeUnit.SECONDS))
		error.get()?.let { throw AssertionError("Exception on FX thread", it) }
		return result.get()
	}

	fun runVoidOnFxThread(action: () -> Unit) {
		runOnFxThread {
			action()
			null
		}
	}

	fun flushFxThread() {
		runVoidOnFxThread {}
	}

	fun waitForWebViewLoaded(webView: WebView) {
		val latch = CountDownLatch(1)
		Platform.runLater {
			val worker = webView.engine.loadWorker
			if (worker.state == Worker.State.SUCCEEDED) {
				latch.countDown()
			} else {
				worker.stateProperty().addListener { _, _, newState ->
					if (newState == Worker.State.SUCCEEDED) {
						latch.countDown()
					}
				}
			}
		}
		assertTrue("Timed out waiting for WebView to load", latch.await(10, TimeUnit.SECONDS))
		flushFxThread()
	}

	fun getPrivateField(target: Any, fieldName: String): Any? {
		val field = target.javaClass.getDeclaredField(fieldName)
		field.isAccessible = true
		return field.get(target)
	}

	fun createStubContextManager(
		onCreate: (IConsolePromptInput, IConsoleOutput) -> IConsoleContext = { _, _ ->
			mock(IConsoleContext::class.java)
		},
		onDestroy: (IConsoleContext) -> Unit = {},
	): IConsoleContextManager = object : IConsoleContextManager {
		override fun createContext(input: IConsolePromptInput, output: IConsoleOutput): IConsoleContext =
			onCreate(input, output)
		override fun destroyContext(context: IConsoleContext) = onDestroy(context)
		override fun setCurrentTabByContext(context: IConsoleContext) {}
		override val contextForCurrentTab: IConsoleContext? = null
		override val contexts: List<IConsoleContext> = emptyList()
		override val generalLogs: AppLogs = AppLogs()
		override fun registerContextListener(listener: ConsoleContextListener) {}
	}
}
