package com.artemchep.keyguard.feature.auth.keepass

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.S3Location
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.WebDavLocation
import com.artemchep.keyguard.common.model.toFileLocation
import com.artemchep.keyguard.common.service.s3.toFileLocation
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.feature.auth.AccountViewState
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute.Args.Item
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.googledrive.GoogleDriveSettingsRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.s3.S3SettingsRoute
import com.artemchep.keyguard.feature.sync.actionTitle
import com.artemchep.keyguard.feature.webdav.WebDavSettingsRoute
import com.artemchep.keyguard.provider.bitwarden.usecase.MAX_RECOVERY_KEY_FILE_BYTES
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount.Result
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.launch

internal suspend fun DetailBinding.repairKeePassAction(
    recovery: SyncRecovery,
    account: KeePassToken,
    repair: RepairKeePassAccount,
    confirmations: ConfirmationRouteFactory,
): AccountViewState.Content.Data.PrimaryAction? {
    val original = account.database.location
    val approve = confirmOriginalDatabase(confirmations)
    fun verify(location: FileLocation) {
        screenScope.launch {
            if (!isCurrent()) return@launch
            // The storage grant and the database password may have changed together.
            // Keep both proposals in memory until the same database opens.
            val first = if (recovery == SyncRecovery.UPDATE_DATABASE_CREDENTIALS) {
                Result.CredentialsRequired
            } else {
                repair(account, location, confirmOriginal = approve)
            }
            val result = if (first == Result.CredentialsRequired) {
                if (!isCurrent()) return@launch
                val credentials = askCredentials(account, confirmations, repair::discardKeyFile) ?: return@launch
                repair(account, location, credentials, approve)
            } else {
                first
            }
            showRepairResult(result)
        }
    }
    val action: () -> Unit = if (recovery == SyncRecovery.UPDATE_DATABASE_CREDENTIALS) {
        { verify(original) }
    } else {
        val route = storageRepairRoute(recovery, original, ::verify) ?: return null
        { navigate(NavigationIntent.NavigateToRoute(route)) }
    }
    return AccountViewState.Content.Data.PrimaryAction(
        text = translate(recovery.actionTitle),
        icon = Icons.Outlined.Key,
        onClick = action,
    )
}

private fun storageRepairRoute(
    recovery: SyncRecovery,
    location: FileLocation,
    verify: (FileLocation) -> Unit,
): Route? = when {
    recovery == SyncRecovery.RECONNECT_DRIVE && location is FileLocation.GoogleDrive ->
        registerRouteResultReceiver(
            route = GoogleDriveSettingsRoute(
                GoogleDriveSettingsRoute.Args(
                    purpose = GoogleDriveSettingsRoute.Purpose.KeePassDatabase,
                    fileName = location.displayName,
                ),
            ),
        ) { result ->
            (result.location as? GoogleDriveLocation.File)?.let { verify(it.toFileLocation()) }
        }

    recovery == SyncRecovery.EDIT_WEBDAV && location is FileLocation.WebDav ->
        registerRouteResultReceiver(
            route = WebDavSettingsRoute(
                WebDavSettingsRoute.Args(
                    purpose = WebDavSettingsRoute.Purpose.KeePassDatabase,
                    url = location.url,
                    username = location.username.orEmpty(),
                ),
            ),
        ) { result ->
            val file = result.location as? WebDavLocation.File ?: return@registerRouteResultReceiver
            val auth = file.credentials
            verify(location.copy(url = file.url, username = auth?.username, password = auth?.password))
        }

    recovery == SyncRecovery.EDIT_S3 && location is FileLocation.S3 ->
        registerRouteResultReceiver(
            route = S3SettingsRoute(
                S3SettingsRoute.Args(
                    purpose = S3SettingsRoute.Purpose.KeePassDatabase,
                    endpoint = location.endpoint.orEmpty(),
                    region = location.region.orEmpty(),
                    bucket = location.bucket,
                    path = location.key,
                    pathStyle = location.pathStyle,
                    accessKeyId = location.accessKeyId,
                ),
            ),
        ) { result ->
            (result.location as? S3Location.Object)?.let { verify(it.toFileLocation(location.displayName)) }
        }

    else -> null
}

