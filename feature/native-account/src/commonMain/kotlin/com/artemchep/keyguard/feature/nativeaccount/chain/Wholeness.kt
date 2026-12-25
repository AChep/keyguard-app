package com.artemchep.keyguard.feature.nativeaccount.chain

import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/**
 * The entries of [headers] that are whole: the device holds every
 * entry each leads back to through `prev`, to the first entry of its chain, and [isValid]
 * accepts each of those, signed and allowed. A `prev` of another chain leads nowhere.
 */
fun wholeEntries(
    headers: Map<Id, EntryHeader>,
    isValid: (EntryHeader) -> Boolean,
): Set<Id> {
    val answers = mutableMapOf<Id, Boolean>()
    for (header in headers.values) {
        // Every entry walked from `header` has the answer the walk ends with.
        val path = mutableListOf<Id>()
        var entry = header
        var answer = answers[entry.id]
        while (answer == null) {
            path += entry.id
            when (val step = stepBack(entry, headers, isValid)) {
                is Step.End -> answer = step.whole

                is Step.Back -> {
                    entry = step.previous
                    answer = answers[entry.id]
                }
            }
        }
        path.forEach { answers[it] = answer }
    }
    return answers.filterValues { it }.keys
}

/**
 * [entry] is whole if it is the first of its chain, or if [previous], the header its `prev`
 * names among those the device reads, is of the same chain, [isValid] accepts it, and it is
 * whole. This is what [wholeEntries] works out, one entry at a time.
 */
fun isWholeAfter(
    entry: EntryHeader,
    previous: EntryHeader?,
    previousIsWhole: Boolean,
    isValid: (EntryHeader) -> Boolean,
): Boolean = entry.prev == null || (linksBack(entry, previous, isValid) && previousIsWhole)

/** `true` if [previous], the header [entry]'s `prev` names, leads on: held, of the same chain, and valid. */
private fun linksBack(
    entry: EntryHeader,
    previous: EntryHeader?,
    isValid: (EntryHeader) -> Boolean,
): Boolean = previous != null && previous.chain == entry.chain && isValid(previous)

private sealed interface Step {
    /** The walk goes on to [previous]. */
    data class Back(val previous: EntryHeader) : Step

    /** The walk ends: at the first entry of the chain, or at a link that does not hold. */
    data class End(val whole: Boolean) : Step
}

private fun stepBack(
    entry: EntryHeader,
    headers: Map<Id, EntryHeader>,
    isValid: (EntryHeader) -> Boolean,
): Step {
    val previous = entry.prev?.let(headers::get)
    return when {
        entry.prev == null -> Step.End(whole = true)
        previous == null || !linksBack(entry, previous, isValid) -> Step.End(whole = false)
        else -> Step.Back(previous)
    }
}
