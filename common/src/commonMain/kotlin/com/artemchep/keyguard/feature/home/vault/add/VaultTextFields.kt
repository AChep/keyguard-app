package com.artemchep.keyguard.feature.home.vault.add

import arrow.core.partially1
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.produceItem
import com.artemchep.keyguard.feature.editor.textItem
import com.artemchep.keyguard.feature.home.vault.component.obscurePassword
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map

private fun VaultFieldSpec.purpose(): EditorTextPurpose = when (kind) {
    VaultFieldSpec.Kind.Code -> EditorTextPurpose.Code
    VaultFieldSpec.Kind.Digits -> EditorTextPurpose.Digits
    VaultFieldSpec.Kind.Email -> EditorTextPurpose.Email
    VaultFieldSpec.Kind.Phone -> EditorTextPurpose.Phone
    VaultFieldSpec.Kind.CardNumber -> EditorTextPurpose.CardNumber
    else -> EditorTextPurpose.Text
}

internal suspend fun RememberStateFlowScope.textItems(
    form: VaultForm,
    args: AddRoute.Args,
    field: VaultFieldSpec,
    hint: String? = null,
    options: ImmutableList<String> = persistentListOf(),
): List<EditorItem> {
    val prefix = field.id.substringBefore('.')
    val key = field.id.substringAfter('.')
    val handle = form.controls[field.input]
    val control = textItem(
        controls = form.controls,
        field = field.input,
        hint = hint,
        autocompleteOptions = options,
        singleLine = true,
        purpose = field.purpose(),
    )
    val suggestions = mergeSuggestionItem(
        prefix = prefix,
        key = key,
        args = args,
        getSuggestion = field.read,
        selectedFlow = handle.sink.map { it.text },
        concealed = false,
        onClick = handle::setText,
    )
    return listOfNotNull(control, suggestions)
}

internal suspend fun RememberStateFlowScope.dateItem(
    form: VaultForm,
    field: VaultFieldSpec,
    dateFormatter: DateFormatter,
) = EditorItem.Date.produceItem(
    handle = form.controls[field.input],
    label = translate(field.label),
    dateFormatter = dateFormatter,
)

internal suspend fun RememberStateFlowScope.mergeSuggestionItem(
    prefix: String,
    key: String,
    args: AddRoute.Args,
    getSuggestion: (DSecret) -> String?,
    selectedFlow: Flow<String>,
    concealed: Boolean = false,
    onClick: (String) -> Unit,
): EditorItem.Suggestion? {
    val finalKey = "$prefix.$key.suggestions"
    val suggestions = args.merge
        ?.ciphers
        ?.mapNotNull { cipher ->
            val suggestion = getSuggestion(cipher)
                // skip blank suggestions
                ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            suggestion to cipher
        }
        ?.groupBy { it.first }
        ?.takeIf { it.size > 1 }
        ?: return null

    val items = suggestions
        .map { (suggestion, secrets) ->
            val suggestionKey = "$finalKey.$suggestion"
            val text = if (concealed) {
                obscurePassword(suggestion)
            } else {
                suggestion
            }
            EditorItem.Suggestion.Item(
                key = suggestionKey,
                value = suggestion,
                text = text,
                source = secrets
                    .joinToString { it.second.name },
                onClick = onClick
                    .partially1(suggestion),
                selected = false,
            )
        }
        .toImmutableList()
    val flow = selectedFlow
        .map { selectedValue ->
            val i = items
                .map { item ->
                    val selected = selectedValue == item.value
                    item.copy(selected = selected)
                }
                .toImmutableList()
            EditorItem.Suggestion.State(
                items = i,
            )
        }
        .persistingStateIn(
            scope = screenScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = EditorItem.Suggestion.State(persistentListOf()),
        )
    return EditorItem.Suggestion(
        id = finalKey,
        state = flow,
    )
}
