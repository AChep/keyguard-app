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
class RemoveAccountsImpl(
    private val db: VaultDatabaseManager,
    private val fileService: FileService,
    private val backups: BackupConfigRepository,
    private val markBackupAsDirty: MarkBackupAsDirty,
    private val pendingUploadGarbageCollector: PendingUploadGarbageCollector,
    private val offlineAttachmentReconciler: OfflineAttachmentReconciler,
    private val nativeAccountCleanup: NativeAccountCleanup,
    private val nativeSessions: NativeSessions,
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
            val pairingWriters = db.mutate(TAG) { database ->
                val dao = database.accountQueries
                val (accounts, writers) = database.transactionWithResult {
                    // A native account lists what it leaves outside
                    // the database in the transaction that removes it.
                    val accounts = dao.get().executeAsList()
                    accounts.forEach { account ->
                        nativeAccountCleanup.record(database, account.data_)
                    }
                    dao.deleteAll()
                    // A pairing of a native account that writes to another device what
                    // the account holds stops here; its writer is waited for below.
                    accounts to accounts.flatMap { account -> nativeSessions.accountRemoved(account.accountId) }
                }
                val uris = accounts.mapNotNull {
                    val token = it.data_ as? KeePassToken
                    (token?.database?.location as? FileLocation.Local)?.uri
                }
                fileService.documentAccess?.let { access ->
                    database.releaseUnusedGrants(access, backups, uris)
                }
                writers
            }.bind()
            withContext(NonCancellable) {
                // Outside the lock: nothing of an account goes out once this returns.
                pairingWriters.joinAll()
            }
            withContext(NonCancellable) {
                accountIds.forEach { accountId ->
                    pendingUploadGarbageCollector
                        .purge(accountId)
                        .bind()
                    offlineAttachmentReconciler
                        .purge(accountId)
                        .bind()
                }
                nativeAccountCleanup
                    .finish()
                    .bind()
            }
            markBackupAsDirty()
                .bind()
        }
}
