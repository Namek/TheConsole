package net.namekdev.theconsole.utils

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.function.Consumer

/**
 * Cross-platform single-instance lock + loopback IPC (Windows / macOS / Linux).
 * Replaces JUnique without external dependencies.
 */
class SingleInstanceLock private constructor(
	private val portFile: Path,
	private val lockChannel: FileChannel,
	private val fileLock: FileLock,
	private val serverSocket: ServerSocket,
	onMessage: Consumer<String>?,
) : AutoCloseable {
	@Volatile
	private var closed = false

	init {
		val listenerThread = Thread({
			while (!closed && !serverSocket.isClosed) {
				try {
					serverSocket.accept().use { client ->
						val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
						val message = reader.readLine()
						if (message != null && onMessage != null) {
							onMessage.accept(message)
						}
					}
				} catch (_: IOException) {
					if (!closed) {
						// ignore transient socket errors while shutting down
					}
				}
			}
		}, "SingleInstanceLock-IPC").apply {
			isDaemon = true
		}
		listenerThread.start()
	}

	override fun close() {
		if (closed) return
		closed = true
		try { serverSocket.close() } catch (_: IOException) {}
		try { Files.deleteIfExists(portFile) } catch (_: IOException) {}
		try { fileLock.release() } catch (_: IOException) {}
		try { lockChannel.close() } catch (_: IOException) {}
	}

	companion object {
		private const val LOCK_FILE = ".instance.lock"
		private const val PORT_FILE = ".instance.port"

		/**
		 * Tries to acquire the single-instance lock in `lockDir`.
		 * @return lock handle if acquired, or `null` if another instance holds it.
		 */
		@JvmStatic
		@Throws(IOException::class)
		fun tryAcquire(lockDir: Path, onMessage: Consumer<String>?): SingleInstanceLock? {
			Files.createDirectories(lockDir)
			val lockFile = lockDir.resolve(LOCK_FILE)
			val portFile = lockDir.resolve(PORT_FILE)

			val channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
			val lock: FileLock? = try {
				channel.tryLock()
			} catch (_: OverlappingFileLockException) {
				null
			}

			if (lock == null) {
				channel.close()
				return null
			}

			var socket: ServerSocket? = null
			try {
				socket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
				Files.writeString(portFile, socket.localPort.toString(), StandardCharsets.UTF_8)
				return SingleInstanceLock(portFile, channel, lock, socket, onMessage)
			} catch (exc: IOException) {
				try { socket?.close() } catch (_: IOException) {}
				try { lock.release() } catch (_: IOException) {}
				try { channel.close() } catch (_: IOException) {}
				throw exc
			}
		}

		/**
		 * Sends a single-line message to an already running instance.
		 */
		@JvmStatic
		fun sendMessage(lockDir: Path, message: String): Boolean {
			val portFile = lockDir.resolve(PORT_FILE)
			if (!Files.exists(portFile)) {
				return false
			}

			return try {
				val port = Files.readString(portFile, StandardCharsets.UTF_8).trim().toInt()
				Socket().use { socket ->
					socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2000)
					val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
					writer.write(message)
					writer.newLine()
					writer.flush()
					true
				}
			} catch (_: Exception) {
				false
			}
		}
	}
}
