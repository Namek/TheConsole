package net.namekdev.theconsole.utils

import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioFormat.Encoding.PCM_SIGNED
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.AudioSystem.getAudioInputStream
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import net.namekdev.theconsole.utils.api.IAudioFilePlayer

/**
 * Usage:
 * ```
 * val player: IAudioFilePlayer = AudioFilePlayer()
 * player.play("something.mp3")
 * player.play("something.ogg")
 * ```
 */
class AudioFilePlayer : IAudioFilePlayer, AutoCloseable {
	private val stateLock = Any()
	private var executor: ExecutorService? = null
	private val activeLines: MutableSet<SourceDataLine> = Collections.newSetFromMap(IdentityHashMap())
	@Volatile
	private var disposed = false

	override fun playSync(filePath: String): Boolean {
		if (disposed) {
			return false
		}
		val file = File(filePath)
		if (!file.exists()) {
			return false
		}
		return playSync(file)
	}

	override fun play(filePath: String): Boolean {
		if (disposed) {
			return false
		}
		val file = File(filePath)
		if (!file.exists()) {
			return false
		}

		val exec = getOrCreateExecutor() ?: return false
		return try {
			exec.execute {
				playSync(filePath)
			}
			true
		} catch (_: RejectedExecutionException) {
			false
		}
	}

	private fun getOrCreateExecutor(): ExecutorService? = synchronized(stateLock) {
		if (disposed) {
			return null
		}
		executor ?: Executors.newSingleThreadExecutor { runnable ->
			Thread(runnable, "AudioFilePlayer").apply { isDaemon = true }
		}.also { executor = it }
	}

	private fun registerActiveLine(line: SourceDataLine): Boolean = synchronized(stateLock) {
		if (disposed) {
			false
		} else {
			activeLines.add(line)
			true
		}
	}

	private fun unregisterActiveLine(line: SourceDataLine) {
		synchronized(stateLock) {
			activeLines.remove(line)
		}
	}

	fun dispose() {
		val execToShutdown: ExecutorService?
		val linesToStop: List<SourceDataLine>
		synchronized(stateLock) {
			if (disposed) return
			disposed = true
			execToShutdown = executor
			executor = null
			linesToStop = ArrayList(activeLines)
			activeLines.clear()
		}

		for (line in linesToStop) {
			try {
				line.stop()
			} catch (_: Exception) {
			}
			try {
				line.flush()
			} catch (_: Exception) {
			}
			try {
				line.close()
			} catch (_: Exception) {
			}
		}

		execToShutdown?.shutdownNow()
	}

	override fun close() {
		dispose()
	}

	private fun playSync(file: File): Boolean {
		if (disposed) {
			return false
		}
		return try {
			getAudioInputStream(file).use { input ->
				playStream(input)
			}
		} catch (_: Exception) {
			false
		}
	}

	internal fun playStream(
		input: AudioInputStream,
		lineFactory: (AudioFormat) -> SourceDataLine? = ::defaultLineFactory,
		streamConverter: (AudioFormat, AudioInputStream) -> AudioInputStream = { outFormat, src ->
			getAudioInputStream(outFormat, src)
		},
	): Boolean {
		if (disposed || Thread.currentThread().isInterrupted) {
			return false
		}

		val outFormat = getOutFormat(input.format)
		var line: SourceDataLine? = null
		return try {
			line = lineFactory(outFormat)
			if (line != null) {
				if (!registerActiveLine(line)) {
					return false
				}
				line.open(outFormat)
				if (disposed || Thread.currentThread().isInterrupted) {
					return false
				}
				line.start()
				streamConverter(outFormat, input).use { converted ->
					stream(converted, line)
				}
				if (!disposed && !Thread.currentThread().isInterrupted) {
					line.drain()
					line.stop()
				}
			}
			!disposed && !Thread.currentThread().isInterrupted
		} catch (_: Exception) {
			false
		} finally {
			if (line != null) {
				unregisterActiveLine(line)
				try {
					line.close()
				} catch (_: Exception) {
				}
			}
		}
	}

	private fun defaultLineFactory(outFormat: AudioFormat): SourceDataLine? {
		val info = DataLine.Info(SourceDataLine::class.java, outFormat)
		return AudioSystem.getLine(info) as? SourceDataLine
	}

	private fun getOutFormat(inFormat: AudioFormat): AudioFormat {
		val ch = inFormat.channels
		val rate = inFormat.sampleRate
		return AudioFormat(PCM_SIGNED, rate, 16, ch, ch * 2, rate, false)
	}

	@Throws(IOException::class)
	private fun stream(input: AudioInputStream, line: SourceDataLine) {
		val buffer = ByteArray(65536)
		while (!disposed && !Thread.currentThread().isInterrupted) {
			val n = input.read(buffer, 0, buffer.size)
			if (n == -1 || disposed || Thread.currentThread().isInterrupted) {
				break
			}
			line.write(buffer, 0, n)
		}
	}
}
