package com.artemchep.keyguard.feature.nativeaccount.chain

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke

/**
 * Which removals that count cover a chain: a `revoke` every chain under
 * its grant, a `deviceCut` every chain of its device, a `personRemove` every chain of every
 * device of its person. Whose device it is, the device learns only from a `deviceAdd` that
 * counts. No cut-off covers a chain of a private part.
 */
class CutOffs(
    private val holdings: Holdings,
    private val state: AccountState,
) {
    private val revokesByGrant = state.countingOf<Revoke>().groupBy { it.grant }
    private val cutsByDevice = state.countingOf<DeviceCut>().groupBy { it.device }
    private val removesByPerson = state.countingOf<PersonRemove>().groupBy { it.person }

    /** The removals whose cut-offs cover [header]'s chain. */
    fun covering(header: EntryHeader): List<CarriesCutOffs> = covering(header.chain)

    /** The removals whose cut-offs cover [chain]. */
    fun covering(chain: ChainId): List<CarriesCutOffs> {
        if (holdings.privatePartOf(holdings.collectionOfAuth(chain.auth)) != null) return emptyList()
        val person = state.counting[chain.device]?.by
        return revokesByGrant[chain.auth].orEmpty() +
            cutsByDevice[chain.device].orEmpty() +
            person?.let { removesByPerson[it] }.orEmpty()
    }
}

/**
 * What one cut-off shows inside its chain.
 *
 * @property entries the entries inside: a named one, or one an inside entry of the same chain
 * names as `prev`.
 * @property complete the device holds whole every entry the cut-off names: then every other
 * entry of the chain is outside.
 */
data class Inside(
    val entries: Set<Id>,
    val complete: Boolean,
)

/**
 * Works out what the entries [named] of [chain] show inside, backwards from each, among the
 * headers [header] finds by id. Only a header that [isValid] accepts, signed and allowed, shows anything inside:
 * one that does not shows nothing, and the cut-off is not complete. A named entry the device
 * does not hold, or a `prev` that leads to another chain or to a header it lacks, leaves the
 * cut-off incomplete; a named entry of another chain is left out.
 */
fun insideCutOff(
    named: Set<Id>,
    chain: ChainId,
    header: (Id) -> EntryHeader?,
    isValid: (EntryHeader) -> Boolean,
): Inside {
    val inside = mutableSetOf<Id>()

    // Walks back from `entry`, reached from the named entry `start`; false if the walk leaves
    // the cut-off incomplete.
    tailrec fun walk(
        entry: EntryHeader,
        start: Id,
    ): Boolean {
        val previous = entry.prev?.let(header)
        return when {
            entry.chain != chain -> entry.id == start

            entry.id in inside -> true

            !isValid(entry) -> false

            else -> {
                inside += entry.id
                when {
                    entry.prev == null -> true
                    previous == null -> false
                    else -> walk(previous, start)
                }
            }
        }
    }

    val complete = named
        .map { start -> header(start)?.let { walk(it, start) } ?: false }
        .all { it }
    return Inside(inside, complete)
}
