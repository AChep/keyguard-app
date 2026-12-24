package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/** Typing can continue within a revision. A programmatic refresh retires the old control. */
internal fun TextFieldHandle.editAt(revision: Int): (String) -> Unit = { text ->
    sink.update { cell ->
        if (cell.revision == revision) cell.copy(text = text) else cell
    }
}

/** Bind text, revision and the edit callback to the same emission, including the first render. */
internal class EditorTextField(
    private val handle: TextFieldHandle,
    private val cell: TextCell,
) {
    val text get() = cell.text

    fun model(
        hint: String? = null,
        error: String? = null,
        vl: TextFieldModel.Vl? = null,
        autocompleteOptions: ImmutableList<String> = persistentListOf(),
    ) = TextFieldModel(
        id = handle.id,
        text = cell.text,
        textRevision = cell.revision,
        hint = hint,
        error = error,
        vl = vl,
        autocompleteOptions = autocompleteOptions,
        onChange = handle.editAt(cell.revision),
        onSetText = handle::setText,
    )
}

/**
 * The UI reads StateFlow.value before collection starts. A placeholder at the same
 * revision as the saved text would make the first update look like a typing echo.
 */
internal suspend fun <T> TextFieldHandle.fieldStateIn(
    scope: CoroutineScope,
    toState: suspend (EditorTextField) -> T,
): StateFlow<T> {
    suspend fun state(cell: TextCell) = toState(EditorTextField(this, cell))
    return sink.map(::state).persistingStateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(),
        initialValue = state(sink.value),
    )
}

/** Start with no metadata so even a delayed lookup cannot block text updates. */
internal suspend fun <M, T> TextFieldHandle.fieldStateIn(
    scope: CoroutineScope,
    metadata: Flow<M?>,
    started: SharingStarted = SharingStarted.WhileSubscribed(),
    toState: suspend (EditorTextField, M?) -> T,
): StateFlow<T> {
    suspend fun state(
        cell: TextCell,
        data: M?,
    ) = toState(EditorTextField(this, cell), data)
    return combine(sink, metadata.onStart { emit(null) }, ::state).persistingStateIn(
        scope = scope,
        started = started,
        initialValue = state(sink.value, null),
    )
}
