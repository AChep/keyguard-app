package com.artemchep.keyguard.provider.bitwarden.usecase

import app.keemobile.kotpass.errors.CryptoError
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.backup.BackupConfigRepository
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.DocumentAccess
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.deleteDroppedCopy
import com.artemchep.keyguard.common.service.keepass.openKeePassDatabase
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.util.io.SourceTooLargeException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Verify the selected document and any new credentials before retaining its grant. */
class ReconnectKeePassDatabase(
    private val db: VaultDatabaseManager,
    private val files: FileService,
    private val base64: Base64Service,
    private val backups: BackupConfigRepository,
    private val supervisor: SupervisorRead,
    private val queueSyncById: QueueSyncById,
) {
    class Target internal constructor(
        val uri: String,
        val name: String,
        val supportsFolder: Boolean,
        internal val expected: KeePassToken,
    )

    internal suspend fun discardKeyFile(uri: String) = files.deleteDroppedCopy(uri)

    enum class Result {
        Success,
        SavedWithoutSync,
        WrongDocument,
        WrongFolder,
        InvalidDatabase,
        CredentialsRequired,
        KeyFileTooLarge,
        Cancelled,
        PermissionDenied,
        Busy,
        Unavailable,
    }

    suspend fun target(id: AccountId): Target? = withContext(Dispatchers.IO) {
        val access = files.documentAccess ?: return@withContext null
        val token = db.get().bind().localAccount(id) ?: return@withContext null
        val uri = (token.database.location as FileLocation.Local).uri
        Target(uri, token.database.fileName, access.supportsFolder(uri), token)
    }

    suspend operator fun invoke(
        id: AccountId,
        target: Target,
        selection: String,
        folder: Boolean,
        credentials: RepairKeePassAccount.Credentials? = null,
        confirmOriginal: suspend (String) -> Boolean = { false },
    ): Result = try {
        withContext(Dispatchers.IO) {
            val access = files.documentAccess ?: return@withContext Result.Unavailable
            val original = db.get().bind().localAccount(id) ?: return@withContext Result.Unavailable
            val location = original.database.location as FileLocation.Local
            if (original != target.expected) return@withContext Result.Unavailable
            val uri = access.resolve(location.uri, selection, folder)
                ?: return@withContext if (folder) Result.WrongFolder else Result.WrongDocument
            val candidate = original.copy(
                files = null,
                key = credentials?.readKey(original.key, files, base64) ?: original.key,
                database = original.database.copy(location = location.copy(uri = uri)),
            )
            val opened = runCatchingNonFatal {
                openKeePassDatabase(candidate, files, base64)
            }.getOrElse {
                return@withContext when (it) {
                    is CryptoError.InvalidKey -> Result.CredentialsRequired
                    is kotlinx.io.IOException -> Result.Unavailable
                    else -> Result.InvalidDatabase
                }
            }
            val result = db.commitKeePassRepair(
                original,
                candidate,
                opened,
                supervisor,
                confirmOriginal,
                afterSave = { queueSyncById.afterAccountRepair(id) },
            ) { updated ->
                saveGrant(access, original, updated)
            }
            result.toResult()
        }
    } catch (_: SourceTooLargeException) {
        Result.KeyFileTooLarge
    } finally {
        credentials?.keyFileUri?.let { files.deleteDroppedCopy(it) }
    }

    private fun KeePassRepair.toResult(): Result = when (this) {
        KeePassRepair.Saved -> Result.Success
        KeePassRepair.SavedWithoutSync -> Result.SavedWithoutSync
        KeePassRepair.WrongTarget -> Result.WrongDocument
        KeePassRepair.Stale -> Result.Unavailable
        KeePassRepair.Busy -> Result.Busy
        KeePassRepair.Cancelled -> Result.Cancelled
        KeePassRepair.PermissionDenied -> Result.PermissionDenied
    }

    private suspend fun Database.saveGrant(
        access: DocumentAccess,
        original: KeePassToken,
        updated: KeePassToken,
    ): KeePassRepair {
        val location = original.database.location as FileLocation.Local
        val uri = (updated.database.location as FileLocation.Local).uri
        runCatchingNonFatal { access.persist(uri) }.getOrElse { return KeePassRepair.PermissionDenied }
        if (original != updated) {
            runCatchingNonFatal {
                accountQueries.insert(accountId = original.id, data = updated)
            }.onFailure {
                releaseUnusedGrants(access, backups, listOf(uri))
            }.getOrThrow()
            releaseUnusedGrants(access, backups, listOf(location.uri))
        }
        return KeePassRepair.Saved
    }
}

private fun Database.localAccount(id: AccountId): KeePassToken? {
    val account = accountQueries.getByAccountId(id.id).executeAsOneOrNull()?.data_ as? KeePassToken
    val location = account?.database?.location as? FileLocation.Local ?: return null
    return account.takeIf { !location.managedByApp && location.uri.startsWith("content://") }
}

/** Called under the vault mutation lock, after replacing or deleting the account. */
internal suspend fun Database.releaseUnusedGrants(
    access: DocumentAccess,
    backups: BackupConfigRepository,
    removed: List<String>,
) {
    runCatchingNonFatal {
        val grants = removed.mapNotNull(access::grantUri).toMutableSet()
        if (grants.isEmpty()) return
        val store = backups.getConfig().first().store as? BackupStoreConfig.Local
        store?.path?.let(access::grantUri)?.let(grants::remove)
        accountQueries.get().executeAsList().forEach { row ->
            val token = row.data_ as? KeePassToken
            val location = token?.database?.location as? FileLocation.Local
            location?.uri?.let(access::grantUri)?.let(grants::remove)
        }
        grants.forEach { grant -> runCatchingNonFatal { access.release(grant) } }
    }
}
