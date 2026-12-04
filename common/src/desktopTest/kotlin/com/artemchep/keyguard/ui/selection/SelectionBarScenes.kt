package com.artemchep.keyguard.ui.selection

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import com.artemchep.keyguard.ui.DefaultSelection
import com.artemchep.keyguard.ui.Selection
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

// Shared scenes for the selection bar tests.

internal const val BUTTON_TEXT = "Selected items"

internal class FakeSelection(
    initial: List<SelectionItem>,
) {
    var items by mutableStateOf(initial.toImmutableList())
    val deselected = mutableListOf<String>()

    /** If `false`, the selection lags behind and keeps the deselected items. */
    var applyDeselect = true

    fun onDeselect(key: String) {
        deselected += key
        if (!applyDeselect) return
        items = items
            .filter { it.key != key }
            .toImmutableList()
    }
}

/**
 * Like a producer: there is no selection once nothing is
 * selected, and the bar animates out with the last one.
 */
internal fun withProducerLikeSelection(
    test: ImageComposeScene.(setSelected: (List<SelectionItem>) -> Unit) -> Unit,
) {
    var selected by mutableStateOf(listOf(item("a", "Alpha")))
    withScene(
        content = {
            val items = selected
            val selection = if (items.isNotEmpty()) {
                Selection(
                    count = items.size,
                    actions = persistentListOf(),
                    items = { items.toImmutableList() },
                    onDeselect = { key ->
                        selected = selected.filter { it.key != key }
                    },
                )
            } else {
                null
            }
            DefaultSelection(
                state = selection,
            )
        },
    ) {
        test { selected = it }
    }
}

internal fun withSelectionBar(
    fake: FakeSelection,
    hasItems: Boolean = true,
    test: ImageComposeScene.() -> Unit,
) = withScene(
    content = {
        // A producer emits a new builder with each selection.
        val items = fake.items
        val itemsBuilder = remember(items) {
            { items }
        }
        SelectionBar(
            title = {
                Text(BUTTON_TEXT)
            },
            onClear = {},
            items = itemsBuilder.takeIf { hasItems },
            onDeselect = fake::onDeselect,
        )
    },
    test = test,
)

internal fun item(
    key: String,
    title: String,
) = SelectionItem(
    key = key,
    title = title,
)

