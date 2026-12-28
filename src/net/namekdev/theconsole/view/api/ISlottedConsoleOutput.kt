package net.namekdev.theconsole.view.api

/**
 * Handle to a reserved output position in a [ISlottedConsoleOutput].
 * Must be released once the command owning the slot finishes (or is cancelled).
 */
interface IConsoleOutputSlot {
	fun release()
}

/**
 * Extension of [IConsoleOutput] supporting reserved output slots so output produced
 * asynchronously by a command lands directly after its prompt entry, even if other
 * commands or background logs arrive while it runs.
 */
interface ISlottedConsoleOutput : IConsoleOutput {
	/**
	 * Reserves an output slot at the current end of the output timeline.
	 *
	 * Prompt-echo deduplication contract: when both [promptEntry] and [submittedInput] are non-null,
	 * the first [addInputEntry] call whose text matches [submittedInput] while this slot is active
	 * via [withOutputSlot] is suppressed and returns [promptEntry] instead of appending a duplicate
	 * prompt entry.
	 *
	 * `clear()` invalidation: if [clear] runs after the slot is reserved, or if [promptEntry] is no
	 * longer valid (e.g., cleared, evicted, or disposed), deduplication is cancelled and
	 * [addInputEntry] appends a new entry normally.
	 */
	fun reserveOutputSlot(
		promptEntry: IConsoleOutputEntry? = null,
		submittedInput: String? = null,
	): IConsoleOutputSlot

	/**
	 * Atomically appends the prompt input entry (`> <input>`) and reserves an output slot
	 * directly after it, synchronized with [clear], so neither concurrent background logs nor
	 * [clear] calls can interleave between the prompt entry and its reserved slot.
	 *
	 * The returned slot carries the newly created prompt entry and [input] under the same
	 * prompt-echo deduplication and [clear] invalidation contract as [reserveOutputSlot]:
	 * the first matching `addInputEntry(input)` inside [withOutputSlot] returns the pre-rendered
	 * prompt entry without duplicating it unless [clear] ran after reservation or the prompt entry
	 * became invalid.
	 */
	fun reservePromptOutputSlot(input: String): IConsoleOutputSlot

	/**
	 * Executes [block] with [slot] bound to the current thread so output added during [block]
	 * lands in the reserved slot.
	 *
	 * While [block] executes, prompt-echo deduplication applies at most once: if [slot] was
	 * reserved with a `promptEntry` and `submittedInput`, the first [addInputEntry] call matching
	 * `submittedInput` returns that `promptEntry` without appending a duplicate, provided [clear]
	 * has not run since [slot] was reserved and `promptEntry` is still valid. Subsequent calls,
	 * non-matching inputs, or calls after [clear] / prompt invalidation append normally into [slot].
	 *
	 * This call consumes [slot] and always invokes [IConsoleOutputSlot.release] in a `finally`
	 * block when [block] completes (normally or abruptly), so a slot must not be reused across
	 * multiple [withOutputSlot] calls.
	 */
	fun <T> withOutputSlot(slot: IConsoleOutputSlot, block: () -> T): T
}
