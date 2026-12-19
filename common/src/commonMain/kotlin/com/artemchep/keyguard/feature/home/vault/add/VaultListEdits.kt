package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.editor.DraftEdits
import com.artemchep.keyguard.feature.editor.hasUniqueIds
import com.artemchep.keyguard.feature.editor.storedRowKey
import com.artemchep.keyguard.presentation.editor.EditorChange

// Domain equality ignores element IDs. A swap of otherwise identical rows still matters.
internal fun DSecret.elementIds() = VaultSectionRegistry.identified.associate { it.id to it.ids(this) }

/** A page can stay live only if every changed section is a permutation with unchanged values. */
internal fun VaultDetails.reorderedLists(next: VaultDetails): Map<String, List<String>>? {
    val unchangedDraft = !suppliedKey && !next.suppliedKey && edits == next.edits
    val orders = next.elementIds.filter { (id, ids) -> elementIds[id] != ids }
    val incoming = next.stored?.takeIf { unchangedDraft && orders.isNotEmpty() }
    if (stored == null || incoming == null) return null
    val changes = stored.detailChanges(incoming)
    return orders.takeIf {
        changes.size == orders.size && changes.all { it.kind == EditorChange.Kind.Reordered && it.id in orders }
    }
}

/**
 * Replay only edits to unambiguous stored elements. Keep the latest order when
 * only the other writer moved rows. Local moves can accompany remote content
 * changes, but two different orders require review.
 */
internal fun reconcileVaultLists(
    base: VaultInput,
    draft: VaultInput,
    incoming: VaultInput,
): VaultInput? {
    // A merge creates a new item. Its rows do not own the originals' element IDs.
    if (draft.origins != null || draft.details.suppliedKey) return null
    return draft.details.rebaseRows(base.details, incoming.details, useLatest = false)?.let { remaining ->
        draft.copy(details = incoming.details.copy(edits = remaining))
    }
}

/** Accept a reviewed conflict without discarding independent edits to other elements. */
internal fun takeLatestDetails(
    draft: VaultInput,
    incoming: VaultInput,
): VaultInput {
    val remaining = if (draft.origins == null) {
        draft.details.rebaseRows(draft.details, incoming.details, useLatest = true)
    } else {
        null
    }
    return draft.copy(details = incoming.details.copy(edits = remaining ?: DraftEdits()))
}

private fun VaultDetails.rebaseRows(
    before: VaultDetails,
    after: VaultDetails,
    useLatest: Boolean,
): DraftEdits? {
    val old = before.stored
    val next = after.stored
    val retained = mutableSetOf<String>()
    for ((section, keys) in edits.keys.groupBy(VaultSectionRegistry::forKey)) {
        val keep = if (old != null && next != null) {
            section?.reconcile(old, next, edits, keys.toSet(), useLatest)
        } else {
            null
        }
        if (keep == null && !useLatest) return null
        retained += keep.orEmpty()
    }
    return edits.retain(retained)
}

internal fun <R : Any> VaultListSection<R>.revision(
    before: DSecret,
    after: DSecret,
): ListRevision<R>? {
    fun rows(item: DSecret): Map<String, R>? {
        val ids = ids(item)
        if (!ids.hasUniqueIds()) return null
        return ids.map { storedRowKey(id, it) }.zip(read(item)).toMap()
    }
    val old = rows(before)
    val current = rows(after)
    return if (old != null && current != null) ListRevision(this, old, current) else null
}

internal class ListRevision<R : Any>(
    private val section: VaultListSection<R>,
    private val oldRows: Map<String, R>,
    private val newRows: Map<String, R>,
) {
    private val original = oldRows.keys.toList()
    private val current = newRows.keys.toList()

    fun rebase(
        edits: DraftEdits,
        keys: Set<String>,
        useLatest: Boolean,
    ): Set<String>? {
        val listKey = "${section.id}.keys"
        val order = edits.order(listKey) ?: original
        val structuralChange = order != original && order != current
        val keepOrder = structuralChange && current == original && canKeepOrder(order)
        if (structuralChange && !keepOrder && !useLatest) return null
        val local = order.toSet()
        val kept = if (keepOrder) local else newRows.keys
        val retained = members(edits, keys, local, kept, useLatest)
        if (keepOrder) retained?.add(listKey)
        return retained
    }

    private fun members(
        edits: DraftEdits,
        keys: Set<String>,
        local: Set<String>,
        kept: Set<String>,
        useLatest: Boolean,
    ): MutableSet<String>? {
        val retained = mutableSetOf<String>()
        for (key in keys) {
            val row = key.substringBeforeLast('.')
            if (row !in local) continue
            if (row in kept && oldRows[row] == newRows[row]) {
                retained += key
            } else if (!useLatest && !converged(row, key, edits)) {
                return null
            }
        }
        return retained
    }

    private fun converged(
        row: String,
        key: String,
        edits: DraftEdits,
    ): Boolean {
        val value = newRows[row] ?: return false
        return section.members.any { it.name == key.substringAfterLast('.') && it.matches(value, edits, key) }
    }

    private fun canKeepOrder(order: List<String>): Boolean {
        // Proposed autofill rows have no durable ID and are seeded separately.
        if (order.any { it !in oldRows && !section.isAdded(it) }) return false
        return original.all { key ->
            val old = oldRows.getValue(key)
            val new = newRows.getValue(key)
            if (key !in order) old == new else section.sameShape(old, new)
        }
    }
}
