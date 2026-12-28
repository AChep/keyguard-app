package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.model.Password
import kotlin.time.Instant
import kotlinx.io.Sink
import kotlinx.io.Source

sealed interface BackupRepositoryAccess {
    data object OpenOrCreate : BackupRepositoryAccess
    data object CreateNew : BackupRepositoryAccess
    data class Existing(val repoId: String) : BackupRepositoryAccess
}

/**
 * Repository metadata, indexes and snapshot manifests are limited to 64 MiB each
 * after decompression. Larger entries fail the operation before decoding or publication.
 */
@Suppress("TooManyFunctions") // One per object operation, for the runner and the import.
interface BackupRepository {
    /**
     * Upgrades repository metadata and future index writes; preserves existing archives.
     * Callers must exclude other writers.
     */
    suspend fun upgradeEncryption(
        store: BackupObjectStore,
        password: Password,
        expectedRepoId: String? = null,
    )

    suspend fun getOrCreateMetadata(
        store: BackupObjectStore,
        password: Password?,
        nowProvider: () -> Instant,
        repoIdProvider: () -> String,
        access: BackupRepositoryAccess = BackupRepositoryAccess.OpenOrCreate,
    ): BackupRepositoryMetadata

    /**
     * Returns the metadata of the repository in [store], or `null` when it
     * holds none. Unlike [getOrCreateMetadata], never writes.
     *
     * Throws `ZipPasswordException` when the metadata is encrypted and
     * [password] is missing or wrong, `ZipEncryptionRequiredException` when
     * the metadata is not encrypted but a [password] is given, and
     * [IllegalStateException] when this version does not support the
     * repository's format.
     */
    suspend fun readMetadata(
        store: BackupObjectStore,
        password: Password?,
    ): BackupRepositoryMetadata?

    /**
     * Returns the newest generation that has at least one readable index.
     * [metadata] is what [getOrCreateMetadata] or [readMetadata] returned
     * for [store]; it is trusted and not read again.
     * Multiple readable indexes in that generation are returned for merge.
     * Both ZIP and age indexes are supported; age wins for the same index
     * identity, even if that age copy cannot be read.
     *
     * An oversized index stops the read, even if a sibling or an older
     * generation is readable. This includes ZIP entries that exceed the
     * limit before their integrity can be checked.
     *
     * With a [password], throws instead of falling back when a ZIP index is
     * unencrypted, or when indexes exist but none of them can be read.
     */
    suspend fun readIndexes(
        store: BackupObjectStore,
        metadata: BackupRepositoryMetadata,
        password: Password?,
    ): List<BackupIndex>

    /**
     * Prepares [index] without writing to [store]. This rejects an oversized
     * catalog before the runner publishes the snapshot it would reference.
     */
    fun prepareIndexWrite(
        store: BackupObjectStore,
        metadata: BackupRepositoryMetadata,
        password: Password?,
        index: BackupIndex,
    ): BackupIndexWrite

    /** Writes [index] in the format [metadata] selects. */
    suspend fun writeIndex(
        store: BackupObjectStore,
        metadata: BackupRepositoryMetadata,
        password: Password?,
        index: BackupIndex,
    ) = prepareIndexWrite(store, metadata, password, index).publish()

    suspend fun hasBlob(
        store: BackupObjectStore,
        blobPath: String,
    ): Boolean

    suspend fun validateBlob(
        store: BackupObjectStore,
        objectPassword: Password?,
        blobPath: String,
    ): BackupBlobValidationResult

    suspend fun writeBlob(
        store: BackupObjectStore,
        objectPassword: Password?,
        blobPath: String,
        write: suspend (Sink) -> Unit,
    ): Long

    suspend fun writeSnapshot(
        store: BackupObjectStore,
        objectPassword: Password?,
        snapshotId: String,
        manifest: BackupSnapshotManifest,
        vaultJson: String,
    )

    suspend fun listSnapshotIds(
        store: BackupObjectStore,
    ): List<String>

    suspend fun readSnapshotManifest(
        store: BackupObjectStore,
        objectPassword: Password?,
        snapshotId: String,
    ): BackupSnapshotManifest?

    /**
     * Reads the snapshot archive at [snapshotPath], the path an index lists
     * it under: its manifest, then its vault JSON streamed to [readVault].
     * Returns `null` when the archive or either entry is missing.
     *
     * A transient store error reopens the archive and calls [readVault]
     * again, so it must not keep state between calls.
     *
     * [readVault] must not close the source. What it leaves unread is read
     * afterwards, as only an entry read to its end is proven intact.
     */
    suspend fun <T> readSnapshot(
        store: BackupObjectStore,
        objectPassword: Password?,
        snapshotPath: String,
        readVault: suspend (BackupSnapshotManifest, Source) -> T,
    ): T?

    /**
     * Streams the attachment of the blob at [blobPath] to [read]. Returns
     * `null` when the blob is missing. As with [readSnapshot], [read] must
     * leave the source open so the rest of the entry can be verified.
     *
     * A transient store error may restart the read. Set [allowReadReplay]
     * to `false` for a callback with side effects. Then only failures before
     * [read] starts can be retried, even if closing the archive fails.
     */
    suspend fun <T> readBlob(
        store: BackupObjectStore,
        objectPassword: Password?,
        blobPath: String,
        allowReadReplay: Boolean = true,
        read: suspend (Source) -> T,
    ): T?

    suspend fun deleteSnapshot(
        store: BackupObjectStore,
        snapshotId: String,
    )

    suspend fun deleteBlob(
        store: BackupObjectStore,
        blobPath: String,
    )
}

fun interface BackupIndexWrite {
    suspend fun publish()
}

sealed interface BackupBlobValidationResult {
    data object Valid : BackupBlobValidationResult
    data object Invalid : BackupBlobValidationResult
    data object Unavailable : BackupBlobValidationResult
}
