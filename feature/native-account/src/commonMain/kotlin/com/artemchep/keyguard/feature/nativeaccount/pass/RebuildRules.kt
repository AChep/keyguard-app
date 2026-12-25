package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderRules
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.item.HeldItem
import com.artemchep.keyguard.feature.nativeaccount.item.ItemFields
import com.artemchep.keyguard.feature.nativeaccount.item.shown
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRules
import com.artemchep.keyguard.feature.nativeaccount.keep.hidingWinner
import com.artemchep.keyguard.feature.nativeaccount.keep.isOwnLeftOut
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.HeaderAuthority
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef

/** A single statement snapshot for a rebuild. Finish every chain before reading any item. */
class RebuildRules(statements: StatementsHeld) {
    private val holdings = statements.asHoldings
    val state = statements.state
    val keys = statements.keys
    private val rules = HeaderRules(holdings, state, keys)
    private val erasing = ErasingRules(holdings, state, rules.cutOffs)
    private val answering = ItemAnswering(state, erasing)

    /** Whether adding only these removals of [device] can change timers even for unchanged verdicts. */
    fun replacementHoldChanged(
        device: Id,
        added: Set<Id>,
    ): Boolean = erasing.replacementHoldChanged(device, added)

    fun chain(chain: ChainId) = RebuildChain(chain, holdings.collectionOfAuth(chain.auth), rules)

    /** For named starts on other chains. Their stored facts may be from an earlier rebuild. */
    fun readable(header: HeaderAuthority): Boolean = rules.isReadable(header)

    /**
     * Only the visible values and winners used by a kept row. The caller has already
     * applied each copy's purge to item membership. Merged statements exclude purges.
     * Additional alternatives in [com.artemchep.keyguard.feature.nativeaccount.keep.MergedCopy]
     * never have a winner, and the full reader remains responsible for those details.
     */
    fun keptRow(
        headers: List<EntryHeader>,
        verdicts: Map<Id, EntryVerdict>,
        payloads: Set<Id>,
    ): ItemAnswer {
        val fields = keptFields(headers, verdicts)
        return ItemAnswer(
            fields.answers(purged = false, payloads::contains),
            emptySet(),
            emptyMap(),
        )
    }

    /** A cut can hide the only header of an item. Derive authorship and validity
     * from the frozen statements, even after a later grant or device removal. */
    fun excludedPaths(
        headers: List<EntryHeader>,
        verdicts: Map<Id, EntryVerdict>,
        payloads: Set<Id>,
    ): Map<EntryHeader, List<FieldPath>> {
        val excluded = headers.filter { holdings.isOwnLeftOut(it, verdicts[it.id], rules::fails) }
        if (excluded.isEmpty()) return emptyMap()
        val fields = keptFields(headers, verdicts)
        val seen = mutableMapOf<Id, Set<Id>>()
        return excluded.associateWith { header ->
            header.change.fields.filter { path ->
                val winner = fields.winningHeader(path)
                val hides = shown(path, winner, purged = false, payloads::contains).hidingWinner
                hides == null || header.id !in seen.getOrPut(hides) { fields.seenBy(hides) }
            }
        }.filterValues { it.isNotEmpty() }
    }

    private fun keptFields(
        headers: List<EntryHeader>,
        verdicts: Map<Id, EntryVerdict>,
    ): ItemFields = ItemFields.of(
        headers.filter { it.id in verdicts },
        verdicts::get,
        verdicts::containsKey,
        purged = false,
    )

    fun itemHistory(item: ItemKey) = RebuildItem(item.collection, item in state.purged, erasing)

    fun keptHistory() = RebuildItem(null, false, null)

    /** Read one item, including unread headers for erasure. Foreign references use fresh facts. */
    fun answer(
        item: ItemKey,
        entries: List<HeldHeader>,
        payloads: Set<Id>,
        readable: (Id) -> Boolean,
    ): ItemAnswer {
        val headers = entries.associate { it.header.id to it.header }
        val verdicts = entries.mapNotNull { held ->
            checkNotNull(held.facts).verdict?.let { held.header.id to it }
        }.toMap()
        val fields = ItemFields.of(
            headers.values.filter { it.id in verdicts },
            verdicts::get,
            { id -> if (id in headers) id in verdicts else readable(id) },
            item in state.purged,
        )
        return answering.answer(HeldItem(item, headers, verdicts, fields, payloads))
    }
}

/** One node per distinct id, including gaps. Links point directly to nodes in this chain.
 * The map owns the only copy of each id. No change, key, payload or per-cut set survives here.
 */
