package com.artemchep.keyguard.feature.auth.keepass.access

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.keepass.askCredentials
import com.artemchep.keyguard.feature.auth.keepass.confirmOriginalDatabase
import com.artemchep.keyguard.feature.auth.keepass.keyFileTooLargeMessage
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.bitwarden.usecase.ReconnectKeePassDatabase
import com.artemchep.keyguard.provider.bitwarden.usecase.ReconnectKeePassDatabase.Result
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun produceKeePassAccessState(
    accountId: AccountId,
    reconnect: ReconnectKeePassDatabase = koinInject(),
    confirmations: ConfirmationRouteFactory = koinInject(),
): KeePassAccessState? = produceScreenState(
    key = "keepass_access",
    args = arrayOf(accountId),
    initial = null,
) {
    keePassAccessState(accountId, reconnect, confirmations)
}

private suspend fun RememberStateFlowScope.keePassAccessState(
    accountId: AccountId,
    reconnect: ReconnectKeePassDatabase,
    confirmations: ConfirmationRouteFactory,
): Flow<KeePassAccessState> {
    val target = reconnect.target(accountId)
    if (target == null) {
        navigatePopSelf()
        return emptyFlow()
    }
    val picker = EventFlow<FilePickerIntent<*>>()
    val state = MutableStateFlow<KeePassAccessState?>(null)
    fun selected(
        file: FilePickerResult?,
        folder: Boolean,
    ) {
        if (file == null || state.value?.busy == true) return
        state.update { it?.copy(busy = true, error = null) }
        screenScope.launch {
            val result = runCatchingNonFatal {
                val approve = confirmOriginalDatabase(confirmations)
                val uri = file.uri.toString()
                val first = reconnect(accountId, target, uri, folder, confirmOriginal = approve)
                if (first == Result.CredentialsRequired) {
                    val credentials = askCredentials(target.expected, confirmations, reconnect::discardKeyFile)
                        ?: return@runCatchingNonFatal Result.Cancelled
                    reconnect(accountId, target, uri, folder, credentials, approve)
                } else {
                    first
                }
            }.getOrDefault(Result.Unavailable)
            if (result == Result.Cancelled) {
                state.update { it?.copy(busy = false) }
                return@launch
            }
            val error = errorMessage(result)
            if (error == null) {
                if (result == Result.SavedWithoutSync) {
                    val title = translate(Res.string.account_updated_without_sync)
                    message(ToastMessage(type = ToastMessage.Type.INFO, title = title))
                }
                return@launch navigatePopSelf()
            }
            state.update { it?.copy(busy = false, error = error) }
        }
    }

    fun chooseFolder() {
        picker.emit(
            FilePickerIntent.OpenDirectory(
                initialUri = target.uri,
                writeUriPermission = true,
                onResult = { selected(it, folder = true) },
            ),
        )
    }

    state.value = KeePassAccessState(
        name = target.name,
        busy = false,
        error = null,
        filePickerIntents = picker,
        onFile = {
            picker.emit(
                FilePickerIntent.OpenDocument(
                    initialUri = target.uri,
                    mimeTypes = FilePickerIntent.mimeTypesKeePass,
                    writeUriPermission = true,
                    onResult = { selected(it, folder = false) },
                ),
            )
        },
        onFolder = if (target.supportsFolder) ::chooseFolder else null,
        onDismiss = ::navigatePopSelf,
    )
    return state.filterNotNull()
}

private suspend fun TranslatorScope.errorMessage(result: Result): String? = when (result) {
    Result.Success, Result.SavedWithoutSync, Result.Cancelled -> null
    Result.KeyFileTooLarge -> keyFileTooLargeMessage()
    Result.CredentialsRequired -> translate(Res.string.import_error_wrong_password_or_key_file)
    Result.WrongDocument -> translate(Res.string.keepass_access_wrong_file)
    Result.WrongFolder -> translate(Res.string.keepass_access_wrong_folder)
    Result.InvalidDatabase -> translate(Res.string.keepass_access_invalid)
    Result.PermissionDenied -> translate(Res.string.keepass_access_read_only)
    Result.Busy -> translate(Res.string.keepass_access_busy)
    Result.Unavailable -> translate(Res.string.error_file_access_unavailable)
}
