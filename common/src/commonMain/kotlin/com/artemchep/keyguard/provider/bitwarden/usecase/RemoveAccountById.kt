package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.parallel
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.backup.BackupConfigRepository
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.RemoveAccountById
import com.artemchep.keyguard.common.usecase.Watchdog
import com.artemchep.keyguard.common.usecase.unit
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadGarbageCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * @author Artem Chepurnyi
 */
class RemoveAccountByIdImpl(
    private val db: VaultDatabaseManager,
    private val fileService: FileService,
    private val backups: BackupConfigRepository,
    private val watchdog: Watchdog,
    private val markBackupAsDirty: MarkBackupAsDirty,
    private val pendingUploadGarbageCollector: PendingUploadGarbageCollector,
    private val offlineAttachmentReconciler: OfflineAttachmentReconciler,
) : RemoveAccountById {
    companion object {
        private const val TAG = "RemoveAccountById.bitwarden"
    }

    override fun invoke(
        accountIds: Set<AccountId>,
    ): IO<Unit> = accountIds
        .map { accountId ->
            watchdog
                .track(
                    accountId = accountId,
                    accountTask = AccountTask.REMOVE,
                    io = performRemoveAccount(
                        accountId = accountId,
                    ),
                )
        }
        .parallel()
        .unit()

    private fun performRemoveAccount(
        accountId: AccountId,
    ) = db
        .get()
        .effectMap(Dispatchers.IO) { database ->
            val token = database.accountQueries
                .getByAccountId(accountId = accountId.id)
                .executeAsOneOrNull()
                ?.data_
            cleanupManagedKeePassFiles(
                fileService = fileService,
                tokens = listOfNotNull(token),
            )
        }
        .effectMap {
            db.mutate(TAG) { database ->
                val dao = database.accountQueries
                val token = dao.getByAccountId(accountId.id).executeAsOneOrNull()?.data_ as? KeePassToken
                val location = token?.database?.location as? FileLocation.Local
                dao.deleteByAccountId(accountId.id)
                fileService.documentAccess?.let { access ->
                    database.releaseUnusedGrants(access, backups, listOfNotNull(location?.uri))
                }
            }.bind()
            withContext(NonCancellable) {
                pendingUploadGarbageCollector
                    .purge(accountId.id)
                    .bind()
                offlineAttachmentReconciler
                    .purge(accountId.id)
                    .bind()
            }
            markBackupAsDirty()
                .bind()
        }
}
