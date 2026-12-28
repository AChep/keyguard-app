package com.artemchep.keyguard.feature.nativeaccount.keep

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.isOwnRemoval
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.chain.CutOffs
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.item.HeldItem
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** Why a payload is due to be erased. */
enum class ErasingRow {
    /** Row 1: for every field it sets, a counting entry that has seen it replaced the value. */
    Replaced,

    /** Row 2: a `purge` deleted its item for good. */
    Purged,

    /** Row 3: its entry is void, and a device of another person wrote it. */
    VoidOfAnotherPerson,

    /** Row 4: the host deleted its collection, and this is an active device of the host. */
    CollectionDeleted,
}

/**
 * Which erasure rules apply for a payload, apart from the clock: a rule of
 * one item. A payload is due when one does. It is erased 30 days after its row first held on
 * this device, see [decideByClock].
 *
 * - A device that has stopped erases nothing, and no device erases anything of a collection it
 *   no longer reads: that is a kept copy. A stopped device's private part stays.
 * - Row 4 comes first: the payloads of a collection the host deleted go on an active device of
 *   the host, and stay on any other.
 * - Row 1: for every field the payload sets, a counting entry of the same item that has seen
 *   it deletes the field, or sets it with a value this device holds. In a collection, a
 *   replacement written by a device reported lost counts for nothing while no cut-off covers
 *   its chain, and what such an entry names in `replaces` stays. In a private part row 1
 *   applies as it stands.
 * - Row 2: a `purge` that counts names the item.
 * - Row 3: the entry is void, and the `deviceAdd` of its `dev` is another person's. A
 *   person's own changes that a cut-off left out stay; so does an entry whose `deviceAdd` the
 *   device does not hold, since it cannot tell whose it is.
 *
 * @param holdings what the device holds; only its statements are read.
 */
