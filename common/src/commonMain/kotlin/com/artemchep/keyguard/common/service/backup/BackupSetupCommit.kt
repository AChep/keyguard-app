package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_backup_destination_upgrade
import com.artemchep.keyguard.res.error_backup_destination_verify
import com.artemchep.keyguard.res.error_backup_webdav_folder_missing
import com.artemchep.keyguard.res.import_backup_error_access_denied
import com.artemchep.keyguard.res.import_backup_error_unreachable
import com.artemchep.keyguard.res.import_error_wrong_password
import com.artemchep.keyguard.util.webdav.WebDavException
import com.artemchep.keyguard.util.zip.ZipPasswordException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString

/** Keeps potentially blocking storage work off the UI thread and checks editor lifetime before saving. */
suspend fun verifyAndSaveBackupSetup(
    config: BackupConfig,
    verify: suspend (BackupConfig) -> BackupConfig,
    save: suspend (BackupConfig) -> Unit,
    isCurrent: () -> Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): Boolean {
    val verified = withContext(dispatcher) { verify(config.sanitized()) }
    coroutineContext.ensureActive()
    if (!isCurrent()) return false
    withContext(dispatcher) { save(verified) }
    coroutineContext.ensureActive()
    return isCurrent()
}

suspend fun Throwable.backupSetupErrorMessage(hideDetails: Boolean = false): String? {
    val nested = cause
    return when {
        this is Readable -> toStatusMessage()
        this is BackupObjectStoreException.VerificationFailed && nested is Readable -> nested.toStatusMessage()
        this is ZipPasswordException -> getString(Res.string.import_error_wrong_password)
        this is BackupObjectStoreException.PermissionDenied && nested.isMissingWebDavFolder() ->
            getString(Res.string.error_backup_webdav_folder_missing)
        this is BackupObjectStoreException.AuthenticationFailed ||
            this is BackupObjectStoreException.PermissionDenied ->
            getString(Res.string.import_backup_error_access_denied)
        this is BackupObjectStoreException.Transient ->
            getString(Res.string.import_backup_error_unreachable)
        this is BackupEncryptionUpgradePendingException ->
            getString(Res.string.error_backup_destination_upgrade)
        hideDetails -> getString(Res.string.error_backup_destination_verify)
        else -> toStatusMessage()
    }
}

private fun Throwable?.isMissingWebDavFolder(): Boolean =
    this is WebDavException.NotFound && path.isNullOrEmpty()
