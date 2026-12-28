package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.util.RetryPolicy
import com.artemchep.keyguard.common.util.retryWithPolicy
import com.artemchep.keyguard.crypto.PrivateTemporaryDirProvider
import com.artemchep.keyguard.util.age.AgeSecret
import com.artemchep.keyguard.util.io.SourceTooLargeException
import com.artemchep.keyguard.util.zip.ZipEntry
import com.artemchep.keyguard.util.zip.ZipEncryptionRequiredException
import com.artemchep.keyguard.util.zip.ZipPasswordException
import com.artemchep.keyguard.util.zip.ZipReader
import com.artemchep.keyguard.util.zip.ZipReaderEntry
import com.artemchep.keyguard.util.zip.ZipService
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.discardingSink
import kotlinx.serialization.json.Json

class BackupRepositoryZipImpl internal constructor(
    private val json: Json,
    private val zipService: ZipService,
    private val temporaryDirProvider: PrivateTemporaryDirProvider,
    /** The secret that protects the age metadata of a repository with this password. */
    private val ageSecretOf: (Password?) -> AgeSecret? = { password -> password.toAgeSecret() },
    private val maxMetadataBytes: Long = BACKUP_METADATA_MAX_BYTES,
) : BackupRepository {
    companion object {
        private const val INDEXES_DIR = "indexes"
        private const val SNAPSHOTS_DIR = "snapshots"

        private const val INDEX_ENTRY = "index.json"
        private const val MANIFEST_ENTRY = "manifest.json"
        private const val VAULT_ENTRY = "vault.json"
        private const val BLOB_ENTRY = "attachment.bin"

        private val INDEX_GENERATION_FILE_REGEX = Regex("""(\d{20})-(.+)\.zip""")
    }

    override suspend fun getOrCreateMetadata(
        store: BackupObjectStore,
        password: Password?,
        nowProvider: () -> Instant,
        repoIdProvider: () -> String,
        access: BackupRepositoryAccess,
    ): BackupRepositoryMetadata {
        requireNoPendingEncryptionUpgrade(store)
        val existing = readMetadata(store, password)
        access.validate(store, existing)
        if (existing != null) {
            validateBackupRepositoryMetadata(
                metadata = existing,
                password = password,
            )
            if (existing.isAge) {
                writeCompatibilityMarker(store, existing, access = access)
            }
            return existing
        }

        val now = nowProvider()
        val repoId = repoIdProvider()
        val metadata = BackupRepositoryMetadata(
            repoId = repoId,
            createdAt = now,
            features = backupRepositoryFeatures(password),
            crypto = backupRepositoryCrypto(password),
        ).let { if (password.isNullOrEmpty()) it else it.withAgeEncryption(newBackupIndexKey()) }
        try {
            writeZip(
                store = store,
                key = objectKey(metadata.layout.repo),
                mode = BackupWriteMode.Create,
                password = password,
                entries = listOf(
                    metadataEntry(
                        name = BACKUP_REPO_ENTRY,
                        text = json.encodeToString(metadata),
                        maxBytes = maxMetadataBytes,
                    ),
                ),
            )
        } catch (e: BackupObjectStoreException.AlreadyExists) {
            if (access == BackupRepositoryAccess.CreateNew) throw BackupDestinationException.Changed()
            val raced = readMetadata(store, password) ?: throw e
            validateBackupRepositoryMetadata(
                metadata = raced,
                password = password,
            )
            return raced
        }
        require(readMetadata(store, password) == metadata) { "Failed to verify backup metadata." }
        if (metadata.isAge) writeCompatibilityMarker(store, metadata, access = access)
        return metadata
    }

    override suspend fun readMetadata(
        store: BackupObjectStore,
        password: Password?,
    ): BackupRepositoryMetadata? {
        // Read each candidate without a lookup first: a missing object reads
        // as null. An existing repo.zip.age is authoritative; a damaged one,
        // or one without metadata, fails instead of falling back to repo.zip.
        val ageText = readZipTextOrNull(
            store = store,
            key = objectKey(BACKUP_AGE_REPO_FILE),
            password = password,
            ageSecret = ageSecretOf(password),
            entryName = BACKUP_REPO_ENTRY,
            stat = false,
            requireEntry = true,
        )
        val text = ageText ?: readZipTextOrNull(
            store = store,
            key = objectKey(BACKUP_REPO_FILE),
            password = password,
            ageSecret = null,
            entryName = BACKUP_REPO_ENTRY,
            stat = false,
        ) ?: return null
        val metadata = json.decodeFromString<BackupRepositoryMetadata>(text)
        check((ageText != null) == metadata.isAge) {
            "Backup metadata format does not match its archive."
        }
        // No password-mode check: the archive has already opened with this
        // password, which is all a reader needs.
        validateBackupRepositoryFormat(metadata)
        return metadata
    }

    override suspend fun readIndexes(
        store: BackupObjectStore,
        metadata: BackupRepositoryMetadata,
        password: Password?,
    ): List<BackupIndex> {
        val keysByGeneration = listIndexGenerationKeys(store)
            .groupBy { it.generation }
        /*
         * This is intentionally an authoritative newest-generation read, not a
         * full cross-generation DAG scan. Retention may publish a second, newer
         * index generation after a backup index to record pruned snapshots and
         * blobs. Once any readable index exists in that newer generation, older
         * generations stay ignored so stale heads cannot resurrect data that
         * retention already dropped.
         *
         * Accepted risks:
         * - A concurrent backup that started from an older head can later publish
         *   a lower-generation index. It will be permanently ignored instead of
         *   merged.
         * - Multi-writer conflict resolution is best-effort; generation order is
         *   the authority.
         */
        val indexIdentity = metadata.indexIdentity
        keysByGeneration.values.forEach { generationKeys ->
            val indexes = generationKeys
                .mapNotNull { generationKey ->
                    readIndexAtKey(
                        store = store,
                        password = password,
                        indexIdentity = indexIdentity,
                        key = generationKey.key,
                    )?.takeIf { index ->
                        index.generation == generationKey.generation && index.indexId == generationKey.indexId
                    }
                }
            if (indexes.isNotEmpty()) {
                return indexes
            }
        }
        check(password.isNullOrEmpty() || keysByGeneration.isEmpty()) {
            "No authenticated backup index could be read."
        }
        return emptyList()
    }

    override fun prepareIndexWrite(
        store: BackupObjectStore,
        metadata: BackupRepositoryMetadata,
        password: Password?,
        index: BackupIndex,
    ): BackupIndexWrite {
        require(index.generation >= 0L) {
            "Backup index generation must not be negative."
        }
        require(index.indexId.isNotBlank()) {
            "Backup index id must not be blank."
        }
        val key = indexGenerationKey(index, metadata.isAge)
        val indexIdentity = metadata.indexIdentity
        val entry = metadataEntry(INDEX_ENTRY, json.encodeToString(index), maxMetadataBytes)
        return BackupIndexWrite {
            requireNoPendingEncryptionUpgrade(store)
            writeZip(
                store = store,
                key = key,
                mode = BackupWriteMode.Create,
                password = password,
                ageSecret = indexIdentity,
                entries = listOf(entry),
            )
            require(readIndexAtKey(store, password, indexIdentity, key) == index) {
                "Failed to verify backup index '${key.value}' after writing."
            }
        }
    }

    override suspend fun hasBlob(
        store: BackupObjectStore,
        blobPath: String,
    ): Boolean = store.stat(objectKey(blobPath)) != null

    override suspend fun validateBlob(
        store: BackupObjectStore,
        objectPassword: Password?,
        blobPath: String,
    ): BackupBlobValidationResult = try {
        val key = objectKey(blobPath)
        if (store.stat(key) != null) {
            val readable = zipContainsReadableEntry(
                store = store,
                key = key,
                password = objectPassword,
                entryName = BLOB_ENTRY,
            )
            if (readable) {
                BackupBlobValidationResult.Valid
            } else {
                BackupBlobValidationResult.Invalid
            }
        } else {
            BackupBlobValidationResult.Invalid
        }
    } catch (_: BackupObjectStoreException.NotFound) {
        BackupBlobValidationResult.Invalid
    } catch (_: BackupObjectStoreException.Transient) {
        BackupBlobValidationResult.Unavailable
    } catch (e: BackupObjectStoreException) {
        throw e
    } catch (e: Exception) {
        e.throwIfFatalOrCancellation()
        BackupBlobValidationResult.Invalid
    }

    override suspend fun writeBlob(
        store: BackupObjectStore,
        objectPassword: Password?,
        blobPath: String,
        write: suspend (Sink) -> Unit,
    ): Long {
        val key = objectKey(blobPath)
        readBlobInfoOrNull(
            store = store,
            key = key,
            password = objectPassword,
        )?.let { existing ->
            return existing.size ?: 0L
        }

        val info = try {
            writeZip(
                store = store,
                key = key,
                mode = BackupWriteMode.Create,
                password = objectPassword,
                entries = listOf(
                    ZipEntry(
                        name = BLOB_ENTRY,
                        data = ZipEntry.Data.Out(write),
                    ),
                ),
            )
        } catch (e: BackupObjectStoreException.AlreadyExists) {
            readBlobInfoOrNull(
                store = store,
                key = key,
                password = objectPassword,
            ) ?: throw e
        }
        return info.size ?: 0L
    }

    override suspend fun writeSnapshot(
        store: BackupObjectStore,
        objectPassword: Password?,
        snapshotId: String,
        manifest: BackupSnapshotManifest,
        vaultJson: String,
    ) {
        try {
            writeZip(
                store = store,
                key = snapshotKey(snapshotId),
                mode = BackupWriteMode.Create,
                password = objectPassword,
                entries = listOf(
                    metadataEntry(
                        name = MANIFEST_ENTRY,
                        text = json.encodeToString(manifest),
                        maxBytes = maxMetadataBytes,
                    ),
                    textEntry(
                        name = VAULT_ENTRY,
                        text = vaultJson,
                    ),
                ),
            )
        } catch (e: BackupObjectStoreException.AlreadyExists) {
            if (readSnapshotManifest(store, objectPassword, snapshotId) == manifest) {
                return
            }
            throw e
        }
        require(readSnapshotManifest(store, objectPassword, snapshotId) == manifest) {
            "Failed to verify backup snapshot '$snapshotId' after writing."
        }
    }

    override suspend fun listSnapshotIds(
        store: BackupObjectStore,
    ): List<String> = store
        .listAll(BackupObjectKeyPrefix("$SNAPSHOTS_DIR/"))
        .mapNotNull { info ->
            val relative = info.key.value.removePrefix("$SNAPSHOTS_DIR/")
            if (relative.contains('/') || !relative.endsWith(".zip")) {
                return@mapNotNull null
            }
            relative.removeSuffix(".zip")
        }

    override suspend fun readSnapshotManifest(
        store: BackupObjectStore,
        objectPassword: Password?,
        snapshotId: String,
    ): BackupSnapshotManifest? = readZipJsonOrNull(
        store = store,
        key = snapshotKey(snapshotId),
        password = objectPassword,
        entryName = MANIFEST_ENTRY,
    )

    override suspend fun <T> readSnapshot(
        store: BackupObjectStore,
        objectPassword: Password?,
        snapshotPath: String,
        readVault: suspend (BackupSnapshotManifest, Source) -> T,
    ): T? = readZipOrNull(
        store = store,
        key = objectKey(snapshotPath),
        password = objectPassword,
        // The read finds a missing snapshot too, and unlike a lookup it is
        // retried on a transient error.
        stat = false,
    ) { entries ->
        var manifest: BackupSnapshotManifest? = null
        entries.forEach { entry ->
            when (entry.name) {
                MANIFEST_ENTRY -> {
                    manifest = json.decodeFromString(entry.readMetadataText(maxMetadataBytes))
                }

                // The writer puts the manifest first, and an entry is only
                // readable while it is the current one.
                VAULT_ENTRY -> {
                    val snapshotManifest = manifest
                        ?: return@readZipOrNull null
                    return@readZipOrNull entry.readToEnd { source ->
                        readVault(snapshotManifest, source)
                    }
                }
            }
        }
        null
    }

    override suspend fun <T> readBlob(
        store: BackupObjectStore,
        objectPassword: Password?,
        blobPath: String,
        allowReadReplay: Boolean,
        read: suspend (Source) -> T,
    ): T? {
        var readStarted = false
        return readZipOrNull(
            store = store,
            key = objectKey(blobPath),
            password = objectPassword,
            // An import reads blobs by the hundred, so it learns that one is
            // missing from the read alone, saving a request per blob.
            stat = false,
            canRetry = { allowReadReplay || !readStarted },
        ) { entries ->
            val entry = entries
                .firstOrNull { entry -> entry.name == BLOB_ENTRY }
                ?: return@readZipOrNull null
            entry.readToEnd { source ->
                readStarted = true
                read(source)
            }
        }
    }

    override suspend fun deleteSnapshot(
        store: BackupObjectStore,
        snapshotId: String,
    ) {
        store.delete(snapshotKey(snapshotId))
    }

    override suspend fun deleteBlob(
        store: BackupObjectStore,
        blobPath: String,
    ) {
        store.delete(objectKey(blobPath))
    }

    private suspend inline fun <reified T> readZipJsonOrNull(
        store: BackupObjectStore,
        key: BackupObjectKey,
        password: Password?,
        entryName: String,
        ageSecret: AgeSecret? = ageSecretOf(password),
        stat: Boolean = true,
    ): T? {
        val text = readZipTextOrNull(
            store = store,
            key = key,
            password = password,
            ageSecret = ageSecret,
            entryName = entryName,
            stat = stat,
        ) ?: return null
        return json.decodeFromString(text)
    }

    @Suppress("LongParameterList")
    private suspend fun readZipTextOrNull(
        store: BackupObjectStore,
        key: BackupObjectKey,
        password: Password?,
        ageSecret: AgeSecret?,
        entryName: String,
        stat: Boolean = true,
        /** Whether an existing archive without [entryName] is an error rather than `null`. */
        requireEntry: Boolean = false,
    ): String? = readZipOrNull(
        store = store,
        key = key,
        password = password,
        ageSecret = ageSecret,
        stat = stat,
    ) { entries ->
        val text = entries
            .firstOrNull { entry -> entry.name == entryName }
            ?.readMetadataText(maxMetadataBytes)
        check(text != null || !requireEntry) { "The backup metadata entry '$entryName' is missing." }
        text
    }

    /**
     * Opens the archive at [key] and hands its entries to [block], or
     * returns `null` when there is no such object.
     */
    private suspend fun <T> readZipOrNull(
        store: BackupObjectStore,
        key: BackupObjectKey,
        password: Password?,
        ageSecret: AgeSecret? = ageSecretOf(password),
        /**
         * Whether to look the object up before reading it. Not needed to
         * find a missing one: [BackupObjectStore.read] reports that too.
         * The lookup is not retried.
         */
        stat: Boolean = true,
        canRetry: () -> Boolean = { true },
        block: suspend (Sequence<ZipReaderEntry>) -> T?,
    ): T? {
        if (stat && store.stat(key) == null) {
            return null
        }

        return retryTransientObjectRead(canRetry) {
            val source = try {
                store.read(key)
            } catch (_: BackupObjectStoreException.NotFound) {
                return@retryTransientObjectRead null
            }
            openBackupArchive(
                key = key,
                source = source,
                password = password,
                temporaryDirProvider = temporaryDirProvider,
                ageSecret = ageSecret,
            ).use { reader ->
                block(reader.entries())
            }
        }
    }

    /**
     * Hands the entry's bytes to [block], then reads what it left unread:
     * only an entry read to its end is proven to decrypt and inflate, so a
     * damaged one fails even when [block] stopped early.
     */
    private inline fun <T> ZipReaderEntry.readToEnd(
        block: (Source) -> T,
    ): T = block(source).also {
        source.transferTo(discardingSink())
    }

    private suspend fun readIndexAtKey(
        store: BackupObjectStore,
        password: Password?,
        indexIdentity: AgeSecret?,
        key: BackupObjectKey,
    ): BackupIndex? = readZipJsonOrNullCatching(
        store = store,
        key = key,
        password = password,
        ageSecret = indexIdentity,
        entryName = INDEX_ENTRY,
    )

    private suspend fun listIndexGenerationKeys(
        store: BackupObjectStore,
    ): List<IndexGenerationKey> = store
        .listAll(BackupObjectKeyPrefix("$INDEXES_DIR/"))
        .mapNotNull { info ->
            val relative = info.key.value.removePrefix("$INDEXES_DIR/")
            if (relative.contains('/')) {
                return@mapNotNull null
            }
            val match = INDEX_GENERATION_FILE_REGEX.matchEntire(relative.removeSuffix(AGE_SUFFIX))
                ?: return@mapNotNull null
            val generation = match.groupValues[1].toLongOrNull()
                ?: return@mapNotNull null
            IndexGenerationKey(
                key = info.key,
                generation = generation,
                indexId = match.groupValues[2],
            )
        }
        .sortedWith(
            compareByDescending<IndexGenerationKey> { it.generation }
                .thenByDescending { it.key.value.removeSuffix(AGE_SUFFIX) }
                .thenByDescending { it.key.isAge },
        )
        // Select the authoritative copy before reading. A corrupt age copy
        // must never cause a downgrade to its legacy ZIP twin.
        .distinctBy { it.generation to it.indexId }

    private suspend inline fun <reified T> readZipJsonOrNullCatching(
        store: BackupObjectStore,
        key: BackupObjectKey,
        password: Password?,
        ageSecret: AgeSecret?,
        entryName: String,
    ): T? = try {
        readZipJsonOrNull(
            store = store,
            key = key,
            password = password,
            ageSecret = ageSecret,
            entryName = entryName,
        )
    } catch (e: SourceTooLargeException) {
        // We cannot tell whether the skipped index was valid. Retention needs the complete catalog.
        throw e
    } catch (e: ZipEncryptionRequiredException) {
        // An encryption downgrade must stop the backup before it can publish a
        // replacement catalog or apply retention using unauthenticated data.
        throw e
    } catch (_: BackupObjectStoreException.NotFound) {
        null
    } catch (e: BackupObjectStoreException) {
        throw e
    } catch (e: Exception) {
        e.throwIfFatalOrCancellation()
        null
    }

    private suspend fun writeZip(
        store: BackupObjectStore,
        key: BackupObjectKey,
        mode: BackupWriteMode,
        password: Password?,
        entries: List<ZipEntry>,
        ageSecret: AgeSecret? = ageSecretOf(password),
    ): BackupObjectInfo = store.writeBackupArchive(zipService, key, mode, password, entries, ageSecret)

    private suspend fun readBlobInfoOrNull(
        store: BackupObjectStore,
        key: BackupObjectKey,
        password: Password?,
    ): BackupObjectInfo? {
        val info = store.stat(key) ?: return null
        return info.takeIf {
            zipContainsEntry(
                store = store,
                key = key,
                password = password,
                entryName = BLOB_ENTRY,
            )
        }
    }

    private suspend fun zipContainsEntry(
        store: BackupObjectStore,
        key: BackupObjectKey,
        password: Password?,
        entryName: String,
    ): Boolean = try {
        retryTransientObjectRead {
            val source = store.read(key)
            ZipReader(source, password?.value).use { reader ->
                reader.entries()
                    .any { entry -> entry.name == entryName }
            }
        }
    } catch (_: BackupObjectStoreException.NotFound) {
        false
    } catch (e: BackupObjectStoreException) {
        throw e
    } catch (e: Exception) {
        e.throwIfFatalOrCancellation()
        false
    }

    private suspend fun zipContainsReadableEntry(
        store: BackupObjectStore,
        key: BackupObjectKey,
        password: Password?,
        entryName: String,
    ): Boolean = retryTransientObjectRead {
        val source = store.read(key)
        ZipReader(source, password?.value).use { reader ->
            val entry = reader.entries()
                .firstOrNull { entry -> entry.name == entryName }
            // Reading the entry to its end is what proves it decrypts and
            // inflates; a matching name alone does not.
            entry?.source?.transferTo(discardingSink())
            entry != null
        }
    }

    private fun snapshotKey(
        snapshotId: String,
    ): BackupObjectKey = objectKey("$SNAPSHOTS_DIR/$snapshotId.zip")

    private fun indexGenerationKey(
        index: BackupIndex,
        age: Boolean,
    ): BackupObjectKey {
        val generation = index.generation
            .toString()
            .padStart(20, '0')
        return objectKey("$INDEXES_DIR/$generation-${index.indexId}.zip" + if (age) AGE_SUFFIX else "")
    }

    override suspend fun upgradeEncryption(
        store: BackupObjectStore,
        password: Password,
        expectedRepoId: String?,
    ) {
        BackupAgeMigration(
            json, zipService, temporaryDirProvider, ageSecretOf, maxMetadataBytes, expectedRepoId,
        ) { store, metadata ->
            writeCompatibilityMarker(store, metadata, replace = true)
        }.run(store, password)
    }

    /**
     * Publishes the keyless `repo.zip` marker of age [metadata] and verifies
     * it. Without [replace], an existing `repo.zip` is never overwritten: if
     * an older client wrote legacy metadata there, the check fails instead.
     */
    private suspend fun writeCompatibilityMarker(
        store: BackupObjectStore,
        metadata: BackupRepositoryMetadata,
        replace: Boolean = false,
        access: BackupRepositoryAccess = BackupRepositoryAccess.OpenOrCreate,
    ) {
        val key = objectKey(BACKUP_REPO_FILE)
        val openOrCreate = access == BackupRepositoryAccess.OpenOrCreate
        val marker = metadata.compatibilityMarker()
        if (replace || store.stat(key) == null) {
            val mode = if (replace) BackupWriteMode.CreateOrReplace else BackupWriteMode.Create
            try {
                writeZip(store, key, mode, null, listOf(
                    metadataEntry(BACKUP_REPO_ENTRY, json.encodeToString(marker), maxMetadataBytes),
                ))
            } catch (_: BackupObjectStoreException.AlreadyExists) {
                // Verify a concurrent publication below.
            }
        }
        val published = try {
            readZipJsonOrNull<BackupRepositoryMetadata>(
                store = store,
                key = key,
                password = null,
                entryName = BACKUP_REPO_ENTRY,
                stat = false,
            )
        } catch (e: ZipPasswordException) {
            // The marker is always plaintext. An encrypted archive here is a different object.
            if (openOrCreate) throw e
            null
        }
        if (published == marker) return
        when {
            replace -> error("Failed to verify the backup compatibility marker.")
            openOrCreate ->
                error("Legacy backup metadata must be upgraded before writing.")
            else -> throw BackupDestinationException.Changed()
        }
    }
}