internal fun RememberStateFlowScope.confirmOriginalDatabase(
    confirmations: ConfirmationRouteFactory,
): suspend (String) -> Boolean = { name ->
    val args = ConfirmationRoute.Args(
        title = translate(Res.string.keepass_confirm_original),
        subtitle = name,
        message = translate(Res.string.keepass_confirm_original_message),
    )
    awaitConfirmation(confirmations, args) is ConfirmationResult.Confirm
}

internal suspend fun RememberStateFlowScope.askCredentials(
    account: KeePassToken,
    confirmations: ConfirmationRouteFactory,
    discardKeyFile: suspend (String) -> Unit,
): RepairKeePassAccount.Credentials? {
    val hasKey = account.key.keyBase64 != null
    val args = ConfirmationRoute.Args(
        title = translate(Res.string.keepass_credentials_update),
        subtitle = account.database.fileName,
        message = translate(Res.string.keepass_credentials_update_message),
        items = listOf(
            Item.StringItem(
                key = "password",
                title = translate(Res.string.password),
                type = Item.StringItem.Type.Password,
                ephemeral = true,
            ),
            Item.EnumItem(
                key = "keyMode",
                value = if (hasKey) "keep" else "none",
                items = buildList {
                    if (hasKey) {
                        add(Item.EnumItem.Item("keep", title = translate(Res.string.keepass_credentials_keep_key_file)))
                    }
                    add(Item.EnumItem.Item("none", title = translate(Res.string.keepass_credentials_no_key_file)))
                    add(Item.EnumItem.Item("pick", title = translate(Res.string.select_key_file)))
                },
            ),
            Item.FileItem(
                key = "file",
                title = translate(Res.string.select_key_file),
                mimeTypes = listOf("*/*"),
            ),
        ),
        validate = ::validateDatabaseCredentials,
        hidden = { if (it["keyMode"] == "pick") emptySet() else setOf("file") },
    )
    val result = awaitConfirmation(confirmations, args) { undelivered ->
        val data = (undelivered as? ConfirmationResult.Confirm)?.data
        val file = data?.get("file") as? Item.FileItem.File
        if (file != null) appScope.launch { discardKeyFile(file.uri) }
    } as? ConfirmationResult.Confirm ?: return null
    return RepairKeePassAccount.Credentials(
        password = Password(result.data["password"] as String),
        keepKeyFile = result.data["keyMode"] == "keep",
        keyFileUri = (result.data["file"] as? Item.FileItem.File)?.uri,
    )
}

internal fun validateDatabaseCredentials(values: Map<String, Any?>): Map<String, TextHolder> =
    if (values["keyMode"] == "none" && (values["password"] as? String).isNullOrEmpty()) {
        mapOf("password" to TextHolder.Res(Res.string.error_must_not_be_blank))
    } else {
        emptyMap()
    }

internal suspend fun TranslatorScope.keyFileTooLargeMessage(): String = translate(
    Res.string.keepass_key_file_too_large,
    humanReadableByteCountBin(MAX_RECOVERY_KEY_FILE_BYTES),
)

private suspend fun RememberStateFlowScope.showRepairResult(result: Result) {
    val title = when (result) {
        Result.Cancelled -> return
        Result.Saved -> translate(Res.string.account_updated)
        Result.SavedWithoutSync -> translate(Res.string.account_updated_without_sync)
        Result.WrongTarget -> translate(Res.string.keepass_access_wrong_target)
        Result.KeyFileTooLarge -> keyFileTooLargeMessage()
        Result.CredentialsRequired -> translate(Res.string.import_error_wrong_password_or_key_file)
        Result.Busy -> translate(Res.string.keepass_access_busy)
        Result.Stale -> translate(Res.string.account_changed_retry)
        Result.Unavailable -> translate(Res.string.keepass_access_unavailable)
    }
    val type = when (result) {
        Result.Saved -> ToastMessage.Type.SUCCESS
        Result.SavedWithoutSync -> ToastMessage.Type.INFO
        else -> ToastMessage.Type.ERROR
    }
    message(ToastMessage(type = type, title = title))
}
