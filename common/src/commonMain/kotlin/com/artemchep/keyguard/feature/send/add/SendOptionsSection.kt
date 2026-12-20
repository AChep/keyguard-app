package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.editor.buildEditorActions
import com.artemchep.keyguard.feature.editor.dateTimeItem
import com.artemchep.keyguard.feature.editor.fieldStateIn
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.noteItem
import com.artemchep.keyguard.feature.editor.section
import com.artemchep.keyguard.feature.editor.switchItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorDecoration
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import com.artemchep.keyguard.presentation.editor.ValidationResult
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.format
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private const val OPTION_STOP_TIMEOUT_MS = 1_000L

internal suspend fun RememberStateFlowScope.produceOptionsSection(
    form: SendForm,
    args: SendAddRoute.Args,
    markdown: Boolean,
    dateFormatter: DateFormatter,
    premiumFlow: Flow<Boolean>,
    validation: Flow<ValidationResult>,
): Flow<List<EditorItem>> {
    val limit = limitItem(form, validation)
    val accessItem = accessItem(form, premiumFlow)
    val password = EditorItem.Password(
        id = SendFields.passwordId,
        label = if (args.initialValue?.hasPassword == true) translate(Res.string.new_password) else null,
        state = optionState(form.password, validation) { it },
    )
    val emails = emailsItem(form, validation)
    val deletion = durationItem(form.deletion, EditorDecoration.Deletion)
    val expiration = durationItem(form.expiration, EditorDecoration.Expiration)
    val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    val deletionDate = dateTimeItem(
        SendFields.deletion.id,
        form.deletion.date,
        dateFormatter,
        selectableDates = today..today.plus(MAX_DELETION_DAYS, DateTimeUnit.DAY),
    )
    val expirationDate = dateTimeItem(SendFields.expiration.id, form.expiration.date, dateFormatter)
    val hideEmail = switchItem(SendFields.hideEmail, form.hideEmail)
    val note = noteItem(form.note, markdown)

    return combine(
        form.deletion.duration.map { it == null }.distinctUntilChanged(),
        form.expiration.duration.map { it == null }.distinctUntilChanged(),
        accessItem.state.map { it.data as? DSend.AuthType }.distinctUntilChanged(),
    ) { customDeletion, customExpiration, access ->
        listOfNotNull(
            EditorItem.Section("options.section.1"),
            limit,
            EditorItem.Section("options.section.2"),
            accessItem,
            password.takeIf { access == DSend.AuthType.Password },
            emails.takeIf { access == DSend.AuthType.Email },
            deletion,
            deletionDate.takeIf { customDeletion },
            expiration,
            expirationDate.takeIf { customExpiration },
            EditorItem.Section("options.section.3"),
            hideEmail,
            EditorItem.Section("options.section.4"),
            note,
        )
    }
}

private suspend fun RememberStateFlowScope.limitItem(
    form: SendForm,
    validation: Flow<ValidationResult>,
): EditorItem.Text {
    val label = translate(SendFields.limit.label)
    val state = optionState(form.limit, validation) { value ->
        EditorItem.Text.State(label = label, purpose = EditorTextPurpose.Digits, value = value)
    }
    return EditorItem.Text(
        id = SendFields.limit.id,
        decoration = EditorDecoration.Visibility,
        note = translate(Res.string.addsend_max_access_count_note),
        state = state,
    )
}

private suspend fun RememberStateFlowScope.emailsItem(
    form: SendForm,
    validation: Flow<ValidationResult>,
): EditorItem.Text {
    val label = translate(Res.string.addsend_auth_emails_label)
    val hint = translate(Res.string.addsend_auth_emails_placeholder)
    val state = optionState(form.emails, validation, hint) { value ->
        EditorItem.Text.State(label = label, singleLine = true, purpose = EditorTextPurpose.Email, value = value)
    }
    return EditorItem.Text(
        id = SendFields.emailsId,
        note = translate(Res.string.addsend_auth_emails_note),
        state = state,
    )
}

private suspend fun RememberStateFlowScope.accessItem(
    form: SendForm,
    premiumFlow: Flow<Boolean>,
): EditorItem.Enum {
    val dropdowns = premiumFlow.map { premium ->
        buildEditorActions {
            for (type in DSend.AuthType.entries) {
                if (type == DSend.AuthType.Email && !premium) continue
                this += EditorAction(
                    id = "sendAdd.authType.${type.name}",
                    title = translate(type.titleH()),
                    onClick = { form.access.value = type.name },
                )
            }
        }
    }
    val state = combine(form.access, dropdowns) { name, dropdown ->
        val type = DSend.AuthType.entries.firstOrNull { it.name == name } ?: DSend.AuthType.None
        EditorItem.Enum.State(data = type, value = translate(type.titleH()), dropdown = dropdown)
    }.stateIn(screenScope)
    return EditorItem.Enum(id = SendFields.access.id, label = translate(SendFields.access.label), state = state)
}

private suspend fun <T> RememberStateFlowScope.optionState(
    handle: TextFieldHandle,
    validation: Flow<ValidationResult>,
    hint: String? = null,
    toState: (TextFieldModel) -> T,
): StateFlow<T> {
    val errors = validation.map { it.error(handle.id) }.distinctUntilChanged()
    return handle.fieldStateIn(
        scope = screenScope,
        metadata = errors,
        started = SharingStarted.WhileSubscribed(OPTION_STOP_TIMEOUT_MS),
    ) { field, error ->
        toState(field.model(hint = hint, error = error?.takeUnless { field.text.isEmpty() }))
    }
}

private suspend fun RememberStateFlowScope.durationItem(
    date: SendForm.DateFields,
    decoration: EditorDecoration,
): EditorItem.Enum {
    val expiration = decoration == EditorDecoration.Expiration
    val prefix = if (expiration) "sendAdd.expirationDate" else "sendAdd.deletionDate"
    val custom = translate(Res.string.deletion_date_custom)
    val options = listOf(1.hours, 1.days, 2.days, 3.days, 7.days, 30.days)
    val dropdown = buildEditorActions {
        section {
            for (duration in options) {
                this += EditorAction(
                    id = "$prefix.duration.${duration.inWholeSeconds}",
                    title = duration.format(context),
                    onClick = { date.duration.value = duration },
                )
            }
            if (expiration) {
                this += EditorAction(
                    id = "$prefix.infinite",
                    title = Duration.INFINITE.format(context),
                    onClick = { date.duration.value = Duration.INFINITE },
                )
            }
        }
        section {
            this += EditorAction(
                id = "$prefix.custom",
                title = custom,
                onClick = { date.duration.value = null },
            )
        }
    }
    val state = date.duration.map { duration ->
        EditorItem.Enum.State(
            data = duration,
            value = duration?.format(context) ?: custom,
            dropdown = dropdown,
        )
    }.stateIn(screenScope)
    return EditorItem.Enum(
        id = date.durationId,
        decoration = decoration,
        label = translate(date.field.label),
        state = state,
    )
}
