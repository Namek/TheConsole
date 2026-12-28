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

	@Test
	fun reservedSlotsHandleClearInsideCommandWithoutDetachedDomErrors() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView) }
		waitForWebViewLoaded(webView)

		try {
			// Reserve slotA and slotB
			val promptA = output.addInputEntry("cmdA")
			val slotA = output.reserveOutputSlot(promptA, "cmdA")
			val promptB = output.addInputEntry("cmdB")
			val slotB = output.reserveOutputSlot(promptB, "cmdB")
			flushFxThread()
			assertEquals(listOf("> cmdA", "> cmdB"), getAllPreTexts(webView))

			// Execute inside slotA: log before clear, call clear(), flush, then submit cmdC and log after clear
			output.withOutputSlot(slotA) {
				// First matching addInputEntry("cmdA") is deduplicated
				val echoed = output.addInputEntry("cmdA")
				assertTrue("Deduplicated prompt entry should be returned", echoed === promptA)

				val beforeClear = output.addTextEntry("A-before-clear")
				output.clear()
				flushFxThread()
				assertFalse("Entry before clear must be disposed", beforeClear.isValid)
				assertEquals(0, getPreCount(webView))
				assertEquals("", runOnFxThread { webView.engine.executeScript("document.body.textContent") as String })

				// Another command submitted on the FX thread after clear() gets its own prompt + slot after slotA and slotB
				val slotC = runOnFxThread {
					val promptC = output.addInputEntry("cmdC")
					output.reserveOutputSlot(promptC, "cmdC")
				}

				// Logging into slotA after clear() must succeed with no detached DOM errors and land BEFORE > cmdC
				output.addTextEntry("A-after-clear")
				flushFxThread()

				// Release slotA when exiting withOutputSlot; also test slotB and slotC afterwards
				slotC
			}.let { slotC ->
				// Execute inside slotB: since clear() wiped > cmdB, addInputEntry("cmdB") re-renders > cmdB cleanly
				output.withOutputSlot(slotB) {
					output.addInputEntry("cmdB")
					output.addTextEntry("B-output")
				}
				output.withOutputSlot(slotC) {
					output.addInputEntry("cmdC")
					output.addTextEntry("C-output")
				}
			}

			flushFxThread()
			assertEquals(
				listOf("A-after-clear", "> cmdB", "B-output", "> cmdC", "C-output"),
				getAllPreTexts(webView),
			)
			assertEquals(0, getCommentCount(webView))
		} finally {
			runOnFxThread { output.dispose() }
			flushFxThread()
		}
	}

	@Test
	fun reservedSlotsRespectMaxEntriesEvictionEntryMutationFontSizeAndDispose() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView, maxEntries = 5) }
		waitForWebViewLoaded(webView)

		try {
			val promptA = output.addInputEntry("cmdA")
			val slotA = output.reserveOutputSlot(promptA, "cmdA")
			val promptB = output.addInputEntry("cmdB")
			val slotB = output.reserveOutputSlot(promptB, "cmdB")
			flushFxThread()

			// Insert 5 entries into slotA (plus > cmdA and > cmdB = 7 total -> top 2 evicted: > cmdA and A-0)
			val aEntries = output.withOutputSlot(slotA) {
				(0 until 5).map { i -> output.addTextEntry("A-$i") }
			}
			flushFxThread()

			assertEquals(5, getPreCount(webView))
			assertFalse("> cmdA should be evicted from top", promptA.isValid)
			assertFalse("A-0 should be evicted from top", aEntries[0].isValid)
			assertTrue("A-1..A-4 and > cmdB should remain valid", aEntries[1].isValid && promptB.isValid)
			assertEquals(listOf("A-1", "A-2", "A-3", "A-4", "> cmdB"), getAllPreTexts(webView))

			// Live mutation of an entry inserted via a slot updates DOM in place
			aEntries[4].text = "A-4-updated"
			flushFxThread()
			assertEquals(listOf("A-1", "A-2", "A-3", "A-4-updated", "> cmdB"), getAllPreTexts(webView))

			// Font size update works cleanly alongside open slotB
			output.fontSize = 20
			val bEntry = output.withOutputSlot(slotB) {
				output.addErrorEntry("B-err")
			}
			flushFxThread()

			assertEquals(5, getPreCount(webView))
			assertFalse("A-1 should be evicted when B-err arrives", aEntries[1].isValid)
			assertTrue(bEntry.isValid)
			assertEquals(listOf("A-2", "A-3", "A-4-updated", "> cmdB", "B-err"), getAllPreTexts(webView))
			assertEquals(0, getCommentCount(webView))

			// Disposing while a slot is still open cleans up cleanly without errors
			val openPrompt = output.addInputEntry("cmdOpen")
			val openSlot = output.reserveOutputSlot(openPrompt, "cmdOpen")
			runOnFxThread { output.dispose() }
			flushFxThread()
			openSlot.release()
			assertFalse(openPrompt.isValid)
		} finally {
			runOnFxThread { output.dispose() }
			flushFxThread()
		}
	}

	@Test
	fun fullBufferSlottedBurstAtTailUsesFastClearPathAndPreservesSlotAnchoring() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView, maxEntries = 5) }
		waitForWebViewLoaded(webView)

		try {
			// Fill the buffer to capacity and open a reserved slot at the tail
			val initial = runOnFxThread {
				val prior = (0 until 4).map { i -> output.addTextEntry("old-$i") }
				val promptA = output.addInputEntry("burstA")
				val slotA = output.reserveOutputSlot(promptA, "burstA")
				Triple(prior, promptA, slotA)
			}
			flushFxThread()
			assertEquals(5, getPreCount(webView))
			assertEquals(1, getCommentCount(webView))

			// Capture the original comment anchor node and observe childList removals on body:
			// body.textContent = "" replaces all children in a single MutationRecord and recreates the comment anchor,
			// whereas individual removeChild calls would emit 5 separate removal records and keep the original comment node.
			runOnFxThread {
				webView.engine.executeScript(
					"""
					window.__originalComment = null;
					for (var i = 0; i < document.body.childNodes.length; i++) {
						if (document.body.childNodes[i].nodeType === 8) {
							window.__originalComment = document.body.childNodes[i];
							break;
						}
					}
					window.__removalRecordCount = 0;
					window.__observer = new MutationObserver(function(records) {
						for (var i = 0; i < records.length; i++) {
							if (records[i].removedNodes && records[i].removedNodes.length > 0) {
								window.__removalRecordCount++;
							}
						}
					});
					window.__observer.observe(document.body, { childList: true });
					""".trimIndent()
				)
			}

			val slotA = initial.third
			var burstRemovalRecords = -1
			var anchorRecreated = false
			val burstEntries: List<IConsoleOutputEntry> = output.withOutputSlot(slotA) {
				// Pause FX thread briefly so all 5 burst appends coalesce into one flushPending() batch
				val fxPaused = CountDownLatch(1)
				val releaseFx = CountDownLatch(1)
				Platform.runLater {
					fxPaused.countDown()
					releaseFx.await(5, TimeUnit.SECONDS)
				}
				assertTrue("Timed out waiting for FX pause latch", fxPaused.await(5, TimeUnit.SECONDS))
				val created = try {
					(0 until 5).map { i -> output.addTextEntry("burst-$i") }
				} finally {
					releaseFx.countDown()
				}
				flushFxThread()
				flushFxThread()

				burstRemovalRecords = runOnFxThread {
					(webView.engine.executeScript(
						"""
						(function() {
							var pending = window.__observer.takeRecords();
							for (var i = 0; i < pending.length; i++) {
								if (pending[i].removedNodes && pending[i].removedNodes.length > 0) {
									window.__removalRecordCount++;
								}
							}
							return window.__removalRecordCount;
						})()
						""".trimIndent()
					) as Number).toInt()
				}
				anchorRecreated = runOnFxThread {
					webView.engine.executeScript(
						"""
						(function() {
							var cur = null;
							for (var i = 0; i < document.body.childNodes.length; i++) {
								if (document.body.childNodes[i].nodeType === 8) {
									cur = document.body.childNodes[i];
									break;
								}
							}
							return cur !== null && cur !== window.__originalComment;
						})()
						""".trimIndent()
					) as Boolean
				}
				assertEquals(
					"Expected 5 burst entries in DOM after full-buffer tail slot replacement",
					listOf("burst-0", "burst-1", "burst-2", "burst-3", "burst-4"),
					getAllPreTexts(webView),
				)
				assertEquals("Slot anchor must remain attached after fast-path clear", 1, getCommentCount(webView))

				// Submit a later prompt on FX thread, then write one more line into slotA to verify anchor survived
				runOnFxThread {
					output.addInputEntry("laterCmd")
				}
				output.addTextEntry("burst-after-clear")
				created
			}
			flushFxThread()
			flushFxThread()

			// Old entries must all be disposed
			initial.first.forEach { assertFalse("Old entry must be disposed", it.isValid) }
			assertFalse("Old promptA must be disposed", initial.second.isValid)
			assertFalse("burst-0 should be evicted by laterCmd", burstEntries[0].isValid)
			assertFalse("burst-1 should be evicted by burst-after-clear", burstEntries[1].isValid)
			assertTrue("burst-2 should remain valid", burstEntries[2].isValid)

			// Verify fast clear path ran: 1 bulk textContent="" removal record + recreated comment anchor
			assertTrue("Fast clearDomEntries() path should have cleared body and recreated the slot comment anchor", anchorRecreated)
			assertEquals(
				"Full-buffer tail slot burst must use single bulk clear instead of individual removeChild calls",
				1,
				burstRemovalRecords,
			)

			// Slot anchor survived clearDomEntries() recreation so burst-after-clear landed BEFORE > laterCmd
			assertEquals(
				listOf("burst-2", "burst-3", "burst-4", "burst-after-clear", "> laterCmd"),
				getAllPreTexts(webView),
			)
			assertEquals(0, getCommentCount(webView))
		} finally {
			runOnFxThread { output.dispose() }
			flushFxThread()
		}
	}

	@Test
	fun boundedFlushYieldsToFxBetweenChunksAndAutoReschedulesUnderContinuousProducer() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView, maxEntries = 10, maxBatchOps = 25) }
		waitForWebViewLoaded(webView)

		try {
			// 1) Burst of 60 ops (> maxBatchOps = 25) yields after first chunk and auto-flushes remaining chunks
			val fxProbeAfterFirstChunk = java.util.concurrent.atomic.AtomicInteger(-1)
			runOnFxThread {
				for (i in 0 until 60) {
					output.addTextEntry("chunk-$i")
				}
				// Queued right after the initial flushPending() scheduled by addTextEntry("chunk-0"):
				// because flushPending() caps at 25 ops and yields before scheduling the next chunk,
				// this runnable executes after chunk 1 (at most 10 entries, ending at chunk-24), NOT chunk-59!
				Platform.runLater {
					val count = (webView.engine.executeScript("document.querySelectorAll('pre').length") as Number).toInt()
					if (count > 0) {
						val last = webView.engine.executeScript("document.querySelectorAll('pre')[${count - 1}].textContent") as String
						fxProbeAfterFirstChunk.set(last.removePrefix("chunk-").toInt())
					}
				}
			}

			// Wait for all automatic follow-up flush passes to finish without stranding chunk-59
			waitUntil(5_000) {
				val texts = getAllPreTexts(webView)
				texts.size == 10 && texts.last() == "chunk-59"
			}

			assertEquals(
				"First flush pass should stop at maxBatchOps (25 -> chunk-24) and yield to FX events",
				24,
				fxProbeAfterFirstChunk.get(),
			)
			assertEquals(
				(50 until 60).map { "chunk-$it" },
				getAllPreTexts(webView),
			)

			// 2) Continuous background producer must not starve FX Application Thread runnables
			val stopProducer = java.util.concurrent.atomic.AtomicBoolean(false)
			val producerStarted = CountDownLatch(1)
			val producerCounter = java.util.concurrent.atomic.AtomicInteger(0)
			val producer = Thread({
				producerStarted.countDown()
				while (!stopProducer.get()) {
					val n = producerCounter.incrementAndGet()
					output.addTextEntry("stream-$n")
				}
			}, "Test-ContinuousProducer").apply { isDaemon = true }
			producer.start()
			assertTrue(producerStarted.await(5, TimeUnit.SECONDS))

			try {
				// Schedule multiple FX runnables while producer is actively flooding pendingOperations
				repeat(5) {
					val probeLatch = CountDownLatch(1)
					Platform.runLater { probeLatch.countDown() }
					assertTrue("FX thread must remain responsive under continuous output flood", probeLatch.await(2, TimeUnit.SECONDS))
				}
			} finally {
				stopProducer.set(true)
				producer.join(5_000)
			}

			// Final entry emitted right before stopping must never be stranded
			val finalMarker = "stream-final-sentinel"
			output.addTextEntry(finalMarker)
			waitUntil(5_000) {
				val texts = getAllPreTexts(webView)
				texts.isNotEmpty() && texts.last() == finalMarker
			}
			assertEquals(10, getPreCount(webView))
		} finally {
			runOnFxThread { output.dispose() }
			flushFxThread()
		}
	}

	@Test
	fun atomicReservePromptOutputSlotPreservesPromptAdjacencyUnderConcurrentLogsAndClears() {
		val webView = runOnFxThread { WebView() }
		val output = runOnFxThread { ConsoleOutput(webView) }
		waitForWebViewLoaded(webView)

		try {
			// 1) Concurrent background logs must never sneak between a command's prompt and its slotted output
			val stopBg = java.util.concurrent.atomic.AtomicBoolean(false)
			val bgLogger = Thread({
				var n = 0
				while (!stopBg.get() && n < 500) {
					output.addTextEntry("bg-${n++}")
					Thread.yield()
				}
			}, "Test-BgLogger").apply { isDaemon = true }
			bgLogger.start()

			val cmdCount = 40
			val execPool = Executors.newSingleThreadExecutor()
			try {
				val slots = ArrayList<Pair<Int, net.namekdev.theconsole.view.api.IConsoleOutputSlot>>(cmdCount)
				for (i in 0 until cmdCount) {
					val slot = output.reservePromptOutputSlot("cmd-$i")
					slots.add(Pair(i, slot))
				}
				val futures = slots.map { (i, slot) ->
					execPool.submit {
						output.withOutputSlot(slot) {
							output.addInputEntry("cmd-$i")
							output.addTextEntry("out-$i")
						}
					}
				}
				futures.forEach { it.get(10, TimeUnit.SECONDS) }
			} finally {
				stopBg.set(true)
				bgLogger.join(5_000)
				execPool.shutdownNow()
			}

			waitUntil(5_000) {
				getAllPreTexts(webView).contains("out-${cmdCount - 1}") && getCommentCount(webView) == 0
			}
			flushFxThread()

			val textsAfterBg = getAllPreTexts(webView)
			for (i in 0 until cmdCount) {
				val promptIdx = textsAfterBg.indexOf("> cmd-$i")
				val outIdx = textsAfterBg.indexOf("out-$i")
				assertTrue("Expected > cmd-$i in output", promptIdx >= 0)
				assertEquals("out-$i must appear immediately after > cmd-$i with no interleaved bg log", promptIdx + 1, outIdx)
				assertEquals("Prompt > cmd-$i must not be duplicated", 1, textsAfterBg.count { it == "> cmd-$i" })
			}

			// 2) Concurrent clear() racing reservePromptOutputSlot() before command execution must never drop or duplicate the prompt
			val clearPool = Executors.newFixedThreadPool(2)
			try {
				repeat(30) { round ->
					output.clear()
					flushFxThread()

					val start = CountDownLatch(1)
					val clearTask = clearPool.submit {
						start.await()
						output.clear()
					}
					val reserveTask = clearPool.submit(Callable {
						start.await()
						output.reservePromptOutputSlot("rcmd-$round")
					})
					start.countDown()
					clearTask.get(5, TimeUnit.SECONDS)
					val slot = reserveTask.get(5, TimeUnit.SECONDS)

					// Execute command BEFORE any FX flush runs (exercises clearGeneration deduplication decision)
					output.withOutputSlot(slot) {
						output.addInputEntry("rcmd-$round")
						output.addTextEntry("rout-$round")
					}
					flushFxThread()
					flushFxThread()

					assertEquals(
						"Round $round: prompt must never be dropped or duplicated regardless of clear()/reserve interleaving",
						listOf("> rcmd-$round", "rout-$round"),
						getAllPreTexts(webView),
					)
				}
			} finally {
				clearPool.shutdownNow()
			}
		} finally {
			runOnFxThread { output.dispose() }
			flushFxThread()
		}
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

		private fun getAllPreTexts(webView: WebView): List<String> = runOnFxThread {
			val count = (webView.engine.executeScript("document.querySelectorAll('pre').length") as Number).toInt()
			(0 until count).map { idx ->
				webView.engine.executeScript("document.querySelectorAll('pre')[$idx].textContent") as String
			}
		}

		private fun getCommentCount(webView: WebView): Int = runOnFxThread {
			(webView.engine.executeScript(
				"""
				(function() {
					var n = 0;
					var nodes = document.body.childNodes;
					for (var i = 0; i < nodes.length; i++) {
						if (nodes[i].nodeType === 8) n++;
					}
					return n;
				})()
				""".trimIndent()
			) as Number).toInt()
		}
	}
}
