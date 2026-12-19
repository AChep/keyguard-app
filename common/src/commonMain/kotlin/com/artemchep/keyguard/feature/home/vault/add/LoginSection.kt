package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.UsernameVariation2
import com.artemchep.keyguard.common.service.googleauthenticator.OtpMigrationService
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.editor.editAt
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

internal suspend fun RememberStateFlowScope.produceLoginSection(
    form: VaultForm,
    args: AddRoute.Args,
    profileFlow: Flow<DProfile?>,
    copyText: CopyText,
    getGravatarUrl: GetGravatarUrl,
    otpMigrationService: OtpMigrationService,
    confirmationRouteFactory: ConfirmationRouteFactory,
): List<EditorItem> {
    val username = form.controls[VaultScalars.username]
    val password = form.controls[VaultScalars.password]
    val totp = form.controls[VaultScalars.totp]

    val passwordState = password.sink.map { cell ->
        TextFieldModel(
            text = cell.text,
            textRevision = cell.revision,
            onChange = password.editAt(cell.revision),
            onSetText = password::setText,
        )
    }.persistingStateIn(screenScope, SharingStarted.WhileSubscribed(), TextFieldModel.empty)
    val totpState = totpState(totp, copyText, otpMigrationService, confirmationRouteFactory)
    return listOfNotNull(
        EditorItem.Username(id = username.id, state = usernameState(username, profileFlow, getGravatarUrl)),
        loginSuggestion(args, username) { it.login?.username },
        EditorItem.Password(id = password.id, state = passwordState),
        loginSuggestion(args, password, concealed = true) { it.login?.password },
        EditorItem.Totp(id = VaultScalars.totp.controlId, state = totpState),
        loginSuggestion(args, totp, concealed = true) { it.login?.totpRaw },
    )
}

private suspend fun RememberStateFlowScope.loginSuggestion(
    args: AddRoute.Args,
    handle: TextFieldHandle,
    concealed: Boolean = false,
    read: (DSecret) -> String?,
) = mergeSuggestionItem(
    prefix = "login",
    key = handle.id.substringAfter('.'),
    args = args,
    getSuggestion = read,
    selectedFlow = handle.sink.map { it.text },
    concealed = concealed,
    onClick = handle::setText,
)

private fun RememberStateFlowScope.usernameState(
    username: TextFieldHandle,
    profileFlow: Flow<DProfile?>,
    getGravatarUrl: GetGravatarUrl,
) = profileFlow.combine(username.sink) { profile, cell ->
    EditorItem.Username.State(
        value = TextFieldModel(
            text = cell.text,
            textRevision = cell.revision,
            autocompleteOptions = profile?.email?.let { persistentListOf(it) } ?: persistentListOf(),
            onChange = username.editAt(cell.revision),
            onSetText = username::setText,
        ),
        type = UsernameVariation2.of(getGravatarUrl, cell.text),
    )
}.persistingStateIn(
    scope = screenScope,
    started = SharingStarted.WhileSubscribed(),
    initialValue = EditorItem.Username.State(TextFieldModel.empty, UsernameVariation2.default),
)

@OptIn(FlowPreview::class)
private suspend fun RememberStateFlowScope.totpState(
    handle: TextFieldHandle,
    copyText: CopyText,
    otpMigrationService: OtpMigrationService,
    confirmationRouteFactory: ConfirmationRouteFactory,
): StateFlow<EditorItem.Totp.State> {
    val unsupported = translate(Res.string.item_totp_unsupported_text)
    val parsed = handle.sink.map { it.text }
        .debounce(80L)
        .map(TotpFieldParse::of)
        .onStart { emit(TotpFieldParse(raw = null)) }
    return combine(handle.sink, parsed) { cell, parse ->
        val value = TextFieldModel(
            text = cell.text,
            textRevision = cell.revision,
            error = unsupported.takeIf { parse.isUnsupported(cell.text) },
            onChange = handle.editAt(cell.revision),
            onSetText = handle::setText,
        )
        EditorItem.Totp.State(
            value = value,
            copyText = copyText,
            onScanned = { uri ->
                onTotpScanned(
                    uri = uri,
                    otpMigrationService = otpMigrationService,
                    confirmationRouteFactory = confirmationRouteFactory,
                    onPicked = handle::setText,
                )
            },
            totpToken = parse.token,
        )
    }.persistingStateIn(
        scope = screenScope,
        started = SharingStarted.WhileSubscribed(),
        initialValue = EditorItem.Totp.State(value = TextFieldModel.empty, copyText = copyText, totpToken = null),
    )
}