class RebuildChain internal constructor(
    private val chain: ChainId,
    val collection: Id?,
    private val rules: HeaderRules,
) {
    private class Link {
        var present = false
        var previous: Link? = null
        var valid = false
        var whole: Boolean? = null
        var verdict: EntryVerdict? = null
        var inside = false
        var cached: HeaderFacts? = null
    }

    private val links = HashMap<Id, Link>()

    /**
     * Add every decoded header, including those held by id. [cached] can suppress an
     * unchanged output when placement is current. It never participates in judgment.
     */
    fun add(
        id: Id,
        prev: Id?,
        key: KeyRef,
        signed: Boolean,
        cached: HeaderFacts? = null,
    ) {
        val link = links.getOrPut(id, ::Link)
        check(!link.present)
        link.present = true
        link.cached = cached
        val authority = ChainAuthority(chain, key, signed)
        if (rules.isReadable(authority)) {
            link.valid = rules.isValid(authority)
            link.verdict = rules.beforeCuts(authority)
            link.previous = prev?.let { links.getOrPut(it, ::Link) }
        }
    }

    /**
     * A named id absent here can still be a readable start on a different chain.
     * [emitAll] can replace individual writes only if every present link changed
     * to the same result. Gaps are never part of that set.
     */
    fun finish(
        readableElsewhere: (Id) -> Boolean,
        emitAll: ((HeaderFacts) -> Unit)? = null,
        emit: (Id, HeaderFacts) -> Unit,
    ) {
        settleWholeness()
        for (removal in rules.cutOffs.covering(chain)) {
            val cuts = removal.cuts[chain]
            when {
                removal.pages != null -> links.values.forEach { it.restrict(EntryVerdict.PendingCut) }

                cuts.isNullOrEmpty() -> {
                    applyCut(emptySet(), readableElsewhere)
                    break
                }

                else -> for (named in cuts) applyCut(named, readableElsewhere, rules.unresolved(removal))
            }
        }
        if (emitAll != null) {
            val common = uniformChange()
            if (common != null) return emitAll(common)
        }
        for ((id, link) in links) {
            if (!link.present) continue
            val facts = link.facts()
            if (link.cached != facts) emit(id, facts)
        }
    }

    private fun Link.facts(): HeaderFacts = verdict?.let {
        HeaderFacts(readable = true, whole = checkNotNull(whole), verdict = it)
    } ?: HeaderFacts.Unread

    private fun uniformChange(): HeaderFacts? {
        var common: HeaderFacts? = null
        for (link in links.values) {
            if (!link.present) continue
            val next = link.facts()
            if (link.cached == next || (common != null && common != next)) return null
            common = next
        }
        return common
    }

    /** A root is whole even when invalid. Only a valid predecessor continues the walk. */
    private fun settleWholeness() {
        val path = ArrayList<Link>()
        for (start in links.values) {
            if (start.verdict == null || start.whole != null) continue
            var link = start
            while (link.whole == null) {
                path += link
                link.whole = false // A cycle cannot reach a root.
                link = link.previous?.takeIf { it.valid } ?: break
            }
            val whole = link.previous == null || link.whole == true
            for (step in path) {
                step.whole = whole
                if (!whole) step.restrict(EntryVerdict.CannotTell)
            }
            path.clear()
        }
    }

    /** Preserve valid prefixes even when another start or an earlier link is missing. */
    private fun applyCut(
        named: Set<Id>,
        readableElsewhere: (Id) -> Boolean,
        pending: EntryVerdict = EntryVerdict.CannotTell,
    ) {
        var complete = true
        for (id in named) {
            var link = links[id]
            if (link == null || !link.present) {
                if (!readableElsewhere(id)) complete = false
                continue
            }
            while (link != null && !link.inside) {
                if (!link.valid) {
                    complete = false
                    break
                }
                link.inside = true
                link = link.previous
            }
        }
        val outside = if (complete) EntryVerdict.Void else pending
        for (link in links.values) {
            if (!link.inside) link.restrict(outside)
            link.inside = false
        }
    }

    private fun Link.restrict(limit: EntryVerdict) {
        verdict = verdict?.let { minOf(limit, it) }
    }
}

/** The chain supplies both ids for all its headers. */
class ChainAuthority(
    chain: ChainId,
    override val key: KeyRef,
    override val signed: Boolean,
) : HeaderAuthority {
    override val device = chain.device
    override val auth = chain.auth
}
