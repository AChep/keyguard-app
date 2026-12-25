package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.gpgagent.isCanonical
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeWorkedOut
import com.artemchep.keyguard.provider.nativeaccount.save.nativeAccountIds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal data class CipherSnapshotLoadStats(
    val cipherCount: Int,
    val changedCipherCount: Int,
    val loadedPayloadCount: Int,
    val isFullLoad: Boolean,
)

internal data class CipherSnapshotLoadResult(
    val snapshots: List<CipherSnapshot>,
    val snapshotsByCipherId: Map<String, CipherSnapshot>,
    val stats: CipherSnapshotLoadStats,
)

internal class CipherSnapshotLoader(
    private val dbDispatcher: CoroutineDispatcher,
    private val getPasswordStrength: GetPasswordStrength,
    private val gpgKeyMetadataResolver: GpgKeyMetadataResolver? = null,
    private val logRepository: LogRepository? = null,
    /**
     * The save of what a device works out, for a row of a native account: without it such a
     * row is left as it is, never written here.
     */
    private val nativeAccountSave: NativeAccountSave? = null,
) {
    private companion object {

        // A full payload scan becomes preferable once
        // at least one quarter of the ciphers changed.
        const val FULL_LOAD_CHANGED_RATIO_DENOMINATOR = 4
        // Keep small updates incremental even when the changed-cipher ratio is high.
        const val FULL_LOAD_MIN_CHANGED_CIPHER_COUNT = 64

        // Leave headroom under SQLite's traditional 999 bind-parameter limit.
        const val MAX_INCREMENTAL_CHANGED_CIPHER_COUNT = 900
    }

    suspend fun load(
        db: Database,
        previousSnapshotsByCipherId: Map<String, CipherSnapshot>,
    ): CipherSnapshotLoadResult {
        if (previousSnapshotsByCipherId.isEmpty()) {
            return loadInitial(db)
        }

        val payloadLoad = withContext(dbDispatcher) {
            db.transactionWithResult {
                val keys = db.cipherQueries
                    .getCipherSnapshotKeys()
                    .executeAsList()
                    .map { row ->
                        CipherSnapshotKey(
                            cipherId = row.cipherId,
                            dataRevCounter = row.dataRevCounter,
                        )
                    }
                val changedKeys = keys.filter { key ->
                    previousSnapshotsByCipherId[key.cipherId]?.key != key
                }
                val isFullLoad = shouldLoadAllPayloads(
                    cipherCount = keys.size,
                    changedCipherCount = changedKeys.size,
                )
                val rows: List<LoadedCipherPayload> = when {
                    keys.isEmpty() || changedKeys.isEmpty() -> emptyList()
                    isFullLoad -> db.cipherQueries
                        .getCipherSnapshots(::loadedCipherPayload)
                        .executeAsList()

                    else -> db.cipherQueries
                        .getCipherSnapshotsByIds(
                            cipherIds = changedKeys.map(CipherSnapshotKey::cipherId),
                            mapper = ::loadedCipherPayload,
                        )
                        .executeAsList()
                }
                CipherPayloadLoad(
                    keys = keys,
                    cipherCount = keys.size,
                    changedCipherCount = changedKeys.size,
                    rows = rows,
                    isFullLoad = isFullLoad,
                )
            }
        }

        val canonicalRows = canonicalizeGpgMetadata(db, payloadLoad.rows)
            .shareInlineImages(previousSnapshotsByCipherId.values)
        val loadedPayloadsByKey = canonicalRows
            .associateBy(LoadedCipherPayload::key)
        val nextSnapshotsByCipherId = HashMap<String, CipherSnapshot>(payloadLoad.cipherCount)
        val snapshots = payloadLoad.keys.map { key ->
            val snapshot = previousSnapshotsByCipherId[key.cipherId]
                ?.takeIf { previous -> previous.key == key }
                ?: loadedPayloadsByKey.getValue(key).toSnapshot()
            nextSnapshotsByCipherId[key.cipherId] = snapshot
            snapshot
        }
        return CipherSnapshotLoadResult(
            snapshots = snapshots,
            snapshotsByCipherId = nextSnapshotsByCipherId,
            stats = CipherSnapshotLoadStats(
                cipherCount = payloadLoad.cipherCount,
                changedCipherCount = payloadLoad.changedCipherCount,
                loadedPayloadCount = payloadLoad.rows.size,
                isFullLoad = payloadLoad.isFullLoad,
            ),
        )
    }

    private suspend fun loadInitial(db: Database): CipherSnapshotLoadResult {
        val rows = withContext(dbDispatcher) {
            db.cipherQueries
                .getCipherSnapshots(::loadedCipherPayload)
                .executeAsList()
        }
        val canonicalRows = canonicalizeGpgMetadata(db, rows).shareInlineImages(emptyList())
        val nextSnapshotsByCipherId = HashMap<String, CipherSnapshot>(canonicalRows.size)
        val snapshots = canonicalRows.map { row ->
            row.toSnapshot().also { snapshot ->
                nextSnapshotsByCipherId[row.key.cipherId] = snapshot
            }
        }
        return CipherSnapshotLoadResult(
            snapshots = snapshots,
            snapshotsByCipherId = nextSnapshotsByCipherId,
            stats = CipherSnapshotLoadStats(
                cipherCount = canonicalRows.size,
                changedCipherCount = canonicalRows.size,
                loadedPayloadCount = canonicalRows.size,
                isFullLoad = true,
            ),
        )
    }

    // Bitwarden repeats the same bytes on every item. Pool only the live
    // snapshot's values, so removed images are released without a global cache.
    private fun List<LoadedCipherPayload>.shareInlineImages(
        previous: Collection<CipherSnapshot>,
    ): List<LoadedCipherPayload> {
        if (none { it.data.iconImage?.png != null }) return this
        val images = mutableMapOf<Pair<String, String?>, EntryImage>()
        previous.forEach { snapshot ->
            val cipher = snapshot.cipher
            val image = cipher.iconImage?.takeIf { it.isInline } ?: return@forEach
            images[cipher.accountId to image.png] = image
        }
        return map { row ->
            val image = row.data.iconImage?.takeIf { it.isInline } ?: return@map row
            val shared = images.getOrPut(row.data.accountId to image.png) { image }
            if (shared === image) row else row.copy(data = row.data.copy(iconImage = shared))
        }
    }

    private suspend fun canonicalizeGpgMetadata(
        db: Database,
        rows: List<LoadedCipherPayload>,
    ): List<LoadedCipherPayload> {
        val resolver = gpgKeyMetadataResolver
            ?: return rows.map(::sanitizeGpgMetadata)
        val updates = mutableListOf<GpgMetadataUpdate>()
        val canonicalRows = rows.map { row ->
            val source = row.data
            val gpgKey = source.gpgKey ?: return@map row
            if (gpgKey.metadata?.isCanonical == true) {
                return@map row
            }
            val metadata = runCatchingNonFatal {
                resolver.resolve(
                    privateKeyArmored = gpgKey.privateKeyArmored,
                    publicKeyArmored = gpgKey.publicKeyArmored,
                    fingerprint = gpgKey.fingerprint,
                )?.metadata?.takeIf { it.isCanonical }
            }.getOrElse { e ->
                if (e !is Exception) throw e
                logRepository?.post(
                    tag = "GpgMetadataCanonicalizer",
                    message = "Failed to resolve GPG metadata for '${source.cipherId}': ${e.message}",
                    level = LogLevel.ERROR,
                )
                null
            }
            val canonical = source.copy(
                gpgKey = gpgKey.copy(metadata = metadata),
            )
            if (metadata != null) {
                updates += GpgMetadataUpdate(source, canonical, row.key.dataRevCounter)
            }
            row.copy(data = canonical)
        }
        if (updates.isNotEmpty()) {
            persistCanonicalGpgMetadata(db, updates)
        }
        return canonicalRows
    }

    private fun sanitizeGpgMetadata(row: LoadedCipherPayload): LoadedCipherPayload =
        row.data.gpgKey?.let { gpgKey ->
            if (gpgKey.metadata != null && !gpgKey.metadata.isCanonical) {
                row.copy(
                    data = row.data.copy(gpgKey = gpgKey.copy(metadata = null)),
                )
            } else {
                row
            }
        } ?: row

    private suspend fun persistCanonicalGpgMetadata(
        db: Database,
        allUpdates: List<GpgMetadataUpdate>,
    ) = withContext(dbDispatcher) {
        // A row of a native account is written by the save of what a device
        // works out, under the lock, and dropped if the row moved on since.
        val nativeAccountIds = db.nativeAccountIds(allUpdates.map { it.source.accountId })
        val (nativeUpdates, updates) = allUpdates.partition { it.source.accountId in nativeAccountIds }
        nativeUpdates.forEach { update ->
            val save = nativeAccountSave ?: return@forEach
            val metadata = update.canonical.gpgKey?.metadata ?: return@forEach
            runCatchingNonFatal {
                save.workedOut(
                    accountId = update.source.accountId,
                    workedOut = NativeWorkedOut(
                        cipherId = update.source.cipherId,
                        revision = update.revision,
                        gpgKeyMetadata = metadata,
                    ),
                ).bind()
            }
        }
        if (updates.isEmpty()) {
            return@withContext
        }
        db.cipherQueries.transaction {
            updates.forEach { (source, canonical) ->
                val current = db.cipherQueries
                    .getByCipherId(source.cipherId)
                    .executeAsOneOrNull()
                    ?: return@forEach
                val currentGpgKey = current.data_.gpgKey
                    ?: return@forEach
                if (
                    currentGpgKey.metadata?.isCanonical == true ||
                    currentGpgKey.copy(metadata = null) != source.gpgKey?.copy(metadata = null)
                ) {
                    return@forEach
                }
                db.cipherQueries.insert(
                    cipherId = current.cipherId,
                    accountId = current.accountId,
                    folderId = current.folderId,
                    data = current.data_.copy(gpgKey = canonical.gpgKey),
                    updatedAt = current.updatedAt,
                )
            }
        }
    }

    private fun shouldLoadAllPayloads(
        cipherCount: Int,
        changedCipherCount: Int,
    ): Boolean = when {
        cipherCount == 0 -> false
        changedCipherCount > MAX_INCREMENTAL_CHANGED_CIPHER_COUNT -> true
        changedCipherCount < FULL_LOAD_MIN_CHANGED_CIPHER_COUNT -> false
        else -> changedCipherCount * FULL_LOAD_CHANGED_RATIO_DENOMINATOR >= cipherCount
    }

    private fun loadedCipherPayload(
        cipherId: String,
        data: BitwardenCipher,
        dataRevCounter: Long,
        keptRowId: String?,
    ) = LoadedCipherPayload(
        key = CipherSnapshotKey(
            cipherId = cipherId,
            dataRevCounter = dataRevCounter,
        ),
        data = data,
        isKeptCopy = keptRowId != null,
    )

    private suspend fun LoadedCipherPayload.toSnapshot() = CipherSnapshot(
        cipher = data.toDomain(getPasswordStrength, revision = key.dataRevCounter, isKeptCopy = isKeptCopy),
        key = key,
    )

    private data class CipherPayloadLoad(
        val keys: List<CipherSnapshotKey>,
        val cipherCount: Int,
        val changedCipherCount: Int,
        val rows: List<LoadedCipherPayload>,
        val isFullLoad: Boolean,
    )

    private data class GpgMetadataUpdate(
        val source: BitwardenCipher,
        val canonical: BitwardenCipher,
        /** The revision of the row it was worked out from. */
        val revision: Long,
    )

    private data class LoadedCipherPayload(
        val key: CipherSnapshotKey,
        val data: BitwardenCipher,
        val isKeptCopy: Boolean,
    )
}
