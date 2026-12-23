package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.data.Database
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Cancellation while waiting for the vault must still abort the edit. Once committed, a
 * dispatcher change must not lose the backup notification or verification request. */
internal suspend fun VaultDatabaseManager.commitAccountRepair(
    tag: String,
    accountId: AccountId,
    queue: QueueSyncById,
    backup: MarkBackupAsDirty,
    commit: (Database) -> Unit,
): Boolean {
    val caller = currentCoroutineContext()
    return withContext(NonCancellable) {
        mutate(tag) { database ->
            caller.ensureActive()
            commit(database)
        }.bind()
        queue.afterAccountRepair(accountId, backup)
    }
}

/** The change is already committed. Report scheduling separately and never repeat the repair. */
internal suspend fun QueueSyncById.afterAccountRepair(
    id: AccountId,
    markBackupAsDirty: MarkBackupAsDirty? = null,
): Boolean = withContext(NonCancellable) {
    if (markBackupAsDirty != null) runCatchingNonFatal { markBackupAsDirty().bind() }
    runCatchingNonFatal { invoke(id).bind() }.isSuccess
}
