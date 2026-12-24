package com.artemchep.keyguard.ui.selection

import com.artemchep.keyguard.feature.attachments.SelectableItemState
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The selection state of a row. It is computed from the current selection
 * on each read, so a row holds no coroutine and is never out of date.
 */
fun SelectionHandle.selectableState(itemId: String?): StateFlow<SelectableItemState> = SelectableItemStateFlow(
    selectionHandle = this,
    itemId = itemId,
)

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class SelectableItemStateFlow(
    private val selectionHandle: SelectionHandle,
    private val itemId: String?,
) : StateFlow<SelectableItemState> {
    // One instance, so that the equal states of a row compare as equal.
    private val toggle: () -> Unit = {
        selectionHandle.toggleSelection(itemId.orEmpty())
    }

    override val value: SelectableItemState
        get() = createState(selectionHandle.idsFlow.value)

    override val replayCache: List<SelectableItemState>
        get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<SelectableItemState>): Nothing {
        selectionHandle.idsFlow
            .map(::createState)
            .distinctUntilChanged()
            .collect(collector)
        awaitCancellation()
    }

    private fun createState(selectedIds: Set<String>): SelectableItemState {
        val selecting = selectedIds.isNotEmpty()
        return SelectableItemState(
            selecting = selecting,
            selected = itemId in selectedIds,
            onClick = toggle.takeIf { selecting },
            onLongClick = toggle.takeUnless { selecting },
        )
    }
}