class ErasingRules(
    private val holdings: Holdings,
    private val state: AccountState,
    private val cutOffs: CutOffs,
) {
    private val stopped = !state.isActive(holdings.device)

    private val onHostDevice = holdings.person == holdings.host

    /** Devices that a `deviceRemove` of their own person reports lost. */
    private val reports = state.countingOf<DeviceRemove>()
        .filter { it.lost && holdings.isOwnRemoval(it) }
    private val lostDevices = reports.mapTo(mutableSetOf()) { it.device }

    /**
     * Only removals of one known device were added. A device cut covers every collection
     * chain. A grant or person removal may already cover some, which [rows] checks per item.
     */
    internal fun replacementHoldChanged(
        device: Id,
        added: Set<Id>,
    ): Boolean {
        if (device !in lostDevices) return false
        val cuts = state.countingOf<DeviceCut>().filter { it.device == device }
        val heldBefore = cuts.all { it.id in added } && reports.any { it.device == device && it.id !in added }
        val heldNow = cuts.isEmpty()
        return heldBefore != heldNow
    }

    /** The rows that hold for each payload of [item], including an empty set where none hold. */
    fun rows(item: HeldItem): Map<Id, Set<ErasingRow>> {
        if (item.payloads.isEmpty()) return emptyMap()
        val common = commonRows(item.key.collection)
        return if (common != null) {
            item.payloads.associateWith { common }
        } else if (item.key !in state.purged && EntryVerdict.PendingCut in item.verdicts.values) {
            item.payloads.associateWith { emptySet() }
        } else {
            rowsByPayload(item, inCollection(item.key.collection))
        }
    }

    internal fun inCollection(collection: Id?): Boolean = holdings.privatePartOf(collection) == null

    internal fun commonRows(collection: Id?): Set<ErasingRow>? {
        val inCollection = inCollection(collection)
        return when {
            stopped -> emptySet()

            inCollection && collection in state.deleted ->
                if (onHostDevice) setOf(ErasingRow.CollectionDeleted) else emptySet()

            inCollection && state.accessOf(holdings.person, collection) == null -> emptySet()

            else -> null
        }
    }

    private fun rowsByPayload(
        item: HeldItem,
        inCollection: Boolean,
    ): Map<Id, Set<ErasingRow>> {
        val named = if (inCollection) namedByLostDevices(item) else emptySet()
        val purged = item.key in state.purged
        val replaced = replacedPayloads(item, inCollection)
        return item.payloads.associateWith { id ->
            val header = item.headers.getValue(id)
            reasons(id !in named && id in replaced, purged, isVoidOfAnotherPerson(header.device, item.verdicts[id]))
        }
    }

    /** Share the common decisions instead of allocating a set for each old value. */
    internal fun reasons(
        replaced: Boolean,
        purged: Boolean,
        voidOfOther: Boolean,
    ): Set<ErasingRow> = when {
        purged -> if (voidOfOther) PURGED_VOID else PURGED
        replaced -> if (voidOfOther) REPLACED_VOID else REPLACED
        voidOfOther -> VOID
        else -> emptySet()
    }

    /** Row 1. A payload is replaced only when every field it sets is replaced. */
    private fun replacedPayloads(
        item: HeldItem,
        inCollection: Boolean,
    ): Set<Id> {
        val setters = mutableMapOf<FieldPath, MutableList<Id>>()
        val replaced = mutableSetOf<Id>()
        for (id in item.payloads) {
            val paths = item.headers.getValue(id).change.set
            if (paths.isNotEmpty()) replaced += id
            for (path in paths) setters.getOrPut(path) { mutableListOf() }.add(id)
        }
        // Reuse only the last walk, and only after filtering the sources for this path.
        // A deletion counts even when the same entry sets another field whose payload is missing.
        var previous = emptyList<Id>()
        var seen = emptySet<Id>()
        for ((path, ids) in setters) {
            val sources = item.fields.sourcesFor(path) { other ->
                (other.id in item.payloads || path in other.change.deleted) &&
                    !(inCollection && isByLostDeviceUncovered(other.chain))
            }
            // A lone setter cannot replace itself. A deletion or a different source
            // still needs the walk, even when only one payload sets the path.
            if (ids.size == 1 && sources == ids) {
                replaced.remove(ids.single())
                continue
            }
            if (sources != previous) {
                seen = item.fields.seenByOthers(sources)
                previous = sources
            }
            for (id in ids) if (id !in seen) replaced.remove(id)
        }
        return replaced
    }

    /** Only direct replacements by an uncovered lost device must stay for the host to put back. */
    private fun namedByLostDevices(item: HeldItem): Set<Id> {
        if (lostDevices.isEmpty()) return emptySet()
        return buildSet {
            for (header in item.headers.values) {
                if (isByLostDeviceUncovered(header.chain)) {
                    header.change.replaces.filterTo(this, item.payloads::contains)
                }
            }
        }
    }

    internal fun isByLostDeviceUncovered(chain: ChainId): Boolean =
        chain.device in lostDevices && cutOffs.covering(chain).isEmpty()

    /** Row 3. */
    internal fun isVoidOfAnotherPerson(
        device: Id,
        verdict: EntryVerdict?,
    ): Boolean {
        val writer = holdings.statement(device)?.by
        return verdict == EntryVerdict.Void && writer != null && writer != holdings.person
    }
}

// A purged item has no counting fields, so row 1 cannot hold alongside row 2.
private val REPLACED = setOf(ErasingRow.Replaced)
private val PURGED = setOf(ErasingRow.Purged)
private val VOID = setOf(ErasingRow.VoidOfAnotherPerson)
private val REPLACED_VOID = REPLACED + VOID
private val PURGED_VOID = PURGED + VOID

/**
 * What erasing the payloads [erased] does to their bytes. For the
 * collection as the device reads it, or for a copy just fixed ([FixedCopy.erased]), each is
 * erased: not shown, not handed on, marked with the time. Its bytes stay while a kept copy, or
 * the collection as the device reads it, holds it, and go when none does.
 *
 * @property erased the payloads erased.
 * @property bytesKept those of them whose bytes stay.
 */
data class ErasedBytes(
    val erased: Set<Id>,
    val bytesKept: Set<Id>,
) {
    /** The payloads whose bytes go now. */
    val bytesGone: Set<Id> get() = erased - bytesKept
}

/** The bytes of [erased] stay where [holdsPayload] says a copy or the current reading needs them. */
fun erasedBytes(
    erased: Set<Id>,
    holdsPayload: (Id) -> Boolean,
): ErasedBytes = ErasedBytes(erased, erased.filterTo(mutableSetOf(), holdsPayload))

/**
 * The blobs that stay because a kept copy holds them: each blob the copies
 * held when they were fixed, until they are discarded, whatever the payloads the device reads
 * now list.
 */
fun blobsKept(copies: Collection<KeptCopy>): Set<Id> = copies.flatMapTo(mutableSetOf()) { it.blobs }
