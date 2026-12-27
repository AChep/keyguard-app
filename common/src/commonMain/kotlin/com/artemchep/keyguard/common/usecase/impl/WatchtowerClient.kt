package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.common.usecase.GetBreaches
import com.artemchep.keyguard.common.usecase.GetCipherSnapshots
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.data.GetScanRows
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
        )
        val wholeVaultScans = mutableMapOf<Long, WholeVaultScan>()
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
                    withContext(defaultDispatcher) { scan(storage, request, wholeVaultScans) }
                }.onFailure(::recordException)
            }
            .launchIn(this)
    }

    private suspend fun scan(
        storage: WatchtowerScanStorage,
        request: ScanRequest,
        wholeVaultScans: MutableMap<Long, WholeVaultScan>,
    ) {
        val snapshotsById = request.snapshots.associateBy { it.key.cipherId }
        val scan = ScanInput(
            snapshotsById = snapshotsById,
            snapshotKeys = request.snapshots.map { it.key }.sortedBy { it.cipherId },
            itemRows = storage.readItemRows(snapshotsById.keys),
            resetGeneration = request.resetGeneration,
            now = Clock.System.now(),
        )
        for ((processor, version) in list.zip(request.versions)) {
            if (version != null) {
                currentCoroutineContext().ensureActive()
                val canContinue = runCatchingNonFatal {
                    if (processor.mode == WatchtowerClientMode.ALL) {
                        scanWholeVault(storage, processor, version, scan, wholeVaultScans)
                    } else {
                        scanItems(storage, processor, version, scan)
                    }
                }.onFailure(::recordException).getOrDefault(true)
                if (!canContinue) break
            }
        }
    }

    private suspend fun scanWholeVault(
        storage: WatchtowerScanStorage,
        processor: WatchtowerClientTyped,
        version: String,
        scan: ScanInput,
        wholeVaultScans: MutableMap<Long, WholeVaultScan>,
    ): Boolean {
        val type = processor.type
        val completion = WholeVaultScan(version, scan.snapshotKeys, scan.resetGeneration)
        if (wholeVaultScans[type] == completion) return true

        val applicable = scan.snapshotsById.values.map { it.cipher }.filter(processor::appliesTo)
        val results = processor.processActiveCiphers(applicable)
        val saved = storage.saveWholeVault(type, version, scan.resetGeneration, scan.snapshotsById, results, scan.now)
        if (saved) wholeVaultScans[type] = completion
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
        val rows = scan.itemRows[type].orEmpty().associateBy { it.cipherId }
        val (applicable, excluded) = snapshotsById.values.partition { processor.appliesTo(it.cipher) }
        val obsoleteAlerts = excluded.filter { rows[it.key.cipherId]?.threat == true }
        var canContinue = storage.writeBatches(obsoleteAlerts, scan.resetGeneration) { snapshot ->
            watchtowerThreatQueries.clearInapplicable(snapshot.key.cipherId, type, snapshot.key.dataRevCounter)
        }
        if (!canContinue) return false

        val pending = applicable.filter { snapshot ->
            val row = rows[snapshot.key.cipherId]
            row == null || row.version != version || row.cipherDataRevCounter != snapshot.key.dataRevCounter
        }
        if (pending.isNotEmpty()) {
            logRepository.add(WATCHTOWER_SCAN_TAG, "Processing watchtower alert [$type]: ${pending.size} items")
        }
        val processBatch = processor.newBatchProcessor()
        for (slice in pending.chunked(EVALUATION_BATCH_SIZE)) {
            currentCoroutineContext().ensureActive()
            val results = processActiveCiphers(slice.map { it.cipher }, processBatch)
            canContinue = storage.writeBatches(results, scan.resetGeneration) { result ->
                val snapshot = snapshotsById[result.cipher.id] ?: return@writeBatches
                watchtowerThreatQueries.upsert(
                    value = result.value,
                    threat = result.threat,
                    cipherId = snapshot.key.cipherId,
                    type = type,
                    reportedAt = scan.now,
                    version = version,
                    cipherDataRevCounter = snapshot.key.dataRevCounter,
                )
            }
            if (!canContinue) break
        }
        return canContinue
    }

    private data class ScanInput(
        val snapshotsById: Map<String, CipherSnapshot>,
        val snapshotKeys: List<CipherSnapshotKey>,
        val itemRows: Map<Long, List<GetScanRows>>,
        val resetGeneration: Long,
        val now: Instant,
    )

    private data class WholeVaultScan(
        val version: String,
        val snapshotKeys: List<CipherSnapshotKey>,
        val resetGeneration: Long,
    )

    private data class ScanRequest(
        val snapshots: List<CipherSnapshot>,
        val versions: List<String?>,
        val resetGeneration: Long,
    )
}
