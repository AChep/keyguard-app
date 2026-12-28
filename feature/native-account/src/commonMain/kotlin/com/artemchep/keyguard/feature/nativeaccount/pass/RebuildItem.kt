package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.item.Field
import com.artemchep.keyguard.feature.nativeaccount.item.FieldDecisions
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.item.seenFrom
import com.artemchep.keyguard.feature.nativeaccount.item.shown
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRow
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRules
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/**
 * An oversized item after chain placement. Keep one id per vertex, replacement links and
 * field memberships. No decoded change, key, SQL row or payload survives its input page.
 * Arrival order is arbitrary. A later page can supply an ancestor or a competing winner.
 * A kept row uses its own verdicts and needs neither requests nor erasure decisions.
 */
class RebuildItem internal constructor(
    collection: Id?,
    private val purged: Boolean,
    private val erasing: ErasingRules?,
) {
    private val common = erasing?.commonRows(collection)
    private val judge = erasing?.takeIf { common == null }
    private val inCollection = judge?.inCollection(collection) == true
    private val nodes = HashMap<Id, Node>()
    private val paths = mutableMapOf<FieldPath, Edits>()

    private class Node(val id: Id) {
        var present = false
        var referenced = false
        var time = 0uL
        var replaces: List<Id>? = null // null for a missing or unreadable header
        var held = false
        var namedByLost = false
        var replaced = false
        var voidOfOther = false
    }

    private class Edits {
        var pending = false
        val counts = mutableListOf<Id>()
        val undecided = mutableListOf<Id>()
        val deleted = mutableSetOf<Id>()
        val setters = mutableListOf<Id>()
        val sources = mutableListOf<Id>()
    }

    private fun node(id: Id): Node = nodes.getOrPut(id) { Node(id) }

    /** Supply every decoded header exactly once, including unread headers for erasure. */
    fun add(
        id: Id,
        chain: ChainId,
        change: Change,
        verdict: EntryVerdict?,
        held: Boolean,
    ) {
        val entry = node(id)
        check(!entry.present)
        entry.present = true
        entry.time = change.time
        entry.held = held
        val lost = inCollection && checkNotNull(judge).isByLostDeviceUncovered(chain)
        if (lost) change.replaces.forEach { node(it).namedByLost = true }
        if (verdict != null) {
            entry.replaces = change.replaces.map { node(it).apply { referenced = true }.id }
        }
        if (held && judge != null) entry.voidOfOther = judge.isVoidOfAnotherPerson(chain.device, verdict)
        if (purged) return
        if (held && judge != null) {
            entry.replaced = change.set.isNotEmpty()
            for (path in change.set) paths.getOrPut(path, ::Edits).setters.add(entry.id)
        }
        if (verdict != null && verdict != EntryVerdict.Void) {
            candidates(entry, change, verdict, lost)
        }
    }

    private fun candidates(
        entry: Node,
        change: Change,
        verdict: EntryVerdict,
        lost: Boolean,
    ) {
        val mayReplace = judge != null && !lost
        for (path in change.fields) {
            val edits = paths.getOrPut(path, ::Edits)
            if (verdict == EntryVerdict.PendingCut) {
                edits.pending = true
            } else if (verdict == EntryVerdict.CannotTell) {
                edits.undecided.add(entry.id)
            } else {
                edits.counts.add(entry.id)
                val deleted = path in change.deleted
                if (deleted) edits.deleted.add(entry.id)
                if (mayReplace && (entry.held || deleted)) edits.sources.add(entry.id)
            }
        }
    }

    /** Only winning timestamps are needed once the graph is released. */
    fun timeOf(id: Id): ULong = nodes.getValue(id).time

    private fun links(id: Id): List<Id>? = nodes[id]?.replaces

    private fun missing(readable: (Id) -> Boolean): Set<Id> {
        if (erasing == null) return emptySet()
        return buildSet {
            for (entry in nodes.values) {
                if (!entry.referenced || entry.replaces != null) continue
                if (entry.present || !readable(entry.id)) add(entry.id)
            }
        }
    }

    fun finish(readable: (Id) -> Boolean): ItemAnswer {
        val lacking = missing(readable)
        val decisions = FieldDecisions(lacking, ::links, ::timeOf)
        val fields = mutableMapOf<FieldPath, FieldAnswer>()
        for ((path, edits) in paths) {
            if (!edits.pending && edits.counts.isEmpty() && edits.undecided.isEmpty()) continue
            val field = if (edits.pending) Field.Pending else decisions.field(edits.counts, edits.undecided)
            val visible = field.winner?.let { winner ->
                shown(winner, winner in edits.deleted) { nodes.getValue(it).held }
            } ?: Shown.Absent
            fields[path] = FieldAnswer(field, visible)
        }
        return ItemAnswer(fields, lacking, erasure(lacking))
    }

    private fun erasure(lacking: Set<Id>): Map<Id, Set<ErasingRow>> {
        if (erasing == null) return emptyMap()
        return if (common == null && paths.values.any { it.pending }) {
            nodes.values.filter { it.held }.associate { it.id to emptySet() }
        } else {
            erasureRows(lacking, erasing)
        }
    }

    private fun erasureRows(
        lacking: Set<Id>,
        erasing: ErasingRules,
    ): Map<Id, Set<ErasingRow>> {
        var previous = emptyList<Id>()
        var seen = emptySet<Id>()
        for (edits in paths.values) {
            if (edits.setters.isEmpty()) continue
            if (edits.sources != previous) {
                seen = seenFrom(edits.sources, lacking, replaces = ::links)
                previous = edits.sources
            }
            for (id in edits.setters) if (id !in seen) nodes.getValue(id).replaced = false
        }
        val result = HashMap<Id, Set<ErasingRow>>()
        for (entry in nodes.values) {
            if (!entry.held) continue
            val replaced = entry.replaced && !entry.namedByLost
            result[entry.id] = common ?: erasing.reasons(replaced, purged, entry.voidOfOther)
        }
        return result
    }
}
