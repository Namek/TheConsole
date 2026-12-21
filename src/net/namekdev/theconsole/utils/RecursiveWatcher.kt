package net.namekdev.theconsole.utils

import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.FileVisitor
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.StandardWatchEventKinds.OVERFLOW
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.util.LinkedList
import java.util.Queue
import java.util.TreeMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The recursive file watcher monitors a folder (and its sub-folders).
 * The modified version collects all events to remove duplicates.
 *
 * The class walks through the file tree and registers a watch to every sub-folder.
 * For new folders, a new watch is registered, and stale watches are removed.
 *
 * @author Philipp C. Heckel <philipp.heckel@gmail.com>
 * @author Namek
 */
class RecursiveWatcher(
	private val root: Path,
	private val settleDelay: Int,
	private val listener: WatchListener,
) {
	private val running = AtomicBoolean(false)

	private var watchService: WatchService? = null
	private var watchThread: Thread? = null
	private val pathToWatchKeyMap = HashMap<Path, WatchKey>()
	private val watchKeyToPathMap = HashMap<WatchKey, Path>()

	private val eventQueue: Queue<FileChangeEvent> = LinkedList()
	private val eventQueueByFilename = TreeMap<String, FileChangeEvent>()

	private var settleExecutor: ScheduledExecutorService? = null
	private var pendingSettleTask: ScheduledFuture<*>? = null

	/**
	 * Starts the watcher service and registers watches in all of the sub-folders of
	 * the given root folder.
	 *
	 * **Important:** This method returns immediately, even though the watches
	 * might not be in place yet. For large file trees, it might take several seconds
	 * until all directories are being monitored. For normal cases (1-100 folders), this
	 * should not take longer than a few milliseconds.
	 */
	@Throws(IOException::class)
	fun start() {
		val service = FileSystems.getDefault().newWatchService()
		watchService = service
		settleExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
			Thread(runnable, "WatchTimer").apply { isDaemon = true }
		}
		running.set(true)

		val thread = Thread({
			if (running.get()) {
				walkTreeAndSetWatches()
			}

			while (running.get()) {
				try {
					val watchKey = service.take()
					val folder = synchronized(this) { watchKeyToPathMap[watchKey] }

					for (event in watchKey.pollEvents()) {
						try {
							val kind = event.kind()
							if (kind == OVERFLOW || kind.type() != Path::class.java || folder == null) {
								continue
							}

							val evt = castToPathEvent(event)
							val path = evt.context()
							val fullPath = folder.resolve(path)
							println("${evt.kind()}: $fullPath")

							synchronized(this) {
								val prevEvt = eventQueueByFilename[fullPath.toString()]
								if (prevEvt != null) {
									if (prevEvt.eventType == evt.kind()) {
										return@synchronized
									}
									if (prevEvt.eventType == ENTRY_CREATE && evt.kind() == ENTRY_MODIFY) {
										return@synchronized
									}
								}

								val changeEvent = FileChangeEvent(folder, evt)
								eventQueueByFilename[fullPath.toString()] = changeEvent
								eventQueue.add(changeEvent)
							}
						} catch (exc: Exception) {
							exc.printStackTrace()
						}
					}

					watchKey.reset()
					resetWaitSettlementTimer()
				} catch (_: Exception) {
					running.set(false)
				}
			}
		}, "Recursive Watcher").apply {
			isDaemon = true
		}

		watchThread = thread
		thread.start()
	}

	@Synchronized
	fun stop() {
		running.set(false)
		pendingSettleTask?.cancel(false)
		pendingSettleTask = null
		settleExecutor?.shutdownNow()
		settleExecutor = null

		val thread = watchThread
		watchThread = null
		try {
			watchService?.close()
		} catch (_: IOException) {
		} finally {
			watchService = null
			thread?.interrupt()
		}
	}

	@Synchronized
	private fun resetWaitSettlementTimer() {
		pendingSettleTask?.cancel(false)
		val executor = settleExecutor
		if (!running.get() || executor == null || executor.isShutdown) {
			pendingSettleTask = null
			return
		}

		pendingSettleTask = executor.schedule({
			if (!running.get()) return@schedule
			walkTreeAndSetWatches()
			unregisterStaleWatches()
			fireObtainedEventQueue()
		}, settleDelay.toLong(), TimeUnit.MILLISECONDS)
	}

	@Synchronized
	private fun walkTreeAndSetWatches() {
		try {
			Files.walkFileTree(root, object : FileVisitor<Path> {
				override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
					registerWatch(dir)
					return FileVisitResult.CONTINUE
				}

				override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult =
					FileVisitResult.CONTINUE

				override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
					FileVisitResult.CONTINUE

				override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult =
					FileVisitResult.CONTINUE
			})
		} catch (_: IOException) {
		}
	}

	@Synchronized
	private fun unregisterStaleWatches() {
		val stalePaths = pathToWatchKeyMap.keys.filter { !Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
		for (stalePath in stalePaths) {
			unregisterWatch(stalePath)
		}
	}

	@Synchronized
	private fun registerWatch(dir: Path) {
		val service = watchService ?: return
		if (!pathToWatchKeyMap.containsKey(dir)) {
			try {
				val watchKey = dir.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY, OVERFLOW)
				pathToWatchKeyMap[dir] = watchKey
				watchKeyToPathMap[watchKey] = dir
			} catch (_: IOException) {
			}
		}
	}

	@Synchronized
	private fun unregisterWatch(dir: Path) {
		val watchKey = pathToWatchKeyMap.remove(dir) ?: return
		watchKey.cancel()
		watchKeyToPathMap.remove(watchKey)
	}

	private fun fireObtainedEventQueue() {
		val snapshot: Queue<FileChangeEvent> = synchronized(this) {
			if (!running.get() || eventQueue.isEmpty()) return
			val copy = LinkedList(eventQueue)
			eventQueue.clear()
			eventQueueByFilename.clear()
			copy
		}
		listener.onWatchEvents(snapshot)
	}

	@Suppress("UNCHECKED_CAST")
	private fun castToPathEvent(event: WatchEvent<*>): WatchEvent<Path> = event as WatchEvent<Path>

	fun interface WatchListener {
		fun onWatchEvents(events: Queue<FileChangeEvent>)
	}

	class FileChangeEvent(
		@JvmField val parentFolderPath: Path,
		event: WatchEvent<Path>,
	) {
		@JvmField val relativePath: Path = event.context()
		@JvmField val eventType: WatchEvent.Kind<Path> = event.kind()
	}
}
