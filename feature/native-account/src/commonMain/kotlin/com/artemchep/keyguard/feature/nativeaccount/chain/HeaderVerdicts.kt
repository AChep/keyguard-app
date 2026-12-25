package com.artemchep.keyguard.feature.nativeaccount.chain

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** What a device makes of an entry it holds, from the lowest. */
enum class EntryVerdict {
    Void,

    /** A removal has stopped access, but its historical evidence is still arriving. */
    PendingCut,

    /** Not whole yet, or not yet shown inside a cut-off: it does not count there, and is not void. */
    CannotTell,

    Counts,
}

/**
 * The verdict on each header a device holds.
 *
 * @property unread the headers whose key the device does not hold: no rule reads them.
 * @property readable the other headers, by id.
 * @property verdicts each readable header's verdict.
 * @property whole the readable headers that are whole (rule 3).
 * @property failing the readable headers that fail rule 1 or 2: void for that, not by a removal.
 * @property cutOffs which removals cover a chain.
 */
class HeaderVerdicts private constructor(
    val unread: Set<Id>,
    val readable: Map<Id, EntryHeader>,
    val verdicts: Map<Id, EntryVerdict>,
    val whole: Set<Id>,
    val failing: Set<Id>,
    val cutOffs: CutOffs,
) {
    companion object {
        /** The verdicts on the headers [holdings] holds, under [state] and [keys]. */
        fun of(
            holdings: Holdings,
            state: AccountState,
            keys: KeyState,
        ): HeaderVerdicts {
            val rules = HeaderRules(holdings, state, keys)
            val (readableHeaders, unread) = holdings.headers.values.partition(rules::isReadable)
            val readable = readableHeaders.associateBy { it.id }
            val whole = wholeEntries(readable, rules::isValid)
            val insides = rules.insides(readable::get)
            return HeaderVerdicts(
                unread = unread.map { it.id }.toSet(),
                readable = readable,
                verdicts = readable.mapValues { (id, header) -> rules.verdict(header, id in whole, insides) },
                whole = whole,
                failing = readableHeaders.filter(rules::fails).map { it.id }.toSet(),
                cutOffs = rules.cutOffs,
            )
        }
    }
}
