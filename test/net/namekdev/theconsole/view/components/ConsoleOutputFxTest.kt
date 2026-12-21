package net.namekdev.theconsole.view.components

import java.awt.GraphicsEnvironment
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javafx.application.Platform
import javafx.scene.Scene
import javafx.scene.layout.StackPane
import javafx.scene.web.WebView
import javafx.stage.Stage
import net.namekdev.theconsole.scripts.execution.JavaScriptEnvironment
import net.namekdev.theconsole.testutil.FxTestSupport
import net.namekdev.theconsole.testutil.FxTestSupport.flushFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.runOnFxThread
import net.namekdev.theconsole.testutil.FxTestSupport.waitForWebViewLoaded
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class ConsoleOutputFxTest {
	@Test
	fun acceptsNullAndUndefinedTextFromGraalJs() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView) }
		waitForWebViewLoaded(webView)

		JavaScriptEnvironment().use { env ->
			env.bindObject("output", output)

			val result = runOnFxThread {
				env.eval(
					"""
					output.addTextEntry(null);
					output.addTextEntry(undefined);
					output.addTextEntry(null, 0x00FF00);
					output.addTextEntry(undefined, 0x00FF00);
					output.addErrorEntry(null);
					output.addErrorEntry(undefined);
					output.addInputEntry(null);
					output.addInputEntry(undefined);
					var entry = output.addTextEntry("initial");
					entry.setText(null);
					"ok";
					""".trimIndent()
				)
			}
			assertEquals("ok", result)
		}

		flushFxThread()

		val count = runOnFxThread { (webView.engine.executeScript("document.querySelectorAll('pre').length") as Number).toInt() }
		assertEquals(9, count)

		val inputText = runOnFxThread {
			webView.engine.executeScript("document.querySelector('pre.entry-input').textContent") as String
		}
		assertEquals("> ", inputText)

		val lastEntryText = runOnFxThread {
			webView.engine.executeScript("document.querySelectorAll('pre')[8].textContent") as String
		}
		assertEquals("", lastEntryText)
	}

	@Test
	fun consoleTabPromptInputAcceptsNullAndUndefinedFromGraalJs() {
		val tab = runOnFxThread { ConsoleTab() }
		try {
			JavaScriptEnvironment().use { env ->
				env.bindObject("input", tab.consolePromptInput)

				runOnFxThread { tab.consolePromptInput.text = "initial" }
				flushFxThread()
				assertEquals("initial", runOnFxThread { tab.consolePromptInput.text })

				assertEquals("ok", env.eval("input.setText(null); 'ok'"))
				flushFxThread()
				assertEquals("", runOnFxThread { tab.consolePromptInput.text })

				runOnFxThread { tab.consolePromptInput.text = "second" }
				flushFxThread()
				assertEquals("ok", env.eval("input.setText(undefined); 'ok'"))
				flushFxThread()
				assertEquals("", runOnFxThread { tab.consolePromptInput.text })
			}
		} finally {
			runOnFxThread { tab.dispose() }
			flushFxThread()
		}
	}

	@Test
	fun batchesAppendsIntoSingleFlushAndRespectsScrollPosition() {
		withHostedWebView(600.0, 200.0) { webView ->
			val output = runOnFxThread { ConsoleOutput(webView) }
			waitForWebViewLoaded(webView)

			// Queue 500 lines in a single FX turn; they should flush together on the next pulse
			val preFlushCount = runOnFxThread {
				for (i in 0 until 500) {
					output.addTextEntry("batched line $i")
				}
				(webView.engine.executeScript("document.querySelectorAll('pre').length") as Number).toInt()
			}
			assertEquals("Appends should coalesce instead of inserting synchronously on each call", 0, preFlushCount)

			flushFxThread()

			assertEquals(500, getPreCount(webView))
			assertEquals("batched line 0", getPreText(webView, 0))
			assertEquals("batched line 499", getPreText(webView, 499))

			if (!GraphicsEnvironment.isHeadless()) {
				waitUntil(2000) { runOnFxThread { output.isScrolledToBottom() } }
				val scrollYAtBottom = runOnFxThread { (webView.engine.executeScript("window.scrollY") as Number).toDouble() }
				assertTrue("Expected positive scrollY after 500 lines, got $scrollYAtBottom", scrollYAtBottom > 0.0)

				// Scroll up to top, then append another batch; viewport should stay scrolled up
				runOnFxThread { webView.engine.executeScript("window.scrollTo(0, 0)") }
				assertFalse(runOnFxThread { output.isScrolledToBottom() })

				runOnFxThread {
					for (i in 500 until 510) {
						output.addTextEntry("batched line $i")
					}
				}
				flushFxThread()

				assertEquals(510, getPreCount(webView))
				val scrollYAfterScrollUp = runOnFxThread { (webView.engine.executeScript("window.scrollY") as Number).toDouble() }
				assertEquals("Batched appends should not yank scroll position when user scrolled up", 0.0, scrollYAfterScrollUp, 0.5)
			}
		}
	}

	@Test
	fun handlesPreFlushAndPostFlushEntryTextMutationAndQueuedClear() {
		withHostedWebView(600.0, 200.0) { webView ->
			val output = runOnFxThread { ConsoleOutput(webView) }
			waitForWebViewLoaded(webView)

			// Pre-flush mutation: getter and setter work before DOM node exists and flush with latest text
			val entry: IConsoleOutputEntry = runOnFxThread {
				val e = output.addTextEntry("initial")
				assertEquals("initial", e.text)
				e.text = "mutated-before-flush"
				assertEquals("mutated-before-flush", e.text)
				e
			}

			flushFxThread()

			assertEquals(1, getPreCount(webView))
			assertEquals("mutated-before-flush", getPreText(webView, 0))
			assertEquals("mutated-before-flush", runOnFxThread { entry.text })

			// Post-flush live mutation updates DOM and keeps scroll-to-bottom behavior
			runOnFxThread { entry.text = "mutated-after-flush" }
			assertEquals("mutated-after-flush", getPreText(webView, 0))
			assertEquals("mutated-after-flush", runOnFxThread { entry.text })
			if (!GraphicsEnvironment.isHeadless()) {
				assertTrue(runOnFxThread { output.isScrolledToBottom() })
			}

			// Appends queued before clear() in the same turn are disposed cleanly while post-clear appends render
			val (discarded, kept) = runOnFxThread {
				val beforeClear = output.addTextEntry("discard-me")
				output.clear()
				val afterClear = output.addTextEntry("keep-me")
				Pair(beforeClear, afterClear)
			}
			flushFxThread()

			assertFalse("Entry queued before clear() must be disposed", discarded.isValid)
			assertFalse("Previously rendered entry must be disposed on clear()", entry.isValid)
			assertTrue("Entry queued after clear() must remain valid", kept.isValid)
			assertEquals(1, getPreCount(webView))
			assertEquals("keep-me", getPreText(webView, 0))
		}
	}

	@Test
	fun enforcesScrollbackCapAndDisposesEvictedEntries() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView, maxEntries = 5) }
		waitForWebViewLoaded(webView)

		// Single batch exceeding cap: oldest 3 discarded without leaking DOM nodes
		val firstBatch = runOnFxThread {
			(0 until 8).map { i -> output.addTextEntry("line-$i") }
		}
		flushFxThread()

		assertEquals(5, getPreCount(webView))
		for (i in 0 until 3) {
			assertFalse("Entry $i should be evicted and disposed", firstBatch[i].isValid)
		}
		for (i in 3 until 8) {
			assertTrue("Entry $i should remain valid", firstBatch[i].isValid)
			assertEquals("line-$i", getPreText(webView, i - 3))
		}

		// Subsequent batch evicts oldest already-rendered DOM nodes
		val secondBatch = runOnFxThread {
			listOf(output.addTextEntry("line-8"), output.addTextEntry("line-9"))
		}
		flushFxThread()

		assertEquals(5, getPreCount(webView))
		assertFalse("Entry 3 should be evicted from DOM", firstBatch[3].isValid)
		assertFalse("Entry 4 should be evicted from DOM", firstBatch[4].isValid)
		assertTrue(firstBatch[5].isValid)
		assertTrue(secondBatch[1].isValid)
		assertEquals("line-5", getPreText(webView, 0))
		assertEquals("line-9", getPreText(webView, 4))

		// Mutating an evicted entry must be a safe no-op
		runOnFxThread { firstBatch[3].text = "should-be-ignored" }
		assertEquals("line-5", getPreText(webView, 0))

		// Clear disposes all remaining entries
		runOnFxThread { output.clear() }
		flushFxThread()
		assertEquals(0, getPreCount(webView))
		assertFalse(firstBatch[5].isValid)
		assertFalse(secondBatch[1].isValid)
	}

	@Test
	fun preservesPreLoadOrderingMutationsAndClearBeforeWebViewLoads() {
		val (webView, preClear1, preClear2, postClear1, postClear2) = runOnFxThread {
			val view = WebView()
			val output = ConsoleOutput(view)

			// Queue appends, mutations, clear, and post-clear appends immediately before WebView finishes loading
			val e1 = output.addTextEntry("pre-clear-1")
			e1.text = "pre-clear-1-mutated"
			val e2 = output.addTextEntry("pre-clear-2")
			output.clear()
			val e3 = output.addTextEntry("post-clear-1")
			e3.text = "post-clear-1-updated"
			val e4 = output.addErrorEntry("post-clear-2")

			PreLoadFixture(view, e1, e2, e3, e4)
		}

		waitForWebViewLoaded(webView)
		flushFxThread()

		assertFalse("Pre-clear entry 1 should be disposed", preClear1.isValid)
		assertFalse("Pre-clear entry 2 should be disposed", preClear2.isValid)
		assertTrue("Post-clear entry 1 should remain valid", postClear1.isValid)
		assertTrue("Post-clear entry 2 should remain valid", postClear2.isValid)
		assertEquals(2, getPreCount(webView))
		assertEquals("post-clear-1-updated", getPreText(webView, 0))
		assertEquals("post-clear-2", getPreText(webView, 1))
		assertEquals("post-clear-1-updated", runOnFxThread { postClear1.text })
	}

	@Test
	fun flushesConcurrentBackgroundAppendsAndMutationsDuringWebViewLoad() {
		val (webView, output) = runOnFxThread {
			val view = WebView()
			Pair(view, ConsoleOutput(view))
		}

		val threadCount = 4
		val entriesPerThread = 50
		val expectedTexts = HashSet<String>(threadCount * entriesPerThread)
		for (t in 0 until threadCount) {
			for (i in 0 until entriesPerThread) {
				expectedTexts.add("t$t-i$i-final")
			}
		}

		val pool = Executors.newFixedThreadPool(threadCount)
		val startLatch = CountDownLatch(1)
		try {
			val futures = (0 until threadCount).map { tid ->
				pool.submit(Callable {
					startLatch.await()
					for (i in 0 until entriesPerThread) {
						val entry = output.addTextEntry("t$tid-i$i-initial")
						entry.text = "t$tid-i$i-final"
					}
				})
			}

			startLatch.countDown()
			futures.forEach { it.get(15, TimeUnit.SECONDS) }
		} finally {
			pool.shutdownNow()
		}

		waitForWebViewLoaded(webView)
		flushFxThread()
		flushFxThread()

		val actualTexts = runOnFxThread {
			val count = (webView.engine.executeScript("document.querySelectorAll('pre').length") as Number).toInt()
			(0 until count).map { idx ->
				webView.engine.executeScript("document.querySelectorAll('pre')[$idx].textContent") as String
			}
		}

		assertEquals(threadCount * entriesPerThread, actualTexts.size)
		assertEquals(expectedTexts, actualTexts.toSet())
	}

	@Test
	fun coalescesRapidBackgroundPostAttachTextMutationsWithoutStrandingFinalUpdate() {
		withHostedWebView(600.0, 200.0) { webView ->
			val output = runOnFxThread { ConsoleOutput(webView) }
			waitForWebViewLoaded(webView)

			val entry = runOnFxThread { output.addTextEntry("step-0") }
			flushFxThread()
			assertEquals("step-0", getPreText(webView, 0))

			// Track actual WebKit scroll/reflow cycles triggered by ConsoleOutputEntry updates
			runOnFxThread {
				webView.engine.executeScript(
					"""
					window.__scrollToCount = 0;
					var __origScrollTo = window.scrollTo;
					window.scrollTo = function(x, y) {
						window.__scrollToCount++;
						return __origScrollTo.call(window, x, y);
					};
					""".trimIndent()
				)
			}

			// 1) Burst of 500 background mutations while FX pulse is busy must coalesce into a single DOM/scroll update
			val fxPaused = CountDownLatch(1)
			val releaseFx = CountDownLatch(1)
			Platform.runLater {
				fxPaused.countDown()
				releaseFx.await(5, TimeUnit.SECONDS)
			}
			assertTrue("Timed out waiting for FX pause latch", fxPaused.await(5, TimeUnit.SECONDS))

			try {
				for (i in 1..500) {
					entry.text = "step-$i"
				}
			} finally {
				releaseFx.countDown()
			}

			flushFxThread()
			flushFxThread()

			assertEquals("step-500", getPreText(webView, 0))
			assertEquals("step-500", runOnFxThread { entry.text })
			val burstScrolls = runOnFxThread { (webView.engine.executeScript("window.__scrollToCount") as Number).toInt() }
			if (!GraphicsEnvironment.isHeadless()) {
				assertEquals("500 queued background updates should coalesce to a single scroll/DOM update", 1, burstScrolls)
			}

			// 2) Setting the already-rendered text on FX thread skips redundant DOM/scroll work
			runOnFxThread { entry.text = "step-500" }
			flushFxThread()
			val afterSameTextScrolls = runOnFxThread { (webView.engine.executeScript("window.__scrollToCount") as Number).toInt() }
			assertEquals("Redundant same-text write should skip DOM/scroll update", burstScrolls, afterSameTextScrolls)

			// 3) Unpaused concurrent racing updates across rapid bursts never strand the final value
			val pool = Executors.newFixedThreadPool(2)
			try {
				repeat(30) { round ->
					val start = CountDownLatch(1)
					val tasks = (0 until 2).map { tid ->
						pool.submit(Callable {
							start.await()
							for (i in 1..40) {
								entry.text = "r$round-t$tid-$i"
							}
						})
					}
					start.countDown()
					tasks.forEach { it.get(10, TimeUnit.SECONDS) }

					val finalLabel = "r$round-final"
					entry.text = finalLabel
					flushFxThread()
					flushFxThread()
					assertEquals("Round $round final update must never be stranded", finalLabel, getPreText(webView, 0))
				}
			} finally {
				pool.shutdownNow()
			}

			if (!GraphicsEnvironment.isHeadless()) {
				val totalScrolls = runOnFxThread { (webView.engine.executeScript("window.__scrollToCount") as Number).toInt() }
				assertTrue("Coalesced scroll count ($totalScrolls) should be far below total mutations (2930)", totalScrolls < 500)
			}
		}
	}

	@Test
	fun disposeTearsDownEntriesQueuedAppendsAndWebEngineAndIgnoresPostDisposeCalls() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView) }
		waitForWebViewLoaded(webView)

		val (rendered1, rendered2) = runOnFxThread {
			Pair(output.addTextEntry("rendered-1"), output.addTextEntry("rendered-2"))
		}
		flushFxThread()
		assertEquals(2, getPreCount(webView))
		assertTrue(rendered1.isValid)
		assertTrue(rendered2.isValid)

		// Queue new appends and dispose before their flush runs on the next FX pulse
		val (queued1, queued2) = runOnFxThread {
			val q1 = output.addTextEntry("queued-1")
			val q2 = output.addErrorEntry("queued-2")
			output.dispose()
			Pair(q1, q2)
		}
		flushFxThread()
		flushFxThread()

		assertFalse("Rendered entry 1 must be disposed", rendered1.isValid)
		assertFalse("Rendered entry 2 must be disposed", rendered2.isValid)
		assertFalse("Queued entry 1 must be disposed on dispose()", queued1.isValid)
		assertFalse("Queued entry 2 must be disposed on dispose()", queued2.isValid)

		// Post-dispose mutations must return already-disposed entries and never repopulate the DOM
		val postText = output.addTextEntry("after-dispose")
		val postErr = output.addErrorEntry("after-dispose-err")
		val postInput = output.addInputEntry("after-dispose-in")
		output.clear()
		output.fontSize = 24
		flushFxThread()

		assertFalse(postText.isValid)
		assertFalse(postErr.isValid)
		assertFalse(postInput.isValid)

		val preCountAfterDispose = runOnFxThread {
			val doc = webView.engine.document
			if (doc == null) 0 else (webView.engine.executeScript("document.querySelectorAll('pre').length") as Number).toInt()
		}
		assertEquals("Disposed WebEngine must not retain or add <pre> elements", 0, preCountAfterDispose)

		// Verify ConsoleTab.dispose() also disposes its ConsoleOutput
		val tab = runOnFxThread { ConsoleTab() }
		val tabEntry = runOnFxThread { tab.consoleOutput.addTextEntry("tab-entry") }
		runOnFxThread { tab.dispose() }
		flushFxThread()
		assertFalse("ConsoleTab.dispose() must dispose its ConsoleOutput entries", tabEntry.isValid)
	}

	@Test
	fun clearAndFullBufferEvictionRemoveAllPreNodesCleanly() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView, maxEntries = 5) }
		waitForWebViewLoaded(webView)

		val initialBatch = runOnFxThread {
			(0 until 5).map { i -> output.addTextEntry("init-$i") }
		}
		flushFxThread()
		assertEquals(5, getPreCount(webView))

		// Full-buffer eviction (overflow == entries.size) clears all old nodes via body.textContent = ""
		val replacementBatch = runOnFxThread {
			(5 until 10).map { i -> output.addTextEntry("repl-$i") }
		}
		flushFxThread()

		assertEquals(5, getPreCount(webView))
		initialBatch.forEach { assertFalse("All replaced entries must be disposed", it.isValid) }
		for (i in 0 until 5) {
			assertTrue(replacementBatch[i].isValid)
			assertEquals("repl-${i + 5}", getPreText(webView, i))
		}

		// clear() removes all <pre> nodes cleanly in one call
		runOnFxThread { output.clear() }
		flushFxThread()

		assertEquals(0, getPreCount(webView))
		replacementBatch.forEach { assertFalse("All entries must be disposed on clear()", it.isValid) }
		assertEquals("", runOnFxThread { webView.engine.executeScript("document.body.textContent") as String })

		runOnFxThread { output.dispose() }
		flushFxThread()
	}

	private data class PreLoadFixture(
		val webView: WebView,
		val preClear1: IConsoleOutputEntry,
		val preClear2: IConsoleOutputEntry,
		val postClear1: IConsoleOutputEntry,
		val postClear2: IConsoleOutputEntry,
	)

	companion object {
		@JvmStatic
		@BeforeClass
		fun initJavaFxToolkit() = FxTestSupport.initJavaFxToolkit()

		private fun withHostedWebView(width: Double, height: Double, block: (WebView) -> Unit) {
			if (GraphicsEnvironment.isHeadless()) {
				val webView = runOnFxThread { WebView() }
				block(webView)
				return
			}

			val (stage, webView) = runOnFxThread {
				val view = WebView()
				val root = StackPane(view)
				val stage = Stage().apply {
					scene = Scene(root, width, height)
					opacity = 0.0
					show()
				}
				Pair(stage, view)
			}
			try {
				waitUntil(2000) {
					runOnFxThread {
						(webView.engine.executeScript("window.innerHeight") as Number).toInt() > 0
					}
				}
				block(webView)
			} finally {
				runOnFxThread { stage.close() }
			}
		}

		private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
			val deadline = System.currentTimeMillis() + timeoutMs
			while (System.currentTimeMillis() < deadline) {
				if (condition()) return
				Thread.sleep(20)
			}
			assertTrue("Timed out after ${timeoutMs}ms waiting for condition", condition())
		}

		private fun getPreCount(webView: WebView): Int =
			runOnFxThread { (webView.engine.executeScript("document.querySelectorAll('pre').length") as Number).toInt() }

		private fun getPreText(webView: WebView, index: Int): String =
			runOnFxThread { webView.engine.executeScript("document.querySelectorAll('pre')[$index].textContent") as String }
	}
}
