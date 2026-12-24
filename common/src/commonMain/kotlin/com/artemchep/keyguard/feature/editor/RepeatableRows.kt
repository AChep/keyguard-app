package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.util.newChildScope
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.editor.ui.confirmRowRemoval
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.platform.LeSerializable
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorActionIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlin.uuid.Uuid

/** Display state may lag behind a keystroke. Read the persisted controls directly at submission. */
class BoundRow<T, A>(
    val item: T,
    val read: () -> A?,
)

internal class RepeatableRows<R, A>(
    val items: Flow<List<R>>,
    val ready: Flow<Boolean>,
    /** Null while a newly added row is still being initialized. Never submit a partial list. */
    val capture: () -> List<A>?,
)

interface RowFactory<T, A> {
    val type: String
    suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: A?,
    ): BoundRow<T, A>
    fun RememberStateFlowScope.release(key: String)
}

internal data class RowType(
    val type: String,
    val name: String,
)

@kotlinx.serialization.Serializable
internal data class RowDescriptor(
    val key: String,
    val type: String,
) : LeSerializable

internal interface RowActions<A> {
    fun add(
        type: String,
        arg: A?,
    )
}

private class RowScope(
    parent: RememberStateFlowScope,
    override val screenScope: CoroutineScope = parent.screenScope.newChildScope(::Job),
) : RememberStateFlowScope by parent {
    override val coroutineContext get() = screenScope.coroutineContext
}

private class RowEntry<T, A>(
    val owner: RowScope,
    val row: BoundRow<T, A>,
)

private fun RememberStateFlowScope.rowKeys(
    scope: String,
    initialKeys: List<RowDescriptor>,
    ids: List<String?>,
    baselineSize: Int,
    identified: Boolean,
): MutableStateFlow<List<RowDescriptor>> {
    val draftRows = if (this is DraftFieldScope) {
        // A proposed addition (e.g. an autofill URI) is visible on open, but
        // belongs only to the draft until the user saves it.
        DraftRows(scope, initialKeys.take(baselineSize), ids.take(baselineSize)).also(::registerRows)
    } else {
        null
    }
    val keys = mutablePersistedFlow("$scope.keys") { initialKeys }
    if (identified && baselineSize == initialKeys.size) draftRows?.bindOrder(keys)
    return keys
}

/**
 * Reordering moves the existing entry, including any in-flight validation work.
 */
internal suspend fun <A, T, R> RememberStateFlowScope.repeatableRows(
    scope: String,
    actionPrefix: String,
    initial: List<A>,
    initialType: (A) -> String,
    elementId: (A) -> String? = { null },
    baselineSize: Int = initial.size,
    keyByElementId: Boolean = false,
    factories: List<RowFactory<T, A>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    decorate: (T, List<EditorAction>) -> R,
    afterList: suspend MutableList<R>.() -> Unit,
    extra: suspend RowActions<A>.() -> Flow<List<R>> = { flowOf(emptyList()) },
): RepeatableRows<R, A> {
    val kinds = factories.associateBy { it.type }
    val ids = initial.map(elementId)
    val identified = keyByElementId && ids.take(baselineSize).hasUniqueIds()
    // Autofill can seed URI rows before the first edit. They have no stored
    // counterpart when the draft is reopened from an empty create screen.
    val newItem = this is DraftFieldScope && this.newItem
    val initialKeys = initial.mapIndexed { index, arg ->
        val key = when {
            newItem -> "$scope.items.prefill.$index"
            identified && index < baselineSize -> storedRowKey(scope, requireNotNull(ids[index]))
            else -> "$scope.initial.$index"
        }
        RowDescriptor(key, initialType(arg))
    }
    val keys = rowKeys(scope, initialKeys, ids, if (newItem) 0 else baselineSize, identified)
    val arguments = MutableStateFlow(initialKeys.zip(initial).toMap())
    val entries = mutableMapOf<RowDescriptor, RowEntry<T, A>>()
    val readers = MutableStateFlow<Map<RowDescriptor, () -> A?>>(emptyMap())
    val actions = object : RowActions<A> {
        override fun add(
            type: String,
            arg: A?,
        ) {
            val key = RowDescriptor("$scope.items." + Uuid.random().toString(), type)
            if (arg != null) arguments.update { it + (key to arg) }
            keys.update { it + key }
        }
    }

    fun move(
        key: RowDescriptor,
        delta: Int,
    ) = keys.update { it.moving(key, delta) }

    val items = keys.map { current ->
        val removed = entries.keys - current.toSet()
        for (key in removed) {
            entries.remove(key)?.owner?.screenScope?.cancel()
            with(kinds.getValue(key.type)) { release(key.key) }
            arguments.update { it - key }
        }
        val rows = current.mapIndexed { index, key ->
            val entry = entries.getOrPut(key) {
                val owner = RowScope(this)
                val row = with(kinds.getValue(key.type)) { owner.bind(key.key, arguments.value[key]) }
                RowEntry(owner, row)
            }
            val options = rowOptions(
                prefix = actionPrefix + ".entry." + key.key,
                index = index,
                lastIndex = current.lastIndex,
                move = { move(key, it) },
                confirmationRouteFactory = confirmationRouteFactory,
                remove = { keys.update { it - key } },
            )
            decorate(entry.row.item, options)
        }
        readers.value = entries.mapValues { it.value.row.read }
        rows
    }
    val rendered = combine(items, extra(actions)) { rows, controls ->
        (rows + controls).toMutableList().apply { afterList() }
    }.shareIn(screenScope, SharingStarted.Eagerly, replay = 1)
    val ready = combine(keys, readers) { current, snapshot -> current.all { it in snapshot } }
        .distinctUntilChanged()
    return RepeatableRows(rendered, ready) {
        val snapshot = readers.value
        keys.value.mapNotNull { key ->
            val read = snapshot[key] ?: return@RepeatableRows null
            read()
        }
    }
}

internal fun <T> List<T>.moving(
    key: T,
    delta: Int,
): List<T> {
    val index = indexOf(key)
    val to = index + delta
    if (index < 0 || to !in indices) return this
    return toMutableList().apply { add(to, removeAt(index)) }
}

private suspend fun RememberStateFlowScope.rowOptions(
    prefix: String,
    index: Int,
    lastIndex: Int,
    move: (Int) -> Unit,
    confirmationRouteFactory: ConfirmationRouteFactory,
    remove: () -> Unit,
) = buildList {
    if (index > 0) {
        add(
            EditorAction(
                id = "$prefix.moveUp",
                icon = EditorActionIcon.MoveUp,
                title = translate(Res.string.list_move_up),
                onClick = { move(-1) },
            ),
        )
    }
    if (index < lastIndex) {
        add(
            EditorAction(
                id = "$prefix.moveDown",
                icon = EditorActionIcon.MoveDown,
                title = translate(Res.string.list_move_down),
                onClick = { move(1) },
            ),
        )
    }
    add(
        EditorAction(
            id = "$prefix.remove",
            icon = EditorActionIcon.Remove,
            title = translate(Res.string.list_remove),
            danger = true,
            onClick = confirmRowRemoval(confirmationRouteFactory, remove),
        ),
    )
}