private data class IndexGenerationKey(
    val key: BackupObjectKey,
    val generation: Long,
    val indexId: String,
)

private fun objectKey(
    value: String,
): BackupObjectKey = BackupObjectKey(value)

// A retry reopens the object and repeats the entire ZIP operation,
// including any callback that already consumed the entry.
private suspend fun <T> retryTransientObjectRead(
    canRetry: () -> Boolean = { true },
    block: suspend () -> T,
): T = retryWithPolicy(
    policy = RetryPolicy(
        maxAttempts = 2,
        delayBeforeRetry = { 350.milliseconds },
        shouldRetry = { it is BackupObjectStoreException.Transient && canRetry() },
    ),
) { block() }

/**
 * The archive's entries, in the order they were written.
 *
 * Only one entry is readable at a time, so the sequence must be consumed
 * lazily and only once.
 */
private fun ZipReader.entries(): Sequence<ZipReaderEntry> = generateSequence { nextEntry() }

private fun backupRepositoryFeatures(
    password: Password?,
): List<String> {
    val metadataFeature = if (password.isNullOrEmpty()) {
        "plain-zip-metadata"
    } else {
        "encrypted-zip-metadata"
    }
    return listOf(
        metadataFeature,
        "generational-index-zips",
        "authoritative-index",
        "index-snapshot-catalog",
        "index-object-keys",
        "snapshot-vault-json",
        "attachment-blob-zips",
        "random-blob-ids",
    )
}

