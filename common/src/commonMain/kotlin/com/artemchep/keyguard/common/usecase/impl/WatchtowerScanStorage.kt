package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.GetScanRows
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

internal class WatchtowerResetState {
    private val counter = MutableStateFlow(0L)
    val generation = counter.asStateFlow()

    // Called after the delete commits, while the vault writer is still held.
    fun invalidate() {
        counter.update { it + 1 }
    }
}

internal class WatchtowerScanStorage(
    private val db: Database,
    private val databaseManager: VaultDatabaseManager,
    private val dispatcher: CoroutineDispatcher,
    private val itemTypes: List<Long>,
    private val resetState: WatchtowerResetState,
) {
    private companion object {
        const val READ_BATCH_SIZE = 256
        const val WRITE_BATCH_SIZE = 32
        const val WRITE_PAUSE_MS = 10L
    }

    suspend fun readItemRows(cipherIds: Set<String>): Map<Long, List<GetScanRows>> = withContext(dispatcher) {
        if (itemTypes.isEmpty()) return@withContext emptyMap()
        cipherIds.chunked(READ_BATCH_SIZE).flatMap { ids ->
            yield()
            db.watchtowerThreatQueries.getScanRows(ids, itemTypes).executeAsList()
        }.groupBy { it.type }
    }

    suspend fun saveWholeVault(
        type: Long,
        version: String,
        resetGeneration: Long,
        snapshotsById: Map<String, CipherSnapshot>,
        results: List<WatchtowerClientResult>,
        now: Instant,
    ): Boolean {
        val alerts = results.filter { it.threat }.associateBy { it.cipher.id }
        val context = currentCoroutineContext()
        return writeTransaction(resetGeneration) {
            val keys = cipherQueries.getCipherSnapshotKeys().executeAsList()
            val current = keys.size == snapshotsById.size && keys.all { row ->
                snapshotsById[row.cipherId]?.key?.dataRevCounter == row.dataRevCounter
            }
            if (!current) return@writeTransaction false

            val queries = watchtowerThreatQueries
            val previous = queries.getAlertsByType(type).executeAsList().associateBy { it.cipherId }
            val resolved = previous.keys - alerts.keys
            for (ids in resolved.chunked(READ_BATCH_SIZE)) {
                context.ensureActive()
                queries.deleteAlertsByType(type, ids)
            }
            for ((cipherId, result) in alerts) {
                context.ensureActive()
                val snapshot = snapshotsById.getValue(cipherId)
                val revision = snapshot.key.dataRevCounter
                val old = previous[cipherId]
                if (old?.alertValue != result.value || old?.version != version ||
                    old?.cipherDataRevCounter != revision
                ) {
                    queries.upsert(
                        value = result.value,
                        threat = true,
                        reportedAt = now,
                        version = version,
                        cipherDataRevCounter = revision,
                        cipherId = cipherId,
                        type = type,
                    )
                }
            }
            true
        }
    }

    suspend fun <T> writeBatches(
        items: List<T>,
        resetGeneration: Long,
        write: Database.(T) -> Unit,
    ): Boolean {
        for (batch in items.chunked(WRITE_BATCH_SIZE)) {
            val saved = writeTransaction(resetGeneration) {
                batch.forEach { write(it) }
                true
            }
            if (!saved) return false
            // Yield the shared writer between encrypted transactions.
            delay(WRITE_PAUSE_MS)
        }
        return true
    }

    private suspend fun writeTransaction(
        resetGeneration: Long,
        write: Database.() -> Boolean,
    ): Boolean = databaseManager.mutate(WATCHTOWER_SCAN_TAG) { db ->
        val context = currentCoroutineContext()
        context.ensureActive()
        db.transactionWithResult {
            val saved = resetGeneration == resetState.generation.value && db.write()
            context.ensureActive()
            saved
        }
    }.bind()
}
