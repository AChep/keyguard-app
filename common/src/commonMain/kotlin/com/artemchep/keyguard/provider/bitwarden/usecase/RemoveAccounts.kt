package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.backup.BackupConfigRepository
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.RemoveAccounts
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadGarbageCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * @author Artem Chepurnyi
 */
class RemoveAccountsImpl(
    private val db: VaultDatabaseManager,
    private val fileService: FileService,
    private val backups: BackupConfigRepository,
    private val markBackupAsDirty: MarkBackupAsDirty,
    private val pendingUploadGarbageCollector: PendingUploadGarbageCollector,
    private val offlineAttachmentReconciler: OfflineAttachmentReconciler,
) : RemoveAccounts {
    companion object {
        private const val TAG = "RemoveAccounts.bitwarden"
    }

    override fun invoke(): IO<Unit> = db
        .get()
        .effectMap(Dispatchers.IO) { database ->
            val accounts = database.accountQueries
                .get()
                .executeAsList()
            cleanupManagedKeePassFiles(
                fileService = fileService,
                tokens = accounts.map { it.data_ },
            )
            accounts.map { it.accountId }
        }
        .effectMap { accountIds ->
            db.mutate(TAG) { database ->
                val dao = database.accountQueries
                val uris = dao.get().executeAsList().mapNotNull {
                    val token = it.data_ as? KeePassToken
                    (token?.database?.location as? FileLocation.Local)?.uri
                }
                dao.deleteAll()
                fileService.documentAccess?.let { access ->
                    database.releaseUnusedGrants(access, backups, uris)
                }
            }.bind()
            withContext(NonCancellable) {
                accountIds.forEach { accountId ->
                    pendingUploadGarbageCollector
                        .purge(accountId)
                        .bind()
                    offlineAttachmentReconciler
                        .purge(accountId)
                        .bind()
                }
            }
            markBackupAsDirty()
                .bind()
        }
}
