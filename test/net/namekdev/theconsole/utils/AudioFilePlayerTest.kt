package net.namekdev.theconsole.utils

import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.SourceDataLine
import net.namekdev.theconsole.state.ConsoleContext
import net.namekdev.theconsole.testutil.RecordingConsoleOutput
import net.namekdev.theconsole.testutil.StubPromptInput
import net.namekdev.theconsole.view.api.IWindowController
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class AudioFilePlayerTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun lazilyInitializesExecutorAndShutsDownCleanlyOnDispose() {
		val player = AudioFilePlayer()
		assertNull("Executor should not be eagerly created before play()", getExecutor(player))

		val dummyFile = tempFolder.newFile("sample.wav")
		assertTrue(player.play(dummyFile.absolutePath))

		val exec = getExecutor(player)
		assertNotNull("Executor should be lazily initialized on play()", exec)
		assertFalse(exec!!.isShutdown)

		player.close()
		assertNull("Executor reference should be cleared after dispose/close", getExecutor(player))
		assertTrue("Executor should be shut down on dispose/close", exec.isShutdown)

		// Subsequent play after dispose must fail cleanly without spawning a new executor
		assertFalse(player.play(dummyFile.absolutePath))
		assertNull(getExecutor(player))
	}

	@Test
	fun consoleContextDisposeClosesAudioFilePlayer() {
		val dummyFile = tempFolder.newFile("ctx-sample.wav")
		val ctx = ConsoleContext(mock(IWindowController::class.java), StubPromptInput(), RecordingConsoleOutput())
		val player = ctx.jsUtils.audioFilePlayer as AudioFilePlayer

		assertNull(getExecutor(player))
		assertTrue(player.play(dummyFile.absolutePath))
		val exec = getExecutor(player)!!

		ctx.dispose()
		assertTrue("ConsoleContext.dispose() must shut down AudioFilePlayer executor", exec.isShutdown)
		assertFalse(player.play(dummyFile.absolutePath))
	}

	@Test
	fun disposeAbortsActivelyStreamingPlaybackPromptlyWithoutDraining() {
		val player = AudioFilePlayer()
		val writeEntered = CountDownLatch(1)
		val lineStoppedOrClosed = CountDownLatch(1)
		val stopped = AtomicBoolean(false)
		val flushed = AtomicBoolean(false)
		val closed = AtomicBoolean(false)
		val drained = AtomicBoolean(false)

		val stubLine = mock(SourceDataLine::class.java)
		`when`(stubLine.write(any(ByteArray::class.java), anyInt(), anyInt())).thenAnswer { inv ->
			writeEntered.countDown()
			// Simulate SourceDataLine.write() blocking on audio hardware (ignoring thread interrupts)
			// until stop()/close() is invoked.
			val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
			while (!lineStoppedOrClosed.await(20, TimeUnit.MILLISECONDS)) {
				if (System.nanoTime() >= deadline) break
			}
			inv.getArgument<Int>(2)
		}
		doAnswer {
			stopped.set(true)
			lineStoppedOrClosed.countDown()
			null
		}.`when`(stubLine).stop()
		doAnswer {
			flushed.set(true)
			null
		}.`when`(stubLine).flush()
		doAnswer {
			closed.set(true)
			lineStoppedOrClosed.countDown()
			null
		}.`when`(stubLine).close()
		doAnswer {
			drained.set(true)
			null
		}.`when`(stubLine).drain()

		val endlessPcm = object : InputStream() {
			override fun read(): Int = 0
			override fun read(b: ByteArray, off: Int, len: Int): Int {
				b.fill(0, off, off + len)
				return len
			}
		}
		val format = AudioFormat(44100f, 16, 2, true, false)
		val audioStream = AudioInputStream(endlessPcm, format, Long.MAX_VALUE)

		val playResult = AtomicBoolean(true)
		val playDone = CountDownLatch(1)
		val worker = Thread({
			try {
				playResult.set(
					player.playStream(
						input = audioStream,
						lineFactory = { stubLine },
						streamConverter = { _, src -> src },
					)
				)
			} finally {
				playDone.countDown()
			}
		}, "AudioAbortTestWorker").apply {
			isDaemon = true
			start()
		}

		assertTrue("Playback should enter SourceDataLine.write()", writeEntered.await(5, TimeUnit.SECONDS))

		val startMs = System.currentTimeMillis()
		player.dispose()
		assertTrue("Active streaming thread should abort promptly on dispose()", playDone.await(2, TimeUnit.SECONDS))
		val elapsedMs = System.currentTimeMillis() - startMs
		worker.join(1_000)

		assertTrue("Expected fast abort on dispose(), took ${elapsedMs}ms", elapsedMs < 2_000)
		assertFalse("Aborted playStream should return false", playResult.get())
		assertTrue("dispose() must call line.stop()", stopped.get())
		assertTrue("dispose() must call line.flush()", flushed.get())
		assertTrue("dispose() must call line.close()", closed.get())
		assertFalse("playStream must skip line.drain() when aborted by dispose()", drained.get())

		// Post-dispose playSync must bail out immediately
		val dummyFile = tempFolder.newFile("post-dispose.wav")
		assertFalse(player.playSync(dummyFile.absolutePath))
	}

	private fun getExecutor(player: AudioFilePlayer): ExecutorService? {
		val field = AudioFilePlayer::class.java.getDeclaredField("executor")
		field.isAccessible = true
		return field.get(player) as? ExecutorService
	}
}
