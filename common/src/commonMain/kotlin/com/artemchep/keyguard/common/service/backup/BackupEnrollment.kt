package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.io.closeQuietly
import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.s3.toS3LocationOrNull
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_backup_destination_changed
import com.artemchep.keyguard.res.error_backup_destination_missing
import com.artemchep.keyguard.res.error_backup_destination_not_empty
import com.artemchep.keyguard.util.s3.isValidS3EndpointUrl
import com.artemchep.keyguard.util.webdav.isValidWebDavCollectionUrl
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Clock
import kotlin.time.Instant

internal val BackupStoreConfig.supportsEnrollment: Boolean
    get() = when (this) {
        is BackupStoreConfig.WebDav -> isValidWebDavCollectionUrl(url.orEmpty())

        is BackupStoreConfig.S3 -> toS3LocationOrNull() != null &&
            (endpoint == null || isValidS3EndpointUrl(endpoint))

        is BackupStoreConfig.Local, is BackupStoreConfig.GoogleDrive -> false
    }

internal sealed class BackupDestinationException(resource: StringResource) :
    IllegalStateException(),
    Readable,
    NoAnalytics {
    override val title = TextHolder.Res(resource)

    class Changed : BackupDestinationException(Res.string.error_backup_destination_changed)
    class Missing : BackupDestinationException(Res.string.error_backup_destination_missing)
    class NotEmpty : BackupDestinationException(Res.string.error_backup_destination_not_empty)
}

/** Check before metadata creation, compatibility marker repair or any other mutation. */
internal suspend fun BackupRepositoryAccess.validate(
    store: BackupObjectStore,
    existing: BackupRepositoryMetadata?,
) {
    when (this) {
        BackupRepositoryAccess.OpenOrCreate -> Unit

        BackupRepositoryAccess.CreateNew -> {
            if (existing != null) throw BackupDestinationException.Changed()
            store.requireEmptyDestination()
        }

        is BackupRepositoryAccess.Existing -> {
            if (existing == null) throw BackupDestinationException.Missing()
            existing.requireRepositoryId(repoId)
        }
    }
}

internal fun BackupRepositoryMetadata.requireRepositoryId(expectedId: String?) {
    if (repoId.isBlank() || (expectedId != null && repoId != expectedId)) throw BackupDestinationException.Changed()
}

private suspend fun BackupObjectStore.requireEmptyDestination() {
    if (!isEmptyDestination()) throw BackupDestinationException.NotEmpty()
}

/** No credentials or repository keys leave the inspection. Null ID denotes an empty destination. */
internal data class BackupDestinationReview(
    val repoId: String?,
    val snapshotCount: Int = 0,
    val latestSnapshot: Instant? = null,
    val indexHeads: Set<String> = emptySet(),
)

/** Explicit setup owns creation and adoption. Automatic runs only open a known repository. */
internal class BackupEnrollment(
    private val stores: BackupObjectStoreFactory,
    private val repository: BackupRepository,
    private val cryptoGenerator: CryptoGenerator,
) {
    suspend fun inspect(config: BackupConfig): BackupDestinationReview = withStore(config) { store ->
        requireNoPendingEncryptionUpgrade(store)
        val metadata = repository.readMetadata(store, config.password)
        if (metadata == null) {
            if (config.expectedRepoId != null) throw BackupDestinationException.Missing()
            store.requireEmptyDestination()
            return@withStore BackupDestinationReview(null)
        }
        metadata.requireRepositoryId(config.expectedRepoId)
        reviewHistory(store, config, metadata)
    }

    private suspend fun reviewHistory(
        store: BackupObjectStore,
        config: BackupConfig,
        metadata: BackupRepositoryMetadata,
    ): BackupDestinationReview {
        val history = mergeBackupIndexes(repository.readIndexes(store, metadata, config.password))
        val snapshots = history.index.snapshots.values
        return BackupDestinationReview(
            repoId = metadata.repoId,
            snapshotCount = snapshots.size,
            latestSnapshot = snapshots.maxOfOrNull { it.createdAt },
            indexHeads = history.parentIndexIds,
        )
    }

    suspend fun confirm(
        config: BackupConfig,
        review: BackupDestinationReview,
    ): BackupConfig = withStore(config) { store ->
        val expected = config.expectedRepoId ?: review.repoId
        requireNoPendingEncryptionUpgrade(store)
        // A probe writes and deletes temporary objects. Check identity first, and
        // establish conditional-write support before publishing any metadata.
        val access = if (expected == null) {
            store.requireEmptyDestination()
            BackupRepositoryAccess.CreateNew
        } else {
            val existing = repository.readMetadata(store, config.password)
                ?: throw BackupDestinationException.Missing()
            existing.requireRepositoryId(expected)
            if (reviewHistory(store, config, existing) != review) throw BackupDestinationException.Changed()
            BackupRepositoryAccess.Existing(expected)
        }
        store.test()
        // Open exactly as a writer would, including verification of the compatibility marker.
        val metadata = repository.getOrCreateMetadata(
            store = store,
            password = config.password,
            nowProvider = Clock.System::now,
            repoIdProvider = cryptoGenerator::uuid,
            access = access,
        )
        config.copy(expectedRepoId = metadata.repoId)
    }

    private suspend fun <T> withStore(
        config: BackupConfig,
        block: suspend (BackupObjectStore) -> T,
    ): T {
        require(config.store.supportsEnrollment)
        val store = stores.open(config.store)
        try {
            return block(store)
        } finally {
            closeQuietly { store.close() }
        }
    }
}
