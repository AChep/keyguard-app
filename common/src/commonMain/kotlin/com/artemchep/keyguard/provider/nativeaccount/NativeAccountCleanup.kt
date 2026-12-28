package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.keys.APPROVAL_CLEANUP
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStore
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.keys.enqueueApprovalDeletion
import com.artemchep.keyguard.provider.nativeaccount.keys.enrollingApprovals
import com.artemchep.keyguard.provider.nativeaccount.store.NativeCleanupKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What a native account leaves outside the vault database when it is removed: its directory of
 * blob files, its directory of files being sealed, the keys the platform keeps. The transaction
 * that removes the account's rows writes them into `nativeCleanup`; then they are deleted and
 * the list is cleared. A list an interruption left is finished before the account can be added
 * again: a file's name is its blob's id, and would be the same. The same list keeps the blob
 * files that discarding a kept copy freed and that were open then: those are deleted here too,
 * by the blob store.
 */
class NativeAccountCleanup(
    private val db: VaultDatabaseManager,
    private val fileService: FileService,
    private val hardwareKey: NativeHardwareKey,
    private val blobs: NativeBlobStore,
    private val approvals: NativeApprovalStore = NativeApprovalStore.None,
) {
    companion object {
        private const val TAG = "NativeAccountCleanup"
    }

    /**
     * Writes into the list what [token]'s account leaves outside the database, inside the
     * caller's transaction, the one that deletes its `account` row. Does nothing for an
     * account of another kind.
     */
    fun record(
        database: Database,
        token: ServiceToken?,
    ) {
        if (token !is NativeAccountToken) return
        token.approvalId?.let { database.enqueueApprovalDeletion(token, it) }
        targets(token).forEach { (kind, target) ->
            database.nativeCleanupQueries.insert(
                accountId = token.id,
                account = token.account,
                kind = kind,
                target = target,
            )
        }
    }

    /**
     * What [token]'s account keeps outside the database: its two directories, by the account's
     * local id, and the platform's keys of its wrappings.
     */
    private fun targets(token: NativeAccountToken): List<Pair<String, String>> = listOf(
        NativeCleanupKind.BLOB_DIRECTORY to token.id,
        NativeCleanupKind.SEALING_DIRECTORY to token.id,
    ) + listOfNotNull(token.signingSeed.hardwareKey, token.kitCode?.hardwareKey)
        .map { NativeCleanupKind.PLATFORM_KEY to it }

    /** Finish interrupted setup and remove keys retired by a local change or an incoming removal. */
    suspend fun watchApprovals() = withContext(Dispatchers.Default) {
        // First emission also covers abandoned enrollments and sign-outs before a restart.
        db.get().bind().nativeCleanupQueries.getAll().asFlow().collect {
            runCatchingUnlessCancelled { finish(approvalsOnly = true).bind() }
        }
    }

    fun finish(approvalsOnly: Boolean = false): IO<Unit> = ioEffect {
        val rows = db.get().bind().nativeCleanupQueries.getAll().executeAsList()
        rows.forEach { row ->
            if (approvalsOnly && row.kind != APPROVAL_CLEANUP) return@forEach
            // An enrollment may have committed since getAll(). Its queue entry is gone in that case.
            if (row.kind == APPROVAL_CLEANUP &&
                (
                    row.target in enrollingApprovals.value || db.get().bind().nativeCleanupQueries
                        .getByAccount(row.account).executeAsList().none { it.cleanupId == row.cleanupId }
                    )
            ) {
                return@forEach
            }
            if (delete(row.accountId, row.kind, row.target)) {
                db.mutate(TAG) { database ->
                    database.nativeCleanupQueries.deleteByCleanupId(row.cleanupId)
                }.bind()
            }
        }
    }

    /** `true` if nothing of the protocol's [account], in hex, is left on the list. */
    fun isFinished(
        database: Database,
        account: String,
    ): Boolean = database.nativeCleanupQueries.getByAccount(account).executeAsList()
        .none { it.kind != APPROVAL_CLEANUP }

    private suspend fun delete(
        accountId: String,
        kind: String,
        target: String,
    ): Boolean = when (kind) {
        NativeCleanupKind.FILE -> !fileService.exists(target) || fileService.delete(target)

        NativeCleanupKind.BLOB -> blobs.deleteFreedFile(accountId, target)

        APPROVAL_CLEANUP -> target !in enrollingApprovals.value && approvals.delete(target)

        NativeCleanupKind.PLATFORM_KEY -> hardwareKey.delete(target)

        NativeCleanupKind.BLOB_DIRECTORY -> blobs.deleteBlobDirectory(target)

        NativeCleanupKind.SEALING_DIRECTORY -> blobs.deleteSealingDirectory(target)

        // A kind of a later build: it is not this build's to delete.
        else -> false
    }
}
