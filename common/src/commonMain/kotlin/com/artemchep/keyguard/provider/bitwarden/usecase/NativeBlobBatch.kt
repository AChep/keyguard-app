package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeSealedBlob
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.io.Source

/** Owns the files of one write until the transaction that lists them commits. */
internal class NativeBlobBatch(private val blobs: NativeBlobStore) {
    // A backup may deliver several files concurrently. Register each blob before
    // returning it to the source, which may still fail while closing the stream.
    private val owned = MutableStateFlow(persistentListOf<NativeSealedBlob>())

    val firstUnreleased: NativeSealedBlob? get() = owned.value.firstOrNull()

    suspend fun seal(
        accountId: String,
        source: Source,
    ): NativeSealedBlob = blobs.seal(accountId, source).also(::track)

    suspend fun reseal(
        accountId: String,
        id: Id,
        key: ByteArray,
    ): NativeSealedBlob = blobs.reseal(accountId, id, key).also(::track)

    private fun track(blob: NativeSealedBlob) {
        owned.update { it.adding(blob) }
    }

    fun release() {
        val committed = owned.getAndUpdate { persistentListOf() }
        blobs.release(committed)
        committed.forEach { it.fileKey.fill(0) }
    }

    suspend fun <T> discardUnreleased(block: suspend () -> T): T = try {
        block()
    } finally {
        // Discard checks for committed references in case a listener prevented release.
        val remaining = owned.getAndUpdate { persistentListOf() }
        if (remaining.isNotEmpty()) blobs.discard(remaining)
    }
}
