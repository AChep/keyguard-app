package com.artemchep.keyguard.feature.nativeaccount.chain

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.account.mayRead
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/**
 * Whether a device takes [header], offered as an entry of its chain (the entry must be signed
 * and allowed). Rules 1 and 2 are judged by the statements the device holds; while it lacks
 * one of them it waits. Of a chain no cut-off covers it takes an entry once it holds its
 * `prev`; of a covered chain, from the named entries backwards; of a private part, once the
 * entry is whole there. Answers [EntryAnswer.Take], [EntryAnswer.Wait], [EntryAnswer.Refuse],
 * [EntryAnswer.Outside] or [EntryAnswer.NoKey].
 *
 * [held] looks up a header by id and [counts] says whether it counts.
 */
@Suppress("LongParameterList") // The statements' answers, and the two lookups of headers.
fun judgeEntry(
    header: EntryHeader,
    holdings: Holdings,
    state: AccountState,
    keys: KeyState,
    cutOffs: CutOffs,
    held: (Id) -> EntryHeader?,
    counts: (Id) -> Boolean,
): EntryAnswer = EntryIntake(holdings, state, keys, cutOffs, held, counts).judge(header)

/**
 * One arrival with fixed statements and a growing set of held headers. An accepted entry
 * of a covered chain proves its immediate predecessor is inside at least one cut-off.
 * This shortcut is for taking only. Verdicts still intersect every covering cut-off.
 */
internal class EntryIntake(
    private val holdings: Holdings,
    private val state: AccountState,
    private val keys: KeyState,
    private val cutOffs: CutOffs,
    private val held: (Id) -> EntryHeader?,
    private val counts: (Id) -> Boolean,
) {
    private val predecessors = mutableMapOf<ChainId, MutableSet<Id>>()

    fun judge(header: EntryHeader): EntryAnswer {
        val collection = holdings.collectionOf(header)
        val privatePart = holdings.privatePartOf(collection) != null
        return when {
            failsRuleOneOrTwo(header, holdings) -> EntryAnswer.Refuse
            !canJudge(header, holdings, state, privatePart) -> EntryAnswer.Wait
            !keys.holds(collection, header.key) -> EntryAnswer.NoKey
            privatePart -> judgePrivatePartPlace(header, held, counts)
            header.id in predecessors[header.chain].orEmpty() -> EntryAnswer.Take
            else -> judgeChainPlace(header, holdings, held, cutOffs.covering(header))
        }
    }

    /** Only after admission as a chain entry. A deferred or by-id offer proves nothing. */
    fun took(header: EntryHeader) {
        val prev = header.prev ?: return
        if (cutOffs.covering(header).isEmpty()) return
        predecessors.getOrPut(header.chain) { mutableSetOf() }.add(prev)
    }
}

/**
 * Whether a device takes [header] by its id alone, handed over with an entry that names it in
 * `replaces`: void ones too, by a reader of its collection that holds its key (no header is
 * held without its key, which needs its `auth` to count). A private part's header is held only
 * as an entry of its chain.
 */
fun judgeHeaderById(
    header: EntryHeader,
    holdings: Holdings,
    state: AccountState,
    keys: KeyState,
): EntryAnswer {
    val collection = holdings.collectionOf(header)
    return when {
        holdings.privatePartOf(collection) != null -> EntryAnswer.Refuse
        !holdsKeyOf(header, holdings, state, keys) -> EntryAnswer.NoKey
        mayRead(collection, holdings, state, keys) -> EntryAnswer.Take
        else -> EntryAnswer.Refuse
    }
}

/** The device holds the `deviceAdd` of `dev` and the `auth`, and the header fails rule 1 or 2 by them. */
private fun failsRuleOneOrTwo(
    header: EntryHeader,
    holdings: Holdings,
): Boolean = holdings.holdsStatement(header.device) && holdings.holdsStatement(header.auth) &&
    !isSignedAndAllowed(header, holdings)

/**
 * The device holds what rules 1 and 2 need, counting, and its person reads the collection:
 * only readers hold a chain. In a private part, a `deviceAdd` kept void beside a header that
 * its person signed is enough.
 */
private fun canJudge(
    header: EntryHeader,
    holdings: Holdings,
    state: AccountState,
    inPrivatePart: Boolean,
): Boolean {
    val signed = isSignedByWhatIsHeld(header, holdings, state)
    val reads = inPrivatePart || state.accessOf(holdings.person, holdings.collectionOf(header)) != null
    return signed && header.auth in state.counting && reads
}

/** The first of its chain, or behind an entry of the same chain that counts there. */
private fun judgePrivatePartPlace(
    header: EntryHeader,
    held: (Id) -> EntryHeader?,
    counts: (Id) -> Boolean,
): EntryAnswer {
    val prev = header.prev ?: return EntryAnswer.Take
    val previous = held(prev)
    val whole = previous != null && previous.chain == header.chain && counts(prev)
    return if (whole) EntryAnswer.Take else EntryAnswer.Wait
}

/**
 * Of a covered chain it takes an entry some cut-off names, or one an entry inside that
 * cut-off names as `prev`. Of a chain no cut-off covers it takes entries in order.
 */
private fun judgeChainPlace(
    header: EntryHeader,
    holdings: Holdings,
    held: (Id) -> EntryHeader?,
    covering: List<CarriesCutOffs>,
): EntryAnswer {
    if (covering.isEmpty()) {
        val inOrder = header.prev == null || header.prev.let(held) != null
        return if (inOrder) EntryAnswer.Take else EntryAnswer.Wait
    }
    val headers = { id: Id -> if (id == header.id) header else held(id) }
    val shownInside = covering.any { removal ->
        removal.cuts[header.chain].orEmpty().any { named ->
            // The offered header passed rules 1 and 2, so a walk reaching it includes it.
            header.id in named ||
                header.id in insideCutOff(named, header.chain, headers) { isSignedAndAllowed(it, holdings) }.entries
        }
    }
    return when {
        shownInside -> EntryAnswer.Take
        covering.any { it.pages != null } -> EntryAnswer.Wait
        else -> EntryAnswer.Outside
    }
}
