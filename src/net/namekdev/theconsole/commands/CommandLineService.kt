package net.namekdev.theconsole.commands

import java.util.IdentityHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javafx.application.Platform
import javafx.event.EventHandler
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import net.namekdev.theconsole.commands.api.ICommandLineHandler
import net.namekdev.theconsole.commands.api.ICommandLineService
import net.namekdev.theconsole.commands.api.ICommandLineUtils
import net.namekdev.theconsole.scripts.execution.ScriptAssertError
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.view.api.IConsoleOutputEntry
import net.namekdev.theconsole.view.api.IConsoleOutputSlot
import net.namekdev.theconsole.view.api.IObservablePromptInput
import net.namekdev.theconsole.view.api.ISlottedConsoleOutput

class CommandLineService(
	private val consoleContext: IConsoleContext,
	commandManager: CommandManager,
) : ICommandLineService, ICommandLineUtils, EventHandler<KeyEvent> {
	private val tabId = NEXT_TAB_ID.incrementAndGet()
	private val basicHandler: ICommandLineHandler = CommandLineHandler(commandManager)
	private val handlerLock = Any()
	@Volatile
	private var currentHandler: ICommandLineHandler? = null
	private var currentHandlerInitStarted = false
	private val initializingHandlers = IdentityHashMap<ICommandLineHandler, Thread>()
	@Volatile
	private var disposed = false
	@Volatile
	private var canceling = false

	private val executorLock = Any()
	private var executionExecutor: ExecutorService? = null
	private var completionExecutor: ExecutorService? = null
	private val shuttingDownExecutors = ArrayList<ExecutorService>()

	private val promptRevision = AtomicLong(0L)
	private val latestCompletionRequestId = AtomicLong(0L)
	private val activeCompletionScope = ThreadLocal<CompletionScope?>()

	private val inputEntryLock = Any()
	private var lastAddedEntry: IConsoleOutputEntry? = null
	private val history = CommandHistory()
	private var temporaryCommandName: String? = null

	init {
		consoleContext.input.setKeyPressHandler(this)
		(consoleContext.input as? IObservablePromptInput)?.setInputChangeListener {
			promptRevision.incrementAndGet()
		}
		resetHandler()
	}

	override var handler: ICommandLineHandler
		get() = currentHandler ?: basicHandler
		set(value) {
			val prevToDispose: ICommandLineHandler?
			synchronized(handlerLock) {
				if (disposed || canceling) return
				val prev = currentHandler
				if (value == prev) return

				val prevInitThread = if (prev != null) initializingHandlers[prev] else null
				prevToDispose = if (prev != null && prev != basicHandler && currentHandlerInitStarted) {
					if (prevInitThread == null) {
						prev
					} else if (prevInitThread === Thread.currentThread()) {
						// Re-entrant switch (e.g. resetHandler() inside init()): claim disposal now
						initializingHandlers.remove(prev)
						prev
					} else {
						// Another thread is mid-init on `prev`; its finally block will dispose `prev`
						null
					}
				} else {
					null
				}

				currentHandler = value
				currentHandlerInitStarted = false
				invalidatePendingCompletions()
			}

			prevToDispose?.dispose()

			synchronized(handlerLock) {
				if (disposed || canceling || currentHandler !== value) {
					return
				}
				currentHandlerInitStarted = true
				initializingHandlers[value] = Thread.currentThread()
			}

			try {
				value.init(consoleContext, this)
			} finally {
				val disposeAfterInit: Boolean
				synchronized(handlerLock) {
					val stillOwnedByInit = initializingHandlers.remove(value) === Thread.currentThread()
					disposeAfterInit = stillOwnedByInit && (disposed || canceling || currentHandler !== value) && value != basicHandler
					if (disposeAfterInit && currentHandler === value) {
						currentHandler = null
						currentHandlerInitStarted = false
					}
				}
				if (disposeAfterInit) {
					value.dispose()
				}
			}
		}

	override fun resetHandler() {
		invalidatePendingCompletions()
		handler = basicHandler
	}

	internal fun beginCancelForDispose() {
		synchronized(handlerLock) {
			canceling = true
		}
		invalidatePendingCompletions()
		consoleContext.input.setKeyPressHandler(null)
		(consoleContext.input as? IObservablePromptInput)?.setInputChangeListener(null)
		shutdownExecutors()
	}

	fun dispose() {
		val handlerToDispose: ICommandLineHandler?
		val shouldDisposeBasic: Boolean
		synchronized(handlerLock) {
			if (disposed) return
			disposed = true
			canceling = true
			val active = currentHandler
			handlerToDispose = if (
				active != null &&
				currentHandlerInitStarted &&
				!initializingHandlers.containsKey(active)
			) {
				active
			} else {
				null
			}
			shouldDisposeBasic = handlerToDispose !== basicHandler
			currentHandler = null
			currentHandlerInitStarted = false
		}

		beginCancelForDispose()

		handlerToDispose?.dispose()
		if (shouldDisposeBasic) {
			basicHandler.dispose()
		}
	}

	private fun shutdownExecutors() {
		val exec: ExecutorService?
		val comp: ExecutorService?
		synchronized(executorLock) {
			exec = executionExecutor
			executionExecutor = null
			comp = completionExecutor
			completionExecutor = null
			exec?.let { shuttingDownExecutors.add(it) }
			comp?.let { shuttingDownExecutors.add(it) }
		}

		exec?.shutdownNow()?.forEach { unrun ->
			(unrun as? CancellableTask)?.releaseSlot()
		}
		comp?.shutdownNow()
	}

	internal fun awaitWorkersTerminated(timeoutMs: Long): Boolean {
		val toWait = synchronized(executorLock) {
			shuttingDownExecutors.removeIf { it.isTerminated }
			ArrayList(shuttingDownExecutors)
		}
		if (toWait.isEmpty()) return true

		val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
		var allTerminated = true
		for (executor in toWait) {
			val remainingNanos = deadlineNanos - System.nanoTime()
			val terminated = if (executor.isTerminated) {
				true
			} else if (remainingNanos > 0) {
				try {
					executor.awaitTermination(remainingNanos, TimeUnit.NANOSECONDS)
				} catch (_: InterruptedException) {
					Thread.currentThread().interrupt()
					executor.isTerminated
				}
			} else {
				false
			}
			if (terminated) {
				synchronized(executorLock) {
					shuttingDownExecutors.remove(executor)
				}
			} else {
				allTerminated = false
			}
		}
		return allTerminated
	}

	private fun getOrCreateExecutionExecutor(): ExecutorService? = synchronized(executorLock) {
		if (disposed || canceling) return@synchronized null
		executionExecutor ?: Executors.newSingleThreadExecutor { runnable ->
			Thread(runnable, "TheConsole-TabExec-$tabId").apply { isDaemon = true }
		}.also { executionExecutor = it }
	}

	private fun getOrCreateCompletionExecutor(): ExecutorService? = synchronized(executorLock) {
		if (disposed || canceling) return@synchronized null
		completionExecutor ?: Executors.newSingleThreadExecutor { runnable ->
			Thread(runnable, "TheConsole-TabComplete-$tabId").apply { isDaemon = true }
		}.also { completionExecutor = it }
	}

	private fun invalidatePendingCompletions() {
		promptRevision.incrementAndGet()
		latestCompletionRequestId.incrementAndGet()
	}

	private fun clearLastAddedEntry() {
		synchronized(inputEntryLock) {
			lastAddedEntry = null
		}
	}

	override fun setInputEntry(text: String?) {
		val scope = activeCompletionScope.get()
		if (scope != null) {
			if (!isCompletionStillValid(scope)) return
			scope.hasInputEntryUpdate = true
			scope.pendingInputEntryText = text
			return
		}
		applyInputEntryDirect(text)
	}

	private fun applyInputEntryDirect(text: String?) {
		synchronized(inputEntryLock) {
			if (text == null) {
				lastAddedEntry = null
				return
			}

			val existing = lastAddedEntry
			if (existing != null && !existing.isValid) {
				lastAddedEntry = null
			}

			val current = lastAddedEntry
			// don't add the same output second time
			if (current == null || current.type != IConsoleOutputEntry.INPUT) {
				val entry = consoleContext.output.addTextEntry(text)
				entry.type = IConsoleOutputEntry.INPUT
				lastAddedEntry = entry
			} else {
				// modify existing text entry
				current.text = text
			}
		}
	}

	override fun setInput(text: String?) {
		setInput(text, -1)
	}

	override fun setInput(text: String?, caretPos: Int) {
		val safeText = text ?: ""
		val resolvedCaret = if (caretPos >= 0) caretPos else safeText.length
		val scope = activeCompletionScope.get()
		if (scope != null) {
			if (!isCompletionStillValid(scope)) return
			scope.workingText = safeText
			scope.workingCaretPos = resolvedCaret
			scope.hasInputUpdate = true
			return
		}
		applyInputDirect(safeText, resolvedCaret)
	}

	private fun applyInputDirect(safeText: String, caretPos: Int) {
		consoleContext.input.text = safeText
		consoleContext.input.cursorPosition = caretPos
	}

	override fun getInput(): String {
		val scope = activeCompletionScope.get()
		if (scope != null) {
			return scope.workingText
		}
		return consoleContext.input.text ?: ""
	}

	override val inputCursorPosition: Int
		get() {
			val scope = activeCompletionScope.get()
			if (scope != null) {
				return scope.workingCaretPos
			}
			return consoleContext.input.cursorPosition
		}

	override fun countSpacesInInput(): Int = getInput().count { it == ' ' }

	override fun handle(evt: KeyEvent) {
		if (disposed || canceling) return

		when (evt.code) {
			KeyCode.TAB -> {
				submitCompletion()
				evt.consume()
			}

			KeyCode.ENTER -> {
				invalidatePendingCompletions()
				val input = getInput()
				if (input.isNotEmpty()) {
					submitCommand(input)
				}
			}

			KeyCode.ESCAPE -> {
				invalidatePendingCompletions()
				setInput("")
				clearLastAddedEntry()

				if (temporaryCommandName == null) {
					history.resetPointer()
				} else {
					temporaryCommandName = null
				}
			}

			KeyCode.BACK_SPACE,
			KeyCode.DELETE -> {
				invalidatePendingCompletions()
				if (getInput().isEmpty()) {
					// forget old entry
					clearLastAddedEntry()
				}
			}

			KeyCode.UP -> {
				invalidatePendingCompletions()
				if (history.hasAny()) {
					val input = getInput()
					if (input == history.current) {
						history.morePast()
					} else {
						temporaryCommandName = input
					}
					setInput(history.current)
				}
			}

			KeyCode.DOWN -> {
				invalidatePendingCompletions()
				if (history.hasAny()) {
					if (history.lessPast()) {
						setInput(temporaryCommandName ?: "")
					} else {
						setInput(history.current)
					}
				}
			}

			else -> {
				if (!evt.code.isModifierKey) {
					promptRevision.incrementAndGet()
				}
			}
		}
	}

	private fun submitCommand(input: String) {
		val slottedOutput = consoleContext.output as? ISlottedConsoleOutput
		val outputSlot = slottedOutput?.reservePromptOutputSlot(input)

		setInput("")
		history.save(input)
		clearLastAddedEntry()
		temporaryCommandName = null
		history.resetPointer()
		invalidatePendingCompletions()

		enqueueSlottedTask(slottedOutput, outputSlot) {
			handler.handleExecution(input, this, consoleContext)
		}
	}

	internal fun submitAction(action: () -> Unit): Boolean {
		if (disposed || canceling) return false

		invalidatePendingCompletions()
		val slottedOutput = consoleContext.output as? ISlottedConsoleOutput
		val outputSlot = slottedOutput?.reserveOutputSlot()

		return enqueueSlottedTask(slottedOutput, outputSlot, action)
	}

	private fun enqueueSlottedTask(
		slottedOutput: ISlottedConsoleOutput?,
		outputSlot: IConsoleOutputSlot?,
		block: () -> Unit,
	): Boolean {
		fun runSafely() {
			try {
				block()
			} catch (assertion: ScriptAssertError) {
				if (assertion.isError) {
					consoleContext.output.addErrorEntry(assertion.text)
				} else {
					consoleContext.output.addTextEntry(assertion.text)
				}
			} catch (exc: Exception) {
				if (!disposed && !canceling) {
					consoleContext.output.addErrorEntry(exc.toString())
				}
			}
		}

		val task = CancellableTask(outputSlot) {
			if (disposed || canceling) {
				outputSlot?.release()
				return@CancellableTask
			}

			if (slottedOutput != null && outputSlot != null) {
				slottedOutput.withOutputSlot(outputSlot) {
					runSafely()
				}
			} else {
				try {
					runSafely()
				} finally {
					outputSlot?.release()
				}
			}
		}

		if (!enqueueExecutionTask(task)) {
			task.releaseSlot()
			return false
		}
		return true
	}

	private fun enqueueExecutionTask(task: CancellableTask): Boolean {
		val executor = getOrCreateExecutionExecutor() ?: return false
		return try {
			executor.execute(task)
			true
		} catch (_: RejectedExecutionException) {
			false
		}
	}

	private fun submitCompletion() {
		val executor = getOrCreateCompletionExecutor() ?: return
		val initialText = consoleContext.input.text ?: ""
		val initialCaret = consoleContext.input.cursorPosition.coerceIn(0, initialText.length)
		val scope = CompletionScope(
			generation = promptRevision.get(),
			requestId = latestCompletionRequestId.incrementAndGet(),
			handler = handler,
			initialText = initialText,
			initialCaretPos = initialCaret,
		)

		try {
			executor.execute {
				if (disposed || canceling || !isCompletionStillValid(scope)) {
					return@execute
				}

				activeCompletionScope.set(scope)
				try {
					scope.handler.handleCompletion()
				} catch (_: Exception) {
					return@execute
				} finally {
					activeCompletionScope.remove()
				}

				if (disposed || canceling || (!scope.hasInputUpdate && !scope.hasInputEntryUpdate)) {
					return@execute
				}
				if (!isCompletionStillValid(scope)) {
					return@execute
				}

				runOnUiThread {
					if (disposed || canceling || !isCompletionStillValid(scope)) {
						return@runOnUiThread
					}
					val liveText = consoleContext.input.text ?: ""
					val liveCaret = consoleContext.input.cursorPosition.coerceIn(0, liveText.length)
					if (liveText != scope.initialText || liveCaret != scope.initialCaretPos) {
						return@runOnUiThread
					}

					if (scope.hasInputUpdate) {
						applyInputDirect(scope.workingText, scope.workingCaretPos)
					}
					if (scope.hasInputEntryUpdate) {
						applyInputEntryDirect(scope.pendingInputEntryText)
					}
				}
			}
		} catch (_: RejectedExecutionException) {
		}
	}

	private fun isCompletionStillValid(scope: CompletionScope): Boolean =
		!disposed &&
			!canceling &&
			promptRevision.get() == scope.generation &&
			latestCompletionRequestId.get() == scope.requestId &&
			handler === scope.handler

	private fun runOnUiThread(action: () -> Unit) {
		if (Platform.isFxApplicationThread()) {
			action()
			return
		}
		try {
			Platform.runLater(action)
		} catch (_: IllegalStateException) {
			// JavaFX toolkit not initialized (e.g. headless unit tests)
			action()
		}
	}

	private class CancellableTask(
		private val outputSlot: IConsoleOutputSlot?,
		private val body: Runnable,
	) : Runnable {
		override fun run() {
			body.run()
		}

		fun releaseSlot() {
			outputSlot?.release()
		}
	}

	private class CompletionScope(
		val generation: Long,
		val requestId: Long,
		val handler: ICommandLineHandler,
		val initialText: String,
		val initialCaretPos: Int,
	) {
		var workingText: String = initialText
		var workingCaretPos: Int = initialCaretPos
		var hasInputUpdate: Boolean = false
		var hasInputEntryUpdate: Boolean = false
		var pendingInputEntryText: String? = null
	}

	companion object {
		private val NEXT_TAB_ID = AtomicInteger(0)
	}
}
