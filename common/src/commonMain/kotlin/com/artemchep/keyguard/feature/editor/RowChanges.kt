package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorChange.Kind
import kotlinx.coroutines.flow.MutableStateFlow

internal fun List<String?>.hasUniqueIds() = none { it.isNullOrEmpty() } && distinct().size == size

// Encode the opaque ID as a single key segment. A restored descriptor still binds to
// the original element when the list opens in a different order.
internal fun storedRowKey(
    scope: String,
    id: String,
) = "$scope.initial.id." + id.encodeToByteArray().toHexString()

/** Compare the order of survivors. Removing a row or appending new rows preserves it. */
internal fun rowChanges(
    id: String,
    before: List<String>,
    after: List<String>,
    change: (String, Kind) -> EditorChange,
): List<EditorChange> = buildList {
    val original = before.toSet()
    val current = after.toSet()
    for (key in before) if (key !in current) add(change(key, Kind.Removed))
    for (key in after) if (key !in original) add(change(key, Kind.Added))
    val kept = before.filter { it in current }
    if (after.filter { it in original } != kept) add(EditorChange(id, Kind.Reordered))
}

/** The original association survives moves, removals and duplicate display values. */
internal class DraftRows(
    private val id: String,
    initial: List<RowDescriptor>,
    elementIds: List<String?>,
) {
    val listKey = "$id.keys"
    var initial = initial
        private set
    private var before = initial.map { it.key }
    private var order: MutableStateFlow<List<RowDescriptor>>? = null
    private val original = before.toSet()
    private val stored = before.zip(elementIds).toMap().let { bindings ->
        val counts = elementIds.groupingBy { it }.eachCount()
        bindings.filterValues { !it.isNullOrEmpty() && counts[it] == 1 }
    }

    fun bindOrder(keys: MutableStateFlow<List<RowDescriptor>>) {
        order = keys
    }

    /** Prepare every list before mutating any. Only move the existing, uniquely identified rows. */
    fun prepareReorder(ids: List<String>): (() -> Unit)? {
        val keys = order
        val byId = initial.associateBy { stored[it.key] }
        val sameRows = ids.size == initial.size && ids.hasUniqueIds() && ids.all { it in byId }
        if (keys == null || keys.value != initial || !sameRows) return null
        val next = ids.map { byId.getValue(it) }
        return {
            initial = next
            before = next.map { it.key }
            keys.value = next
        }
    }

    fun changes(
        edits: DraftEdits,
        remaining: MutableSet<String>,
    ): List<EditorChange> = buildList {
        val after = if (remaining.remove(listKey)) {
            requireNotNull(edits.order(listKey))
        } else {
            before
        }
        if (after != before) {
            addAll(
                rowChanges(id, before, after) { key, kind ->
                    EditorChange(id, kind, rowKey = key, elementId = stored[key])
                },
            )
        }
        val kept = if (before === after) original else original.intersect(after.toSet())
        // New and removed rows are reported once, including while a removed row's
        // subscriptions are still being cancelled. Only surviving rows have edits.
        val iterator = remaining.iterator()
        while (iterator.hasNext()) {
            val field = iterator.next()
            if (!field.startsWith("$id.")) continue
            val key = field.substringBeforeLast('.')
            iterator.remove()
            if (key in kept) {
                add(EditorChange(id, rowKey = key, member = field.substringAfterLast('.'), elementId = stored[key]))
            }
        }
    }
}
