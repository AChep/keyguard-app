package com.artemchep.keyguard.ui.selection

import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update

interface SelectionHandle {
    val idsFlow: StateFlow<Set<String>>

    fun clearSelection()

    fun toggleSelection(itemId: String)

    fun setSelection(ids: Set<String>)

    /**
     * Atomically replaces the selection with the result of [transform]
     * applied to the current one. Cleanup runs on a background thread,
     * so a read followed by [setSelection] could undo a user's change.
     */
    fun updateSelection(transform: (Set<String>) -> Set<String>)
}

fun RememberStateFlowScope.selectionHandle(
    key: String,
): SelectionHandle {
    val itemIdsSink = mutablePersistedFlow(key) {
        setOf<String>()
    }

    // Intercept the back button while the
    // selection set is not empty.
    interceptBackPress(
        interceptorFlow = itemIdsSink
            .map { it.isNotEmpty() }
            .map { enabled ->
                 if (enabled) {
                     // lambda
                     {
                         // Reset the selection on back
                         // button press.
                         itemIdsSink.value = emptySet()
                     }
                 } else {
                     null
                 }
            },
    )

    return object : SelectionHandle {
        override val idsFlow: StateFlow<Set<String>> get() = itemIdsSink

        override fun clearSelection() {
            itemIdsSink.value = emptySet()
        }

        override fun toggleSelection(itemId: String) {
            itemIdsSink.update { oldItemIds ->
                if (itemId in oldItemIds) {
                    oldItemIds - itemId
                } else {
                    oldItemIds + itemId
                }
            }
        }

        override fun setSelection(ids: Set<String>) {
            itemIdsSink.value = ids
        }

        override fun updateSelection(transform: (Set<String>) -> Set<String>) {
            itemIdsSink.update(transform)
        }
    }
}

/**
 * Removes the item from the selection. Unlike a toggle,
 * a repeated call does not select it again.
 */
fun SelectionHandle.deselect(itemId: String) = deselect(setOf(itemId))

/**
 * Removes the items from the selection, and keeps every
 * other item, even one selected a moment ago.
 */
fun SelectionHandle.deselect(itemIds: Set<String>) {
    if (itemIds.isEmpty()) {
        return
    }
    // A state flow drops an unchanged selection.
    updateSelection { ids -> ids - itemIds }
}

/**
 * Automatically de-selects items that do not exist
 * in the [itemsFlow]. Pass the raw list of items, otherwise
 * filtering the list would de-select the hidden items.
 */
fun <T> SelectionHandle.removeMissingSelection(
    scope: CoroutineScope,
    itemsFlow: Flow<List<T>>,
    getId: (T) -> String?,
): Job = combine(
    itemsFlow,
    idsFlow,
) { items, selectedIds ->
    if (selectedIds.isEmpty()) {
        return@combine emptySet()
    }

    val existingIds = items.mapNotNullTo(HashSet(items.size), getId)
    missingSelection(
        selectedIds = selectedIds,
        existingIds = existingIds,
    )
}
    // Only the ids found missing are removed, so neither a user's
    // de-selection nor a newer selection is overwritten.
    .onEach { missingIds -> deselect(missingIds) }
    .launchIn(scope)

/**
 * Returns the selected ids that do not exist.
 */
internal fun missingSelection(
    selectedIds: Set<String>,
    existingIds: Set<String>,
): Set<String> = selectedIds
    .filterTo(LinkedHashSet()) { it !in existingIds }
