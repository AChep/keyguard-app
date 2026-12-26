package com.artemchep.keyguard.provider.bitwarden.usecase.util

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetWriteAccess
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.premium
import com.artemchep.keyguard.data.Database
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

/**
 * @author Artem Chepurnyi
 */
class ModifyDatabase(
    private val db: VaultDatabaseManager,
    private val getCanWrite: GetCanWrite,
    private val getWriteAccess: GetWriteAccess,
    private val queueSyncById: QueueSyncById,
    private val markBackupAsDirty: MarkBackupAsDirty,
) {
    companion object {
        private const val TAG = "ModifyDatabase.bitwarden"
    }

    data class Result<T>(
        val changedAccountIds: Set<AccountId>,
        val value: T,
    ) {
        companion object {
            fun unit(
                changedAccountIds: Set<AccountId> = emptySet(),
            ) = Result(
                changedAccountIds = changedAccountIds,
                value = Unit,
            )
        }
    }

    /** Reads the database outside the lock: what a writer checks before it starts. */
    fun <T> read(
        block: suspend (Database) -> T,
    ): IO<T> = db
        .get()
        .effectMap(Dispatchers.IO) { database ->
            block(database)
        }

    operator fun <T> invoke(
        block: suspend (Database) -> Result<T>,
    ): IO<T> = ioEffect {
        // A dispatcher switch back from mutate can deliver cancellation instead
        // of its result. Record the committed changes before leaving the lock.
        var changed = emptySet<AccountId>()
        try {
            db.mutate("ModifyDatabase") { database ->
                val result = block(database)
                changed = result.changedAccountIds
                result.value
            }.bind()
        } finally {
            if (changed.isNotEmpty()) notifyChanges(changed)
        }
    }.premium(
        getPurchased = {
            combine(
                getCanWrite(),
                getWriteAccess(),
            ) { a, b -> a && b }
        },
    )

    private suspend fun notifyChanges(accountIds: Set<AccountId>) {
        // Only the notifications outlive the caller. Both run outside the lock.
        withContext(NonCancellable) {
            accountIds.forEach { id ->
                runCatchingUnlessCancelled { queueSyncById(id).launchIn(GlobalScope) }
            }
            runCatchingUnlessCancelled { markBackupAsDirty().bind() }
        }
    }
}
