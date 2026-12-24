package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

internal suspend fun <D> RememberStateFlowScope.textItem(
    controls: FieldBindings<D>,
    field: FieldSpec<D, String>,
    hint: String? = null,
    autocompleteOptions: ImmutableList<String> = persistentListOf(),
    singleLine: Boolean = false,
    purpose: EditorTextPurpose = EditorTextPurpose.Text,
): EditorItem.Text {
    val handle = controls[field]
    val label = translate(field.label)
    val flow = handle.fieldStateIn(screenScope) { cell ->
        val failures = field.rules.filter { it.invalid(cell.text) }
        val error = failures.firstOrNull { it.severity == ValidationIssue.Severity.Error }
        val warning = failures.firstOrNull { it.severity == ValidationIssue.Severity.Warning }
        val model = cell.model(
            hint = hint,
            error = error?.let { translate(it.message) },
            vl = warning?.let { TextFieldModel.Vl(TextFieldModel.Vl.Type.WARNING, translate(it.message)) },
            autocompleteOptions = autocompleteOptions,
        )
        EditorItem.Text.State(
            value = model,
            label = label,
            singleLine = singleLine,
            purpose = purpose,
        )
    }
    return EditorItem.Text(id = field.controlId, state = flow)
}

internal suspend fun <D> RememberStateFlowScope.titleItem(
    controls: FieldBindings<D>,
    field: FieldSpec<D, String>,
    hint: String,
): EditorItem.Title {
    val handle = controls[field]
    val state = handle.fieldStateIn(screenScope) { cell ->
        cell.model(hint = hint, error = field.validationError(this, cell.text))
    }
    return EditorItem.Title(field.controlId, state)
}

internal suspend fun RememberStateFlowScope.noteItem(
    handle: TextFieldHandle,
    markdown: Boolean,
    id: String = handle.id,
): EditorItem.Note {
    val hint = translate(Res.string.additem_note_placeholder)
    val state = handle.fieldStateIn(screenScope) { it.model(hint = hint) }
    return EditorItem.Note(id = id, state = state, markdown = markdown)
}
