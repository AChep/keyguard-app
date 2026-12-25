package com.artemchep.keyguard.feature.nativeaccount.chain

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.HeaderAuthority
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/**
 * The rules of one header, by the statements a device holds and the header itself: whether the
 * device reads it, whether it is signed and allowed, and its verdict once its wholeness and
 * the cut-offs over its chain are known. They read no other header. [HeaderVerdicts] judges
 * every header with them, a pass the headers that a change touches.
 *
 * @param holdings what the device holds; only its statements and the `deviceAdd` statements
 * kept beside a header are read.
 */
class HeaderRules(
    private val holdings: Holdings,
    private val state: AccountState,
    private val keys: KeyState,
) {
    /** Which removals cover a chain. */
    val cutOffs = CutOffs(holdings, state)

    /** Missing branch headers must not expose a previous winner when the last page arrives. */
    internal fun unresolved(removal: CarriesCutOffs): EntryVerdict =
        if ((holdings.statements[removal.id] as? CarriesCutOffs)?.pages != null) {
            EntryVerdict.PendingCut
        } else {
            EntryVerdict.CannotTell
        }

    /** `true` if the device holds [header]'s key: no rule reads a header it does not. */
    fun isReadable(header: HeaderAuthority): Boolean = holdsKeyOf(header, holdings, state, keys)

    /**
     * Signed and allowed, by statements the device holds: a `dev` whose `deviceAdd` counts, or
     * one kept void beside it that its person signed for a private part, and a held `auth`.
     * Only such a header makes the entry after it whole, or shows anything inside a cut-off.
     */
    fun isValid(header: HeaderAuthority): Boolean =
        isSignedByWhatIsHeld(header, holdings, state) && header.auth in holdings.statements &&
            isSignedAndAllowed(header, holdings)

    /**
     * `true` if [header] fails rule 1 or 2: void for that, not by a removal. Judged only once
     * the device holds the `deviceAdd` of `dev`, counting or kept beside, and the `auth`.
     */
    fun fails(header: HeaderAuthority): Boolean = canJudgeRules(header) && !isSignedAndAllowed(header, holdings)

    /** What the cut-offs show inside their chains, among the headers [readable] finds by id. */
    fun insides(readable: (Id) -> EntryHeader?): CutOffInsides = CutOffInsides(readable, ::isValid)

    /**
     * The verdict on a readable [header] that is [whole] or not (rule 3), with [insides] for
     * the cut-offs over its chain: the lowest of what rules 1, 2 and 4 and each cut-off say.
     */
    fun verdict(
        header: EntryHeader,
        whole: Boolean,
        insides: CutOffInsides,
    ): EntryVerdict {
        val base = beforeCuts(header)
        if (base == EntryVerdict.Void) return base
        val byWhole = if (whole) base else minOf(base, EntryVerdict.CannotTell)
        val byCutOffs = cutOffs.covering(header).flatMap { insidesOf(it, header, insides) }
        return minOf(byWhole, byCutOffs.minOrNull() ?: EntryVerdict.Counts)
    }

    /** Rules that do not depend on any link. The chain walk can discard the key after this. */
    internal fun beforeCuts(header: HeaderAuthority): EntryVerdict {
        if (fails(header)) return EntryVerdict.Void
        val collection = holdings.collectionOf(header)
        val byDevice = when {
            isSignedByWhatIsHeld(header, holdings, state) -> EntryVerdict.Counts
            header.device in holdings.keptBeside -> EntryVerdict.Void
            else -> EntryVerdict.CannotTell
        }
        val exists = (collection != null && collection in state.created) ||
            holdings.privatePartOf(collection) != null
        val byAuth = when {
            exists && header.auth in holdings.statements -> EntryVerdict.Counts
            else -> EntryVerdict.CannotTell
        }
        return minOf(byDevice, byAuth)
    }

    /**
     * For each cut-off of [removal] over [header]'s chain: inside
     * counts, outside is void, else it cannot tell. A removal with none for the chain makes it
     * void; two for one chain both apply, each on its own.
     */
    private fun insidesOf(
        removal: CarriesCutOffs,
        header: EntryHeader,
        insides: CutOffInsides,
    ): List<EntryVerdict> {
        if (removal.pages != null) return listOf(EntryVerdict.PendingCut)
        val cuts = removal.cuts[header.chain]
        return if (cuts.isNullOrEmpty()) {
            listOf(EntryVerdict.Void)
        } else {
            cuts.mapIndexed { index, named ->
                val inside = insides.of(removal, header.chain, index, named)
                when {
                    header.id in inside.entries -> EntryVerdict.Counts
                    inside.complete -> EntryVerdict.Void
                    else -> unresolved(removal)
                }
            }
        }
    }

    /** Rules 1 and 2 are judged only once the device holds the `deviceAdd` of `dev`, and the `auth`. */
    private fun canJudgeRules(header: HeaderAuthority): Boolean =
        (header.device in state.counting || header.device in holdings.keptBeside) &&
            header.auth in holdings.statements
}

/**
 * What each cut-off shows inside its chain, worked out once for each removal and
 * chain, among the headers [readable] finds by id, of which [isValid] accepts those that show
 * anything.
 */
class CutOffInsides(
    private val readable: (Id) -> EntryHeader?,
    private val isValid: (EntryHeader) -> Boolean,
) {
    private val known = mutableMapOf<Triple<Id, ChainId, Int>, Inside>()

    /** What the cut-off [index] of [removal] for [chain], naming [named], shows inside. */
    fun of(
        removal: CarriesCutOffs,
        chain: ChainId,
        index: Int,
        named: Set<Id>,
    ): Inside = known.getOrPut(Triple(removal.id, chain, index)) { insideCutOff(named, chain, readable, isValid) }
}
