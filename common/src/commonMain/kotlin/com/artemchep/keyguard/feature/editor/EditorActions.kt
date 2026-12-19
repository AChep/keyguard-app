package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.presentation.editor.EditorAction
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal inline fun buildEditorActions(block: MutableList<EditorAction>.() -> Unit) = buildList(block).toImmutableList()

internal inline fun MutableList<EditorAction>.section(block: MutableList<EditorAction>.() -> Unit) {
    val first = size
    block()
    if (first > 0 && size > first) this[first] = this[first].copy(startsSection = true)
}

/** Keep the feature's action IDs stable when building a menu for a repeatable list. */
internal fun <A, R> RowActions<A>.buildAddRowActions(
    types: Flow<List<RowType>>,
    actionPrefix: String,
    item: suspend (ImmutableList<EditorAction>) -> R,
): Flow<List<R>> = types.map { options ->
    if (options.isEmpty()) return@map emptyList()
    val actions = options.map { option ->
        EditorAction(
            id = "$actionPrefix.${option.type}",
            title = option.name,
            onClick = { add(option.type, null) },
        )
    }.toImmutableList()
    listOf(item(actions))
}
