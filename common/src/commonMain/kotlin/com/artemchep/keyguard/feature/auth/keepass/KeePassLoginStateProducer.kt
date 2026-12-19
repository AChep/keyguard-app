package com.artemchep.keyguard.feature.auth.keepass

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveAuthService
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginEvent
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.validatedPassword
import com.artemchep.keyguard.feature.editor.AccountSetupExitGuard
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddKeePassAccount
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.currentKoinScope

private const val DEFAULT_SCREEN_KEY = "keepasslogin"

@Composable
fun produceKeePassLoginScreenState(
    screenKey: String = DEFAULT_SCREEN_KEY,
): Loadable<KeePassLoginState> = with(currentKoinScope()) {
    produceKeePassLoginScreenState(
        addKeepassAccount = get(),
        isGoogleDriveAvailable = get<GoogleDriveAuthService>().isAvailable,
        screenKey = screenKey,
    )
}

private inline val defaultPassword get() = ""

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun produceKeePassLoginScreenState(
    addKeepassAccount: AddKeePassAccount,
    isGoogleDriveAvailable: Boolean = false,
    screenKey: String = DEFAULT_SCREEN_KEY,
): Loadable<KeePassLoginState> = produceScreenState(
    initial = Loadable.Loading,
    key = screenKey,
    args = arrayOf(
        addKeepassAccount,
        isGoogleDriveAvailable,
        screenKey,
    ),
) {
    keePassLoginStateProducer(
        addKeepassAccount = addKeepassAccount,
        isGoogleDriveAvailable = isGoogleDriveAvailable,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
suspend fun RememberStateFlowScope.keePassLoginStateProducer(
    addKeepassAccount: AddKeePassAccount,
    /** Without an OAuth client of this platform, Google Drive is not offered. */
    isGoogleDriveAvailable: Boolean = false,
): Flow<Loadable<KeePassLoginState>> {
    val onSuccessFlow = EventFlow<Unit>()
    val onErrorFlow = EventFlow<BitwardenLoginEvent.Error>()

    val actionExecutor = screenExecutor()

    val passwordHandle = textFieldHandle("password", initial = defaultPassword)
    val locations = KeePassLoginLocations(this, passwordHandle)
    val fields = locations.present(screenScope, isGoogleDriveAvailable)
    val sideEffects = KeePassLoginState.SideEffect(
        filePickerIntentFlow = locations.filePickerIntentSink,
        onSuccessFlow = onSuccessFlow,
        onErrorFlow = onErrorFlow,
    )

    val guard = AccountSetupExitGuard(this) {
        locations.hasSelection() || passwordHandle.sink.value.text.isNotEmpty()
    }
    val exitState = combine(
        locations.dbFileSink,
        locations.keyFileSink,
        locations.webDavSink,
        locations.s3Sink,
        locations.googleDriveSink,
        passwordHandle.sink,
        guard.question,
    ) { guard.state() }
    val submission = KeePassLoginSubmission(locations, actionExecutor, addKeepassAccount) {
        guard.authenticated()
        onSuccessFlow.emit(Unit)
    }
    val password = passwordField(passwordHandle, locations)
    val actionState = loginAction(locations, passwordHandle, password.validated, submission)
    return actionExecutor.isExecutingFlow.combine(exitState) { taskIsExecuting, editor ->
        Loadable.Ok(
            createKeePassLoginState(
                sideEffects = sideEffects,
                dbFileState = fields.dbFile,
                keyFileState = fields.keyFile,
                databaseLocationState = fields.databaseLocation,
                tabsState = fields.tabs,
                password = password.model,
                actionState = actionState,
                isLoading = taskIsExecuting,
            ).copy(editor = editor),
        )
    }
}

private class KeePassPassword(
    val model: StateFlow<TextFieldModel>,
    val validated: Flow<Validated<String>>,
)

private suspend fun RememberStateFlowScope.passwordField(
    passwordHandle: TextFieldHandle,
    locations: KeePassLoginLocations,
): KeePassPassword {
    val passwordPairFlow = combine(
        passwordHandle.sink,
        locations.keyFileSink,
    ) { cell, keyFile ->
        // A database protected by a key file alone
        // does not need a password.
        val minLength = if (keyFile != null) 0 else 1
        cell to validatedPassword(
            password = cell.text,
            minLength = minLength,
        )
    }
        .shareInScreenScope()
    val passwordValidatedFlow = passwordPairFlow
        .map { it.second }
    val passwordFlow = passwordPairFlow
        .map { (cell, passwordValidated) ->
            TextFieldModel(
                text = cell.text,
                textRevision = cell.revision,
                error = (passwordValidated as? Validated.Failure)?.error,
                onChange = passwordHandle::onChange,
                onSetText = passwordHandle::setText,
            )
        }
        .stateIn(screenScope)

    return KeePassPassword(passwordFlow, passwordValidatedFlow)
}

private suspend fun RememberStateFlowScope.loginAction(
    locations: KeePassLoginLocations,
    passwordHandle: TextFieldHandle,
    passwordValidatedFlow: Flow<Validated<String>>,
    submission: KeePassLoginSubmission,
): StateFlow<KeePassLoginState.Action?> {
    // A typed combine takes at most five flows.
    val remoteFlow = combine(
        locations.webDavSink,
        locations.s3Sink,
        locations.googleDriveSink,
    ) { webDav, s3, googleDrive -> Triple(webDav, s3, googleDrive) }
    return combine(
        locations.tabSink,
        locations.dbFileSink,
        locations.keyFileSink,
        remoteFlow,
        passwordValidatedFlow,
    ) { mode, dbFile, keyFile, (webDav, s3, googleDrive), passwordValidated ->
        createKeePassLoginAction(
            mode = mode,
            dbFile = dbFile,
            keyFile = keyFile,
            webDav = webDav,
            s3 = s3,
            googleDrive = googleDrive,
            passwordValidated = passwordValidated,
            passwordNow = { passwordHandle.sink.value.text },
            onSubmit = submission::onSubmit,
        )
    }
        .stateIn(screenScope)
}
