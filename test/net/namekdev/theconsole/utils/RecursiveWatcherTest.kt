package net.namekdev.theconsole.utils

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecursiveWatcherTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun debouncesRapidSavesOnSingleReusableTimerThread() {
		val watchDir = tempFolder.newFolder("watch-debounce").toPath()
		val callbackThreads = ConcurrentHashMap.newKeySet<Thread>()
		val seenFiles = ConcurrentHashMap.newKeySet<String>()
		val callbackCount = AtomicInteger(0)
		val currentLatch = AtomicReference(CountDownLatch(1))

		val watcher = RecursiveWatcher(watchDir, 150) { events ->
			callbackThreads.add(Thread.currentThread())
			for (evt in events) {
				seenFiles.add(evt.relativePath.toString())
			}
			callbackCount.incrementAndGet()
			currentLatch.get().countDown()
		}

		watcher.start()
		try {
			awaitWatcherReady(watchDir, currentLatch)

			// Wave 1: 10 rapid saves well within settleDelay should coalesce and reuse the single timer thread
			val wave1Latch = CountDownLatch(1)
			currentLatch.set(wave1Latch)
			val callbacksBeforeWave1 = callbackCount.get()
			val file1 = watchDir.resolve("script1.js")
			repeat(10) { i ->
				Files.writeString(file1, "console.log($i);", StandardCharsets.UTF_8)
				Thread.sleep(20)
			}
			assertTrue("Timed out waiting for wave 1 callback", wave1Latch.await(5, TimeUnit.SECONDS))
			assertTrue("Expected script1.js in seen files: $seenFiles", seenFiles.contains("script1.js"))
			assertTrue(
				"Expected rapid saves to coalesce into fewer callbacks than 10 saves, got ${callbackCount.get() - callbacksBeforeWave1}",
				callbackCount.get() - callbacksBeforeWave1 < 10,
			)

			// Wave 2: another burst of rapid saves should execute on the exact same reusable WatchTimer thread
			val wave2Latch = CountDownLatch(1)
			currentLatch.set(wave2Latch)
			val file2 = watchDir.resolve("script2.js")
			repeat(5) { i ->
				Files.writeString(file2, "console.log('w2-$i');", StandardCharsets.UTF_8)
				Thread.sleep(20)
			}
			assertTrue("Timed out waiting for wave 2 callback", wave2Latch.await(5, TimeUnit.SECONDS))
			assertTrue("Expected script2.js in seen files: $seenFiles", seenFiles.contains("script2.js"))

			assertEquals("All debounced callbacks must reuse a single WatchTimer thread", 1, callbackThreads.size)
			val timerThread = callbackThreads.single()
			assertEquals("WatchTimer", timerThread.name)
			assertTrue("WatchTimer thread should be a daemon thread", timerThread.isDaemon)
		} finally {
			watcher.stop()
		}
	}

	@Test
	fun stopCancelsPendingTimerAndPreventsPostStopCallbacks() {
		val watchDir = tempFolder.newFolder("watch-stop").toPath()
		val readyLatch = AtomicReference(CountDownLatch(1))
		val postStopCallbacks = AtomicInteger(0)
		val stopped = AtomicBoolean(false)

		val watcher = RecursiveWatcher(watchDir, 250) { _ ->
			if (stopped.get()) {
				postStopCallbacks.incrementAndGet()
			}
			readyLatch.get().countDown()
		}

		watcher.start()
		try {
			awaitWatcherReady(watchDir, readyLatch)

			// Trigger an event so a settlement task is scheduled, then stop before settleDelay elapses
			Files.writeString(watchDir.resolve("pending.js"), "console.log('pending');", StandardCharsets.UTF_8)
			Thread.sleep(30)

			stopped.set(true)
			watcher.stop()

			// Mutate after stop as well
			Files.writeString(watchDir.resolve("after_stop.js"), "console.log('after');", StandardCharsets.UTF_8)
			Thread.sleep(450)

			assertEquals("No watch callbacks should fire after stop()", 0, postStopCallbacks.get())
		} finally {
			watcher.stop()
		}
	}

	@Test
	fun deliversIndependentSnapshotOutsideWatcherMonitorLock() {
		val watchDir = tempFolder.newFolder("watch-snapshot").toPath()
		val readyLatch = AtomicReference(CountDownLatch(1))
		val armedForSnapshot = AtomicBoolean(false)
		val enteredCallback = CountDownLatch(1)
		val releaseCallback = CountDownLatch(1)
		val heldLockInCallback = AtomicBoolean(true)
		val snapshotMutated = AtomicBoolean(false)
		lateinit var watcher: RecursiveWatcher

		watcher = RecursiveWatcher(watchDir, 100) { events ->
			if (!armedForSnapshot.get()) {
				readyLatch.get().countDown()
				return@RecursiveWatcher
			}
			if (armedForSnapshot.compareAndSet(true, false)) {
				heldLockInCallback.set(Thread.holdsLock(watcher))
				val snapshotBefore = events.toList()
				enteredCallback.countDown()
				releaseCallback.await(5, TimeUnit.SECONDS)
				if (events.toList() != snapshotBefore) {
					snapshotMutated.set(true)
				}
			}
		}

		watcher.start()
		try {
			awaitWatcherReady(watchDir, readyLatch)

			armedForSnapshot.set(true)
			Files.writeString(watchDir.resolve("first.js"), "1", StandardCharsets.UTF_8)
			assertTrue("Timed out waiting for snapshot callback", enteredCallback.await(5, TimeUnit.SECONDS))

			// While callback is paused, write another file; watchThread must not deadlock and snapshot must not mutate
			Files.writeString(watchDir.resolve("second.js"), "2", StandardCharsets.UTF_8)
			Thread.sleep(50)
			releaseCallback.countDown()

			assertFalse("Listener callback must run outside RecursiveWatcher monitor lock", heldLockInCallback.get())
			assertFalse("Delivered event queue snapshot must not be mutated concurrently", snapshotMutated.get())
		} finally {
			releaseCallback.countDown()
			watcher.stop()
		}
	}

	private fun awaitWatcherReady(watchDir: Path, latchRef: AtomicReference<CountDownLatch>) {
		val probeFile = watchDir.resolve("_ready_probe.tmp")
		val deadline = System.currentTimeMillis() + 5_000L
		var attempt = 0
		while (System.currentTimeMillis() < deadline) {
			Files.writeString(probeFile, "probe-${attempt++}", StandardCharsets.UTF_8)
			if (latchRef.get().await(300, TimeUnit.MILLISECONDS)) {
				return
			}
		}
		assertTrue("Timed out waiting for RecursiveWatcher to register initial watches", latchRef.get().count == 0L)
	}
}
