package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.presentation.editor.editGroup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import org.jetbrains.compose.resources.StringResource

internal class DraftCodec<T>(
    val encode: (T) -> String,
    val decode: (String) -> T,
) {
    companion object {
        val text = DraftCodec<String>({ it }, { it })
        val flag = DraftCodec<Boolean>(Boolean::toString, String::toBooleanStrict)
    }
}

/** One logical field can own a single control or several inseparable controls. */
internal class FieldSpec<D, T>(
    val id: String,
    val label: StringResource,
    val read: (D) -> T,
    private val codec: DraftCodec<T>?,
    val rules: List<FieldRule<T>> = emptyList(),
    val controlId: String = id,
    private val set: D.(T) -> D,
) {
    val group = editGroup(id, read, set)

    fun save(input: D): String? = codec?.encode?.invoke(read(input))

    fun restore(
        input: D,
        text: String?,
    ): D = if (text == null || codec == null) input else input.set(codec.decode(text))

    fun bind(
        vararg changes: Flow<*>,
        capture: () -> T,
        apply: (T) -> Unit,
    ) = FieldBinding(this, changes.toList(), { input ->
        val value = capture()
        if (value == read(input)) input else input.set(value)
    }, { apply(read(it)) })

    fun bind(flow: MutableStateFlow<T>) = bind(flow, capture = { flow.value }, apply = { flow.value = it })
}

private fun <D> FieldSpec<D, String>.bind(handle: TextFieldHandle) =
    bind(handle.sink, capture = { handle.sink.value.text }) {
        if (handle.sink.value.text != it) handle.setText(it)
    }

internal class FieldBinding<D>(
    val field: FieldSpec<D, *>,
    val changes: List<Flow<*>>,
    val capture: (D) -> D,
    val apply: (D) -> Unit,
)

/** Bind each scalar once. Page renderers use these handles even after the page is rebuilt. */
internal class FieldBindings<D>(
    scope: RememberStateFlowScope,
    initial: D,
    text: List<FieldSpec<D, String>>,
    vararg other: FieldBinding<D>,
) {
    private val handles = text.associateWith { scope.textFieldHandle(it.id, it.read(initial)) }
    private val entries = handles.map { (spec, handle) -> spec.bind(handle) } + other

    operator fun get(field: FieldSpec<D, String>) = handles.getValue(field)

    val fields = entries.map { it.field }
    val groups = fields.map { it.group }
    val controlIds = fields.filter { it.id != it.controlId }.associate { it.id to it.controlId }
    val changes = combine(entries.flatMap { it.changes }) { Unit }

    fun capture(seed: D): D = entries.fold(seed) { input, entry -> entry.capture(input) }

    fun apply(input: D) = entries.forEach { it.apply(input) }

    suspend fun labels(scope: TranslatorScope) = fields.associate { it.id to scope.translate(it.label) }
}

internal fun <D> List<FieldSpec<D, *>>.saveFields(
    input: D,
    edited: Set<String>,
): Map<String, String> = buildMap {
    for (field in this@saveFields) {
        if (field.id in edited) field.save(input)?.let { put(field.id, it) }
    }
}

internal fun <D> List<FieldSpec<D, *>>.restoreFields(
    input: D,
    values: Map<String, String?>,
): D = fold(input) { current, field -> field.restore(current, values[field.id]) }
