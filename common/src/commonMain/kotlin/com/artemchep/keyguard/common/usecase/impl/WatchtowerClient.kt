package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.common.usecase.GetBreaches
import com.artemchep.keyguard.common.usecase.GetCipherSnapshots
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.data.GetScanRows
import com.artemchep.keyguard.feature.p2psync.crypto.P2pCrypto
import com.artemchep.keyguard.platform.recordException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val WATCHTOWER_SCAN_TAG = "WatchtowerAlertClient"
internal const val WATCHTOWER_SCAN_DEBOUNCE_MS = 1_000L

internal class WatchtowerClient(
    private val getBreaches: GetBreaches,
    private val getCipherSnapshots: GetCipherSnapshots,
    private val databaseManager: VaultDatabaseManager,
    private val logRepository: LogRepository,
    private val syncSupervisor: SupervisorRead,
    private val resetState: WatchtowerResetState,
    private val crypto: P2pCrypto,
    private val list: List<WatchtowerClientTyped>,
    private val defaultDispatcher: CoroutineDispatcher,
    private val dbDispatcher: CoroutineDispatcher,
    private val controlDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val debounceMs: Long = WATCHTOWER_SCAN_DEBOUNCE_MS,
) {
    private companion object {
        const val EVALUATION_BATCH_SIZE = 128
    }

    fun launch(scope: CoroutineScope) = scope.launch(controlDispatcher) {
        // Breach refresh can invalidate a processor without touching the vault's ciphers.
        launch(defaultDispatcher) { getBreaches(true).attempt().bind() }
        if (list.isEmpty()) return@launch

        val db = databaseManager.get().bind()
        val storage = WatchtowerScanStorage(
            db = db,
            databaseManager = databaseManager,
            dispatcher = dbDispatcher,
            itemTypes = list.filter { it.mode == WatchtowerClientMode.CHANGED_ONLY }.map { it.type },
            resetState = resetState,
            crypto = crypto,
        )
        val wholeVaultScans = mutableMapOf<Long, WholeVaultScan>()
        var completedItems: ItemScan? = null
        val allowed = syncSupervisor.get(AccountTask.SYNC).watchtowerProcessingAllowedFlow()
        val versions = combine(list.map { processor ->
            processor.version()
                .map<String, String?> { it }
                .onStart { emit(null) }
                .catch { error ->
                    error.throwIfFatalOrCancellation()
                    recordException(error)
                }
        }) { it.toList() }.distinctUntilChanged()
        combine(getCipherSnapshots(), versions, resetState.generation, ::ScanRequest)
            .mapLatestWhenAllowed(allowedFlow = allowed, debounceMs = debounceMs) { request ->
                // Keep collecting invalidations while a check occupies the scan dispatcher.
                runCatchingNonFatal {
                    val previous = completedItems
                    // A partial scan may have replaced results, even if the
                    // old processor versions become current again.
                    completedItems = null
                    completedItems = withContext(defaultDispatcher) {
                        scan(storage, request, wholeVaultScans, previous)
                    }
                }.onFailure(::recordException)
            }
            .launchIn(this)
    }

    private suspend fun scan(
        storage: WatchtowerScanStorage,
        request: ScanRequest,
        wholeVaultScans: MutableMap<Long, WholeVaultScan>,
        previous: ItemScan?,
    ): ItemScan? {
        val snapshotsById = request.snapshots.associateBy { it.key.cipherId }
        val snapshotKeys = snapshotsById.values.map(CipherSnapshot::key)
        // The snapshot loader reuses the key object of an unchanged cipher.
        // Reuse only completed scans from this generation. A change of
        // version invalidates just that processor, even during a local edit.
        val valid = previous?.takeIf { it.resetGeneration == request.resetGeneration }
        val items = valid?.changedItems(snapshotsById) ?: snapshotsById
        val scan = ScanInput(
            snapshotsById = snapshotsById,
            snapshotKeys = snapshotKeys,
            itemSnapshots = items.values,
            itemRows = storage.preloadItemRows(items.keys, vaultSize = snapshotsById.size),
            resetGeneration = request.resetGeneration,
            now = Clock.System.now(),
        )
        var completed = true
        for ((index, processor) in list.withIndex()) {
            val version = request.versions[index] ?: continue
            currentCoroutineContext().ensureActive()
            val canContinue = runCatchingNonFatal {
                if (processor.mode == WatchtowerClientMode.ALL) {
                    scanWholeVault(storage, processor, version, scan, wholeVaultScans)
                } else {
                    val input = if (valid?.versions?.get(index) == version) scan else scan.forFullScan()
                    input.itemSnapshots.isEmpty() || scanItems(storage, processor, version, input)
                }
            }.onFailure {
                completed = false
                recordException(it)
            }.getOrDefault(true)
            if (!canContinue) return null
        }
        return if (completed) ItemScan(request.versions, snapshotKeys, request.resetGeneration) else null
    }

    private suspend fun scanWholeVault(
        storage: WatchtowerScanStorage,
        processor: WatchtowerClientTyped,
        version: String,
        scan: ScanInput,
        wholeVaultScans: MutableMap<Long, WholeVaultScan>,
    ): Boolean {
        val type = processor.type
        if (wholeVaultScans[type]?.matches(version, scan) == true) return true

        val applicable = scan.snapshotsById.values.mapNotNull { it.cipher.takeIf(processor::appliesTo) }
        val results = processor.processActiveCiphers(applicable)
        // A cancelled writer can lose its return value after committing.
        // Never let a previous completion stand in for that unknown state.
        wholeVaultScans.remove(type)
        val saved = storage.saveWholeVault(type, version, scan.resetGeneration, scan.snapshotsById, results, scan.now)
        if (saved) wholeVaultScans[type] = WholeVaultScan(version, scan.snapshotKeys, scan.resetGeneration)
        return saved
    }

    private suspend fun scanItems(
        storage: WatchtowerScanStorage,
        processor: WatchtowerClientTyped,
        version: String,
        scan: ScanInput,
    ): Boolean {
        val type = processor.type
        val snapshotsById = scan.snapshotsById
        // An absent key means no report. A report from another version
        // must remain present for cleanup but cannot match a live revision.
        val rows = if (scan.itemRows == null) {
            storage.readReportRevisions(type, version)
        } else {
            scan.itemRows[type].orEmpty()
                .associateBy({ it.cipherId }) { row -> row.cipherDataRevCounter.takeIf { row.version == version } }
        }
        val pending = mutableListOf<DSecret>()
        val obsolete = mutableListOf<CipherSnapshotKey>()
        for (snapshot in scan.itemSnapshots) {
            val key = snapshot.key
            if (!processor.appliesTo(snapshot.cipher)) {
                // Clean reports can also hold the previous value of a removed field.
                if (key.cipherId in rows) obsolete += key
            } else if (rows[key.cipherId] != key.dataRevCounter) {
                pending += snapshot.cipher
            }
        }
        var saved = clearInapplicable(storage, type, obsolete, scan.resetGeneration)
        if (!saved || pending.isEmpty()) return saved

        logRepository.add(WATCHTOWER_SCAN_TAG, "Processing watchtower alert [$type]: ${pending.size} items")
        val processBatch = processor.newBatchProcessor()
        for (start in pending.indices step EVALUATION_BATCH_SIZE) {
            currentCoroutineContext().ensureActive()
            val slice = pending.subList(start, minOf(start + EVALUATION_BATCH_SIZE, pending.size))
            val results = processActiveCiphers(slice, processBatch)
            saved = storage.saveItems(
                results = results,
                snapshots = snapshotsById,
                reported = rows.keys,
                type = type,
                version = version,
                now = scan.now,
                generation = scan.resetGeneration,
            )
            if (!saved) break
        }
        return saved
    }

    // Most ciphers have the same revision after import. Keep both the
    // statement size and the number of rows per transaction bounded.
    private suspend fun clearInapplicable(
        storage: WatchtowerScanStorage,
        type: Long,
        obsolete: List<CipherSnapshotKey>,
        resetGeneration: Long,
    ): Boolean {
        for (batch in obsolete.chunked(EVALUATION_BATCH_SIZE)) {
            val groups = batch.groupBy(CipherSnapshotKey::dataRevCounter, CipherSnapshotKey::cipherId)
            val saved = storage.writeBatches(groups.entries.toList(), resetGeneration) { (revision, ids) ->
                watchtowerThreatQueries.clearInapplicable(type, revision, ids)
            }
            if (!saved) return false
        }
        return true
    }

    private data class ScanInput(
        val snapshotsById: Map<String, CipherSnapshot>,
        val snapshotKeys: List<CipherSnapshotKey>,
        val itemSnapshots: Collection<CipherSnapshot>,
        val itemRows: Map<Long, List<GetScanRows>>?,
        val resetGeneration: Long,
        val now: Instant,
    ) {
        fun forFullScan(): ScanInput = if (itemSnapshots.size == snapshotsById.size) {
            this
        } else {
            copy(itemSnapshots = snapshotsById.values, itemRows = null)
        }
    }

    private data class ItemScan(
        val versions: List<String?>,
        val snapshotKeys: List<CipherSnapshotKey>,
        val resetGeneration: Long,
    ) {
        fun changedItems(snapshots: Map<String, CipherSnapshot>): Map<String, CipherSnapshot> {
            // Snapshot rows normally stay in ID order. Only build an index
            // when an insertion, removal or reorder shifts their positions.
            val byId by lazy(LazyThreadSafetyMode.NONE) { snapshotKeys.associateBy(CipherSnapshotKey::cipherId) }
            var index = 0
            return snapshots.filter { (id, snapshot) ->
                val old = snapshotKeys.getOrNull(index++)
                val previous = if (old?.cipherId == id) old else byId[id]
                previous !== snapshot.key
            }
        }
    }

    private class WholeVaultScan(
        private val version: String,
        private val snapshotKeys: List<CipherSnapshotKey>,
        private val resetGeneration: Long,
    ) {
        fun matches(version: String, scan: ScanInput): Boolean =
            this.version == version &&
                resetGeneration == scan.resetGeneration &&
                snapshotKeys.size == scan.snapshotKeys.size &&
                snapshotKeys.all { key -> scan.snapshotsById[key.cipherId]?.key === key }
    }

    private data class ScanRequest(
        val snapshots: List<CipherSnapshot>,
        val versions: List<String?>,
        val resetGeneration: Long,
    )
}
