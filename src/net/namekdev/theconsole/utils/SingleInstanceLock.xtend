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
class SingleInstanceLock implements AutoCloseable {
	static val LOCK_FILE = ".instance.lock"
	static val PORT_FILE = ".instance.port"

	val Path portFile
	val FileChannel lockChannel
	val FileLock fileLock
	val ServerSocket serverSocket
	volatile var boolean closed = false

	private new(Path portFile, FileChannel lockChannel, FileLock fileLock, ServerSocket serverSocket, Consumer<String> onMessage) {
		this.portFile = portFile
		this.lockChannel = lockChannel
		this.fileLock = fileLock
		this.serverSocket = serverSocket

		val listenerThread = new Thread([
			while (!closed && !serverSocket.isClosed) {
				try {
					val client = serverSocket.accept()
					try {
						val reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
						val message = reader.readLine()
						if (message !== null && onMessage !== null) {
							onMessage.accept(message)
						}
					}
					finally {
						client.close()
					}
				}
				catch (IOException exc) {
					if (!closed) {
						// ignore transient socket errors while shutting down
					}
				}
			}
		], "SingleInstanceLock-IPC")
		listenerThread.daemon = true
		listenerThread.start()
	}

	/**
	 * Tries to acquire the single-instance lock in {@code lockDir}.
	 * @return lock handle if acquired, or {@code null} if another instance holds it.
	 */
	def static SingleInstanceLock tryAcquire(Path lockDir, Consumer<String> onMessage) throws IOException {
		Files.createDirectories(lockDir)
		val lockFile = lockDir.resolve(LOCK_FILE)
		val portFile = lockDir.resolve(PORT_FILE)

		val channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
		var FileLock lock = null
		try {
			lock = channel.tryLock()
		}
		catch (OverlappingFileLockException exc) {
			lock = null
		}

		if (lock === null) {
			channel.close()
			return null
		}

		var ServerSocket socket = null
		try {
			socket = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())
			Files.writeString(portFile, Integer.toString(socket.localPort), StandardCharsets.UTF_8)
			return new SingleInstanceLock(portFile, channel, lock, socket, onMessage)
		}
		catch (IOException exc) {
			if (socket !== null) {
				try { socket.close() } catch (IOException ignored) { }
			}
			try { lock.release() } catch (IOException ignored) { }
			try { channel.close() } catch (IOException ignored) { }
			throw exc
		}
	}

	/**
	 * Sends a single-line message to an already running instance.
	 */
	def static boolean sendMessage(Path lockDir, String message) {
		val portFile = lockDir.resolve(PORT_FILE)
		if (!Files.exists(portFile)) {
			return false
		}

		try {
			val port = Integer.parseInt(Files.readString(portFile, StandardCharsets.UTF_8).trim())
			val socket = new Socket()
			try {
				socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2000)
				val writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
				writer.write(message)
				writer.newLine()
				writer.flush()
				return true
			}
			finally {
				socket.close()
			}
		}
		catch (Exception exc) {
			return false
		}
	}

	override void close() {
		if (closed) { return }
		closed = true
		try { serverSocket.close() } catch (IOException ignored) { }
		try { Files.deleteIfExists(portFile) } catch (IOException ignored) { }
		try { fileLock.release() } catch (IOException ignored) { }
		try { lockChannel.close() } catch (IOException ignored) { }
	}
}
