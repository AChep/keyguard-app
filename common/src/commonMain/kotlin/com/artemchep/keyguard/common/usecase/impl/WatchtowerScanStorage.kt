package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.watchtower.WatchtowerSyncToken
import com.artemchep.keyguard.common.service.watchtower.recordWatchtowerReads
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.GetScanRows
import com.artemchep.keyguard.data.WatchtowerThreatQueries
import com.artemchep.keyguard.feature.p2psync.crypto.P2pCrypto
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
    private val crypto: P2pCrypto,
) {
    private companion object {
        const val READ_BATCH_SIZE = 256
        const val WRITE_BATCH_SIZE = 32
        const val WRITE_PAUSE_MS = 10L
    }

    // Load small edits across all checks in one query. When at least half
    // the vault changed, read one check at a time to bound the live set
    // and avoid looking up each changed ID separately.
    suspend fun preloadItemRows(
        cipherIds: Set<String>,
        vaultSize: Int,
    ): Map<Long, List<GetScanRows>>? = withContext(dispatcher) {
        if (itemTypes.isEmpty()) return@withContext emptyMap()
        if (cipherIds.size > READ_BATCH_SIZE && cipherIds.size >= vaultSize / 2) return@withContext null
        val rows = mutableMapOf<Long, MutableList<GetScanRows>>()
        for (ids in cipherIds.chunked(READ_BATCH_SIZE)) {
            yield()
            db.watchtowerThreatQueries.getScanRows(ids, itemTypes).executeAsList().groupByTo(rows) { it.type }
        }
        rows
    }

    suspend fun readReportRevisions(
        type: Long,
        version: String,
    ): Map<String, Long> = withContext(dispatcher) {
        db.watchtowerThreatQueries.getReportRevisions(version = version, type = type)
            .executeAsList()
            .associateBy({ it.cipherId }) { it.reportRevision }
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
            val queries = watchtowerThreatQueries
            val previous = queries.getAlertsByType(type).executeAsList().associateBy { it.cipherId }
            // No rows to change, so there are no writes to guard against stale revisions.
            if (alerts.isEmpty() && previous.isEmpty()) return@writeTransaction true

            val keys = cipherQueries.getCipherSnapshotKeys().executeAsList()
            val current = keys.size == snapshotsById.size && keys.all { row ->
                snapshotsById[row.cipherId]?.key?.dataRevCounter == row.dataRevCounter
            }
            if (!current) return@writeTransaction false

            val resolved = previous.keys - alerts.keys
            for (ids in resolved.chunked(READ_BATCH_SIZE)) {
                context.ensureActive()
                queries.deleteAlertsByType(type, ids)
            }
            val writer = ReportWriter(this, type, version, now)
            for ((cipherId, result) in alerts) {
                context.ensureActive()
                val snapshot = snapshotsById.getValue(cipherId)
                val revision = snapshot.key.dataRevCounter
                val old = previous[cipherId]
                if (old?.alertValue != result.value || old?.version != version ||
                    old.cipherDataRevCounter != revision
                ) {
                    writer.save(snapshot.key, result, previouslyReported = old != null)
                }
            }
            writer.recordReads()
            true
        }
    }

    suspend fun saveItems(
        results: List<WatchtowerClientResult>,
        snapshots: Map<String, CipherSnapshot>,
        reported: Set<String>,
        type: Long,
        version: String,
        now: Instant,
        generation: Long,
    ): Boolean = writeChunks(results, generation) { batch ->
        val writer = ReportWriter(this, type, version, now)
        for (result in batch) {
            val key = snapshots[result.cipher.id]?.key ?: continue
            writer.save(key, result, previouslyReported = key.cipherId in reported)
        }
        writer.recordReads()
    }

    // The reports of one check, within one transaction. An existing alert can
    // get its token here after it was read: share that read with linked devices.
    private inner class ReportWriter(
        private val database: Database,
        private val type: Long,
        private val version: String,
        private val now: Instant,
    ) {
        private val tokens by lazy { WatchtowerSyncToken.forLink(database, crypto) }
        private val updated = mutableListOf<String>()

        fun save(
            key: CipherSnapshotKey,
            result: WatchtowerClientResult,
            previouslyReported: Boolean,
        ) {
            val token = if (result.threat) tokens?.of(result.cipher.service.remote?.id, type, result.value) else null
            database.watchtowerThreatQueries.saveReport(
                key = key,
                previouslyReported = previouslyReported,
                value = result.value,
                threat = result.threat,
                type = type,
                reportedAt = now,
                version = version,
                syncToken = token,
            )
            if (previouslyReported && !token.isNullOrEmpty()) updated += key.cipherId
        }

        fun recordReads() = updated.chunked(READ_BATCH_SIZE).forEach { ids ->
            database.recordWatchtowerReads(ids, now.toEpochMilliseconds())
        }
    }

    suspend fun <T> writeBatches(
        items: List<T>,
        resetGeneration: Long,
        write: Database.(T) -> Unit,
    ): Boolean = writeChunks(items, resetGeneration) { batch -> batch.forEach { write(it) } }

    private suspend fun <T> writeChunks(
        items: List<T>,
        resetGeneration: Long,
        write: Database.(List<T>) -> Unit,
    ): Boolean {
        for (batch in items.chunked(WRITE_BATCH_SIZE)) {
            val saved = writeTransaction(resetGeneration) {
                write(batch)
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

// The caller holds the batch transaction. Try the likely write first, but
// treat the earlier read as a hint only. Both statements check the live
// cipher revision, even when a row disappeared or was added in the meantime.
internal fun WatchtowerThreatQueries.saveReport(
    key: CipherSnapshotKey,
    previouslyReported: Boolean,
    type: Long,
    value: String?,
    threat: Boolean,
    reportedAt: Instant,
    version: String,
    syncToken: String? = null,
) {
    fun insert() = insertIfMissing(
        cipherId = key.cipherId,
        type = type,
        value = value,
        threat = threat,
        reportedAt = reportedAt,
        version = version,
        cipherDataRevCounter = key.dataRevCounter,
        syncToken = syncToken,
    ).value
    fun update() = updateIfChanged(
        cipherId = key.cipherId,
        type = type,
        value = value,
        threat = threat,
        reportedAt = reportedAt,
        version = version,
        cipherDataRevCounter = key.dataRevCounter,
        syncToken = syncToken,
    ).value
    if (previouslyReported) {
        if (update() == 0L) insert()
    } else if (insert() == 0L) {
        update()
    }
}