internal fun backupRepositoryCrypto(
    password: Password?,
): BackupRepositoryCrypto {
    val archive = if (password.isNullOrEmpty()) {
        "zip-none"
    } else {
        BACKUP_AES_CRYPTO
    }
    return BackupRepositoryCrypto(
        archive = archive,
        objectArchive = archive,
    )
}

private fun validateBackupRepositoryCrypto(
    metadata: BackupRepositoryMetadata,
    password: Password?,
) {
    if (metadata.isAge) {
        // validateBackupRepositoryFormat has already checked the age crypto.
        check(!password.isNullOrEmpty()) { "Encrypted backup requires a password." }
        return
    }
    val expected = backupRepositoryCrypto(password)
    val matches =
        metadata.crypto.archive == expected.archive &&
            metadata.crypto.objectArchive == expected.objectArchive
    check(matches) {
        "Backup repository password mode cannot be changed after creation."
    }
}

private fun validateBackupRepositoryMetadata(
    metadata: BackupRepositoryMetadata,
    password: Password?,
) {
    validateBackupRepositoryFormat(metadata)
    validateBackupRepositoryCrypto(
        metadata = metadata,
        password = password,
    )
}

internal fun validateBackupRepositoryFormat(
    metadata: BackupRepositoryMetadata,
) {
    check(metadata.formatVersion in setOf(1, BACKUP_AGE_VERSION)) {
        "Backup repository format is not supported by this version."
    }
    val hasCurrentFeatures = CURRENT_REPOSITORY_FEATURES.all { it in metadata.features }
    val hasCurrentLayout = metadata.layout == BackupRepositoryLayout(
        repo = if (metadata.isAge) BACKUP_AGE_REPO_FILE else BACKUP_REPO_FILE,
        indexes = "indexes/",
        snapshots = "snapshots/",
        blobs = "blobs/",
    )
    val validAge = !metadata.isAge || (
        metadata.crypto.archive == BACKUP_AGE_CRYPTO &&
            metadata.crypto.indexArchive == BACKUP_AGE_INDEX_CRYPTO &&
            metadata.crypto.objectArchive == BACKUP_AES_CRYPTO &&
            BACKUP_AGE_INDEX_FEATURE in metadata.features &&
            metadata.keys != null
        )
    check(hasCurrentFeatures && hasCurrentLayout && validAge) {
        "Backup repository format is not supported by this version."
    }
}

private val CURRENT_REPOSITORY_FEATURES = setOf(
    "generational-index-zips",
    "authoritative-index",
    "index-snapshot-catalog",
    "index-object-keys",
    "random-blob-ids",
)

private suspend fun BackupObjectStore.listAll(
    prefix: BackupObjectKeyPrefix,
): List<BackupObjectInfo> = buildList {
    forEachPage(prefix) { page -> addAll(page.items) }
}

private fun Password?.isNullOrEmpty(): Boolean = this?.value.isNullOrEmpty()
