package com.artemchep.keyguard.provider.bitwarden.usecase

import app.keemobile.kotpass.errors.CryptoError
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.deleteDroppedCopy
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.keepass.openKeePassDatabase
import com.artemchep.keyguard.common.service.s3.S3ClientFactory
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.util.io.SourceTooLargeException
import com.artemchep.keyguard.util.io.limitedTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray

/** Reopen the original file read-only before changing the existing account. */
class RepairKeePassAccount(
    private val db: VaultDatabaseManager,
    private val files: FileService,
    private val base64: Base64Service,
    private val webDav: WebDavClientFactory,
    private val s3: S3ClientFactory,
    private val drive: GoogleDriveClientFactory,
    private val supervisor: SupervisorRead,
    private val markBackupAsDirty: MarkBackupAsDirty,
    private val queueSyncById: QueueSyncById,
) {
    internal suspend fun discardKeyFile(uri: String) = files.deleteDroppedCopy(uri)

    enum class Result {
        Saved,
        SavedWithoutSync,
        WrongTarget,
        CredentialsRequired,
        KeyFileTooLarge,
        Busy,
        Stale,
        Unavailable,
        Cancelled,
    }

    class Credentials(
        val password: Password,
        val keepKeyFile: Boolean,
        val keyFileUri: String?,
    )

    suspend operator fun invoke(
        expected: KeePassToken,
        location: FileLocation = expected.database.location,
        credentials: Credentials? = null,
        confirmOriginal: suspend (String) -> Boolean = { false },
    ): Result = try {
        withContext(Dispatchers.IO) {
            runCatchingNonFatal {
                try {
                    verifyAndSave(expected, location, credentials, confirmOriginal)
                } catch (_: SourceTooLargeException) {
                    Result.KeyFileTooLarge
                } catch (_: CryptoError.InvalidKey) {
                    Result.CredentialsRequired
                }
            }.getOrDefault(Result.Unavailable)
        }
    } finally {
        credentials?.keyFileUri?.let { files.deleteDroppedCopy(it) }
    }

    private suspend fun verifyAndSave(
        expected: KeePassToken,
        location: FileLocation,
        credentials: Credentials?,
        confirmOriginal: suspend (String) -> Boolean,
    ): Result {
        val id = AccountId(expected.id)
        val database = db.get().bind()
        val problem = when {
            !expected.database.location.sameTarget(location) -> Result.WrongTarget
            database.current(id) != expected -> Result.Stale
            else -> null
        }
        if (problem != null) return problem
        val candidate = expected.copy(
            files = null,
            key = credentials?.let { it.readKey(expected.key, files, base64) } ?: expected.key,
            database = expected.database.copy(location = location),
        )
        val opened = openKeePassDatabase(candidate, files, base64, webDav, s3, drive)
        val result = db.commitKeePassRepair(
            expected,
            candidate,
            opened,
            supervisor,
            confirmOriginal,
            afterSave = { queueSyncById.afterAccountRepair(id, markBackupAsDirty) },
        ) { updated ->
            accountQueries.insert(accountId = expected.id, data = updated)
            KeePassRepair.Saved
        }
        return when (result) {
            KeePassRepair.Saved -> Result.Saved
            KeePassRepair.SavedWithoutSync -> Result.SavedWithoutSync
            KeePassRepair.WrongTarget -> Result.WrongTarget
            KeePassRepair.Stale -> Result.Stale
            KeePassRepair.Busy -> Result.Busy
            KeePassRepair.Cancelled -> Result.Cancelled
            KeePassRepair.PermissionDenied -> Result.Unavailable
        }
    }

    private fun Database.current(id: AccountId) =
        accountQueries.getByAccountId(id.id).executeAsOneOrNull()?.data_ as? KeePassToken
}

// Key material is stored inline in the account. Bound the read before encoding or decoding it.
internal const val MAX_RECOVERY_KEY_FILE_BYTES = 4L * 1024 * 1024

internal fun RepairKeePassAccount.Credentials.readKey(
    old: KeePassToken.Key,
    files: FileService,
    base64: Base64Service,
): KeePassToken.Key {
    val key = when {
        keepKeyFile -> requireNotNull(old.keyBase64)

        keyFileUri != null -> {
            val bytes = files.readFromFile(keyFileUri).use { source ->
                source.limitedTo(MAX_RECOVERY_KEY_FILE_BYTES).readByteArray()
            }
            try {
                base64.encodeToString(bytes)
            } finally {
                bytes.fill(0)
            }
        }

        else -> null
    }
    return KeePassToken.Key(base64.encodeToString(password.value.encodeToByteArray()), key)
}

internal fun FileLocation.sameTarget(other: FileLocation): Boolean = when (this) {
    is FileLocation.GoogleDrive ->
        other is FileLocation.GoogleDrive &&
            account.providerAccountId.isNotBlank() &&
            account.providerAccountId == other.account.providerAccountId && fileId == other.fileId

    is FileLocation.WebDav -> other is FileLocation.WebDav && url == other.url

    is FileLocation.S3 ->
        other is FileLocation.S3 &&
            endpoint == other.endpoint && bucket == other.bucket && key == other.key

    else -> this == other
}
