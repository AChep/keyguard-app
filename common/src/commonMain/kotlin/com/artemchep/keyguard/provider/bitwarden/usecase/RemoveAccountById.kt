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
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.joinAll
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
    private val nativeAccountCleanup: NativeAccountCleanup,
    private val nativeSessions: NativeSessions,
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
            val pairingWriters = db.mutate(TAG) { database ->
                val dao = database.accountQueries
                val (token, writers) = database.transactionWithResult {
                    // A native account lists what it leaves outside
                    // the database in the transaction that removes it.
                    val token = dao
                        .getByAccountId(accountId = accountId.id)
                        .executeAsOneOrNull()
                        ?.data_
                    nativeAccountCleanup.record(database, token)
                    dao.deleteByAccountId(accountId.id)
                    // A pairing of a native account that writes to another device what
                    // the account holds stops here; its writer is waited for below.
                    token to nativeSessions.accountRemoved(accountId.id)
                }
                val location = (token as? KeePassToken)?.database?.location as? FileLocation.Local
                fileService.documentAccess?.let { access ->
                    database.releaseUnusedGrants(access, backups, listOfNotNull(location?.uri))
                }
                writers
            }.bind()
            withContext(NonCancellable) {
                // Outside the lock: nothing of the account goes out once this returns.
                pairingWriters.joinAll()
            }
            withContext(NonCancellable) {
                pendingUploadGarbageCollector
                    .purge(accountId.id)
                    .bind()
                offlineAttachmentReconciler
                    .purge(accountId.id)
                    .bind()
                nativeAccountCleanup
                    .finish()
                    .bind()
            }
            markBackupAsDirty()
                .bind()
        }
}
