package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.BoundRow
import com.artemchep.keyguard.feature.editor.RowFactory
import com.artemchep.keyguard.feature.editor.buildEditorActions
import com.artemchep.keyguard.feature.editor.editAt
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorActionIcon
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

abstract class CustomFieldRowFactory : RowFactory<EditorItem.CustomField, DSecret.Field> {
    protected fun TextFieldHandle.models(hint: String) = sink.map { cell ->
        TextFieldModel(
            id = id,
            text = cell.text,
            textRevision = cell.revision,
            hint = hint,
            onChange = editAt(cell.revision),
            onSetText = this::setText,
        )
    }

    protected fun fieldItem(
        key: String,
        flow: StateFlow<EditorItem.CustomField.State>,
        read: () -> DSecret.Field?,
    ) = BoundRow(EditorItem.CustomField(id = key, state = flow), read)
}

class TextCustomFieldRowFactory(private val defaultConcealed: Boolean = false) : CustomFieldRowFactory() {
    override val type: String = if (defaultConcealed) {
        "field.text_concealed"
    } else {
        "field.text"
    }

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.label")
        clearPersistedFlow("$key.text")
        clearPersistedFlow("$key.conceal")
    }

    override suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: DSecret.Field?,
    ): BoundRow<EditorItem.CustomField, DSecret.Field> {
        val labelHandle = textFieldHandle(
            key = "$key.label",
            initial = initial?.name.orEmpty(),
        )
        val textHandle = textFieldHandle(
            key = "$key.text",
            initial = initial?.value.orEmpty(),
        )
        val concealSink = mutablePersistedFlow("$key.conceal") {
            initial?.let { it.type == DSecret.Field.Type.Hidden }
                ?: defaultConcealed
        }

        val stateFlow = combine(
            labelHandle.models(translate(Res.string.field_label)),
            textHandle.models(translate(Res.string.field_value)),
            concealSink,
        ) { labelField, textField, hidden ->
            EditorItem.CustomField.State.Text(
                label = labelField,
                text = textField,
                hidden = hidden,
                options = concealActions(hidden, concealSink),
            )
        }
            .stateIn(screenScope)
        return fieldItem(key, stateFlow) {
            DSecret.Field(
                name = labelHandle.sink.value.text,
                value = textHandle.sink.value.text,
                type = if (concealSink.value) DSecret.Field.Type.Hidden else DSecret.Field.Type.Text,
                elementId = initial?.elementId ?: ElementId.Empty,
            )
        }
    }

    private suspend fun RememberStateFlowScope.concealActions(
        hidden: Boolean,
        sink: MutableStateFlow<Boolean>,
    ) = buildEditorActions {
        this += EditorAction(
            id = "addItem.field.concealValue",
            icon = EditorActionIcon.Visibility,
            selected = hidden,
            indicator = EditorAction.Indicator.Checkbox,
            title = translate(Res.string.conceal_value),
            onClick = { sink.value = !hidden },
        )
    }
}

class BooleanCustomFieldRowFactory : CustomFieldRowFactory() {
    override val type: String = "field.boolean"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.label")
        clearPersistedFlow("$key.check")
    }

    override suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: DSecret.Field?,
    ): BoundRow<EditorItem.CustomField, DSecret.Field> {
        val labelHandle = textFieldHandle(
            key = "$key.label",
            initial = initial?.name.orEmpty(),
        )
        val labelFlow = labelHandle.models(translate(Res.string.field_label))

        val checkedSink = mutablePersistedFlow("$key.check") {
            initial?.value.toBoolean()
        }

        val stateFlow = combine(
            labelFlow,
            checkedSink,
        ) { label, checked ->
            EditorItem.CustomField.State.Switch(
                label = label,
                checked = checked,
                onCheckedChange = checkedSink::value::set,
            )
        }
            .stateIn(screenScope)
        return fieldItem(key, stateFlow) {
            DSecret.Field(
                name = labelHandle.sink.value.text,
                value = checkedSink.value.toString(),
                type = DSecret.Field.Type.Boolean,
                elementId = initial?.elementId ?: ElementId.Empty,
            )
        }
    }
}

class LinkedCustomFieldRowFactory(private val itemType: DSecret.Type) : CustomFieldRowFactory() {
    override val type: String = "field.linked_id"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.label")
        clearPersistedFlow("$key.linked_id")
    }

    override suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: DSecret.Field?,
    ): BoundRow<EditorItem.CustomField, DSecret.Field> {
        val labelHandle = textFieldHandle(
            key = "$key.label",
            initial = initial?.name.orEmpty(),
        )
        val labelFlow = labelHandle.models(translate(Res.string.field_label))

        val valueSink = mutablePersistedFlow("$key.linked_id") {
            initial?.linkedId
        }
        fun resolve(id: DSecret.Field.LinkedId?) = id?.takeIf { it.type == itemType }
            ?: DSecret.Field.LinkedId.entries.firstOrNull { it.type == itemType }
        val valueFlow = valueSink.map { resolve(it) }
        val choices = DSecret.Field.LinkedId.entries
            .filter { it.type == itemType }
            .map { id ->
                EditorAction(
                    id = id.name,
                    title = translate(id.titleH()),
                    indicator = EditorAction.Indicator.Radio,
                    onClick = { valueSink.value = id },
                )
            }
        val stateFlow = combine(labelFlow, valueFlow) { label, linkedId ->
            EditorItem.CustomField.State.LinkedId(
                label = label,
                value = linkedId,
                actions = choices.map { it.copy(selected = it.id == linkedId?.name) }.toImmutableList(),
            )
        }
            .stateIn(screenScope)
        return fieldItem(key, stateFlow) {
            DSecret.Field(
                name = labelHandle.sink.value.text,
                linkedId = resolve(valueSink.value) ?: return@fieldItem null,
                type = DSecret.Field.Type.Linked,
                elementId = initial?.elementId ?: ElementId.Empty,
            )
        }
    }
}
