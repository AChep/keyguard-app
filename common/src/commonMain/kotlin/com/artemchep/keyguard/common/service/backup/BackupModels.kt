package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.s3.normalizeS3Endpoint
import com.artemchep.keyguard.common.service.s3.normalizeS3Prefix
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.platform.isPortable
import kotlin.time.Duration.Companion.hours
import kotlin.jvm.JvmInline
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class BackupConfig(
    val enabled: Boolean = false,
    val store: BackupStoreConfig = BackupStoreConfig.Local(),
    val password: Password? = null,
    val includeAttachments: Boolean = true,
    val filter: DFilter = DFilter.All,
    val intervalMs: Long = 24.hours.inWholeMilliseconds,
    val retention: BackupRetention = BackupRetention(),
    /** Set only by explicit enrollment. Never infer this from a successful run. */
    val expectedRepoId: String? = null,
) {
    fun canRun(): Boolean = canRun(isPortable)

    internal val isEnrolled: Boolean
        get() = enabled && !expectedRepoId.isNullOrBlank() && store.supportsEnrollment

    internal fun canRun(requireEnrollment: Boolean): Boolean =
        if (requireEnrollment) isEnrolled else enabled && store.isConfigured

    fun requiresNetwork(): Boolean = includeAttachments ||
            store.requiresNetwork
}

enum class BackupStoreKind {
    Local,
    WebDav,
    S3,
    GoogleDrive,
}

@Serializable
sealed interface BackupStoreConfig {
    val kind: BackupStoreKind
    val isConfigured: Boolean
    val requiresNetwork: Boolean

    @Serializable
    @SerialName("local")
    data class Local(
        val path: String? = null,
        val accessToken: FileAccessToken? = null,
    ) : BackupStoreConfig {
        override fun toString(): String =
            "Local(path=$path, accessToken=${if (accessToken == null) null else "<redacted>"})"

        override val kind: BackupStoreKind
            get() = BackupStoreKind.Local

        override val isConfigured: Boolean
            get() = !path.isNullOrBlank()

        override val requiresNetwork: Boolean
            get() = false
    }

    @Serializable
    @SerialName("web_dav")
    data class WebDav(
        val url: String? = null,
        val username: String? = null,
        val password: Password? = null,
    ) : BackupStoreConfig {
        override val kind: BackupStoreKind
            get() = BackupStoreKind.WebDav

        override val isConfigured: Boolean
            get() = !url.isNullOrBlank()

        override val requiresNetwork: Boolean
            get() = true
    }

    @Serializable
    @SerialName("s3")
    data class S3(
        /** The service endpoint; null means Amazon S3. */
        val endpoint: String? = null,
        val region: String? = null,
        val bucket: String? = null,
        /** Empty or null for the bucket root, otherwise ends with `/`. */
        val prefix: String? = null,
        val accessKeyId: String? = null,
        val secretAccessKey: Password? = null,
        val pathStyle: Boolean = true,
    ) : BackupStoreConfig {
        override val kind: BackupStoreKind
            get() = BackupStoreKind.S3

        override val isConfigured: Boolean
            get() = !bucket.isNullOrBlank() &&
                    !accessKeyId.isNullOrBlank() &&
                    secretAccessKey != null

        override val requiresNetwork: Boolean
            get() = true
    }

    /** A folder at the top of My Drive that Keyguard created. */
    @Serializable
    @SerialName("google_drive")
    data class GoogleDrive(
        val account: OAuthAccount? = null,
        val folderId: String? = null,
        /** For display only; the folder is found by [folderId]. */
        val folderName: String? = null,
    ) : BackupStoreConfig {
        override val kind: BackupStoreKind
            get() = BackupStoreKind.GoogleDrive

        override val isConfigured: Boolean
            get() = account != null && !folderId.isNullOrBlank()

        override val requiresNetwork: Boolean
            get() = true
    }
}

@Serializable
data class BackupRetention(
    /**
     * A value of [NEVER_CLEAR_MAX_SNAPSHOTS] disables pruning.
     */
    val maxSnapshots: Int = 30,
) {
    companion object {
        const val NEVER_CLEAR_MAX_SNAPSHOTS = 0
        const val MAX_SNAPSHOTS_LIMIT = 365
    }
}

/** Normalizes user-entered fields before a config is persisted. */
internal fun BackupConfig.sanitized(): BackupConfig = copy(
    store = store.sanitized(),
    retention = BackupRetention(
        maxSnapshots = retention.maxSnapshots.coerceIn(
            BackupRetention.NEVER_CLEAR_MAX_SNAPSHOTS,
            BackupRetention.MAX_SNAPSHOTS_LIMIT,
        ),
    ),
)

private fun BackupStoreConfig.sanitized(): BackupStoreConfig = when (this) {
    is BackupStoreConfig.Local -> copy(
        path = path?.trim(),
    )

    is BackupStoreConfig.WebDav -> copy(
        url = url?.trim(),
        username = username?.trim()?.takeIf { it.isNotEmpty() },
        password = password?.takeIf { it.value.isNotEmpty() },
    )

    is BackupStoreConfig.S3 -> sanitized()

    is BackupStoreConfig.GoogleDrive -> this
}

internal fun BackupStoreConfig.S3.sanitized(): BackupStoreConfig.S3 = copy(
    endpoint = normalizeS3Endpoint(endpoint),
    region = region?.trim()?.takeIf { it.isNotEmpty() },
    bucket = bucket?.trim()?.takeIf { it.isNotEmpty() },
    prefix = normalizeS3Prefix(prefix).takeIf { it.isNotEmpty() },
    accessKeyId = accessKeyId?.trim()?.takeIf { it.isNotEmpty() },
    secretAccessKey = secretAccessKey?.takeIf { it.value.isNotEmpty() },
)

@Serializable
data class BackupRepositoryMetadata(
    val formatVersion: Int = 1,
    val repoId: String,
    val createdAt: Instant,
    val app: String = "keyguard",
    val features: List<String> = listOf(
        "encrypted-zip-metadata",
        "generational-index-zips",
        "authoritative-index",
        "index-snapshot-catalog",
        "index-object-keys",
        "snapshot-vault-json",
        "attachment-blob-zips",
        "random-blob-ids",
    ),
    val crypto: BackupRepositoryCrypto = BackupRepositoryCrypto(),
    val layout: BackupRepositoryLayout = BackupRepositoryLayout(),
    /** Keys of an age repository; only ever stored inside encrypted metadata. */
    val keys: BackupRepositoryKeys? = null,
)

@Serializable
data class BackupRepositoryKeys(
    /** The age X25519 identity, `AGE-SECRET-KEY-1…`, that indexes are encrypted to. */
    val index: BackupSecretKey,
)

/** A secret key that is never printed. */
@Serializable
@JvmInline
value class BackupSecretKey(val value: String) {
    override fun toString() = "BackupSecretKey(redacted)"
}

@Serializable
data class BackupRepositoryCrypto(
    val archive: String = "zip-aes-256",
    val objectArchive: String = "zip-aes-256",
    /** How indexes are encrypted, when that differs from [archive]. */
    val indexArchive: String? = null,
    val attachmentFingerprint: String = "hmac-sha256",
)

@Serializable
data class BackupRepositoryLayout(
    val repo: String = "repo.zip",
    val indexes: String = "indexes/",
    val snapshots: String = "snapshots/",
    val blobs: String = "blobs/",
)

@Serializable
data class BackupIndex(
    val formatVersion: Int = 1,
    val indexId: String = "",
    val generation: Long = 0L,
    val parentIndexIds: Set<String> = emptySet(),
    val updatedAt: Instant? = null,
    val snapshots: Map<String, BackupIndexSnapshot> = emptyMap(),
    val attachments: Map<String, BackupIndexAttachment> = emptyMap(),
    val blobs: Map<String, BackupIndexBlob> = emptyMap(),
)

@Serializable
data class BackupIndexSnapshot(
    val path: String,
    val createdAt: Instant,
    val vaultSize: Long,
    val blobIds: Set<String> = emptySet(),
    val encryption: BackupObjectEncryption = BackupObjectEncryption.None,
    val stats: BackupSnapshotStats,
)

@Serializable
data class BackupIndexAttachment(
    val blobId: String,
    val plainSize: Long?,
    val createdAt: Instant,
    val lastSeenAt: Instant,
)

@Serializable
data class BackupIndexBlob(
    val path: String,
    val plainSize: Long?,
    val encryptedSize: Long?,
    val createdAt: Instant,
    val lastSeenAt: Instant,
    val lastValidatedAt: Instant? = null,
    val encryption: BackupObjectEncryption = BackupObjectEncryption.None,
)

@Serializable
data class BackupObjectEncryption(
    val method: BackupObjectEncryptionMethod = BackupObjectEncryptionMethod.None,
    val keyBase64: String? = null,
) {
    init {
        when (method) {
            BackupObjectEncryptionMethod.None -> require(keyBase64 == null) {
                "Unencrypted backup objects must not have an encryption key."
            }

            BackupObjectEncryptionMethod.ZipAes256 -> require(!keyBase64.isNullOrBlank()) {
                "Encrypted backup objects must have an encryption key."
            }
        }
    }

    companion object {
        val None = BackupObjectEncryption()
    }
}

/** The password of an object archive, `null` for an unencrypted one. */
internal fun BackupObjectEncryption.toPassword(): Password? = when (method) {
    BackupObjectEncryptionMethod.None -> null
    BackupObjectEncryptionMethod.ZipAes256 -> Password(requireNotNull(keyBase64))
}

@Serializable
enum class BackupObjectEncryptionMethod {
    @SerialName("none")
    None,

    @SerialName("zip_aes_256")
    ZipAes256,
}

@Serializable
data class BackupSnapshotManifest(
    val formatVersion: Int = 1,
    val snapshotId: String,
    val createdAt: Instant,
    val options: BackupSnapshotOptions,
    val vault: BackupSnapshotVault,
    val attachments: List<BackupSnapshotAttachment>,
    val stats: BackupSnapshotStats,
)

@Serializable
data class BackupSnapshotOptions(
    val includeAttachments: Boolean,
)

@Serializable
data class BackupSnapshotVault(
    val entry: String = "vault.json",
    val size: Long,
)

@Serializable
data class BackupSnapshotAttachment(
    val accountId: String,
    val localCipherId: String,
    val remoteCipherId: String?,
    val attachmentId: String,
    val fileName: String,
    val plainSize: Long?,
    val fingerprint: String,
    val blobId: String,
    val blobPath: String,
    val exportPath: String,
)

@Serializable
data class BackupSnapshotStats(
    val cipherCount: Int,
    val attachmentCount: Int,
    val skippedAttachmentCount: Int = 0,
    val newBlobCount: Int,
    val reusedBlobCount: Int,
)

@Serializable
data class BackupStatus(
    val lastStartedAt: Instant? = null,
    val lastFinishedAt: Instant? = null,
    val lastSnapshotId: String? = null,
    val lastSkippedReason: String? = null,
    val lastErrorMessage: String? = null,
    val lastStats: BackupSnapshotStats? = null,
    val changeGeneration: Long = 0L,
    val lastChangedAt: Instant? = null,
    val lastSuccessfulBackupAt: Instant? = null,
    val lastSuccessfulBackupChangeGeneration: Long = 0L,
    /**
     * The encryption of the configured repository, as the last run that
     * opened it saw it; `null` until a run does, and after the store or
     * password changes.
     */
    val repositoryEncryption: BackupRepositoryEncryption? = null,
    val currentRun: BackupRunProgress? = null,
) {
    val isDirty: Boolean
        get() = changeGeneration > lastSuccessfulBackupChangeGeneration
}

@Serializable
enum class BackupRepositoryEncryption {
    @SerialName("none")
    None,

    /** Format 1: ZIP AES-256 with the password; upgradeable to age. */
    @SerialName("zip_aes")
    ZipAes,

    @SerialName("age")
    Age,

    /** An interrupted upgrade blocks writes until it is resumed. */
    @SerialName("upgrade_pending")
    UpgradePending,
}

/**
 * Whether the last run failed on an interrupted encryption upgrade, which only
 * the upgrade action resolves.
 */
val BackupStatus.failedOnPendingEncryptionUpgrade: Boolean
    get() = lastErrorMessage != null &&
        repositoryEncryption == BackupRepositoryEncryption.UpgradePending

/** Whether the repository needs, or is in the middle of, an encryption upgrade. */
fun BackupStatus.canUpgradeEncryption(
    config: BackupConfig,
): Boolean = !config.password?.value.isNullOrEmpty() &&
    when (repositoryEncryption) {
        BackupRepositoryEncryption.ZipAes,
        BackupRepositoryEncryption.UpgradePending,
        -> true

        BackupRepositoryEncryption.None,
        BackupRepositoryEncryption.Age,
        null,
        -> false
    }

data class BackupRunResult(
    val snapshotId: String?,
    val skipped: Boolean,
    val reason: String? = null,
    val stats: BackupSnapshotStats? = null,
    /** `null` when the run did not open the repository. */
    val repositoryEncryption: BackupRepositoryEncryption? = null,
)

@Serializable
data class BackupRunProgress(
    val runId: String,
    val trigger: String,
    val startedAt: Instant,
    val step: BackupStep,
    val details: BackupRunProgressDetails = BackupRunProgressDetails(),
)

@Serializable
enum class BackupStep {
    @SerialName("preparing")
    Preparing,

    @SerialName("opening_repository")
    OpeningRepository,

    @SerialName("upgrading_encryption")
    UpgradingEncryption,

    @SerialName("exporting_vault")
    ExportingVault,

    @SerialName("scanning_attachments")
    ScanningAttachments,

    @SerialName("backing_up_attachments")
    BackingUpAttachments,

    @SerialName("writing_index")
    WritingIndex,

    @SerialName("writing_snapshot")
    WritingSnapshot,

    @SerialName("applying_retention")
    ApplyingRetention,
}

@Serializable
data class BackupRunProgressDetails(
    val itemsProcessed: Int? = null,
    val itemsTotal: Int? = null,
    val downloadedBytes: Long? = null,
    val totalBytes: Long? = null,
)

fun interface BackupProgressReporter {
    companion object {
        val NoOp = BackupProgressReporter {
            // no-op
        }
    }

    suspend fun report(
        progress: BackupRunProgress,
    )
}

data class BackupRunProgressContext(
    val runId: String,
    val trigger: String,
    val startedAt: Instant,
    val reporter: BackupProgressReporter = BackupProgressReporter.NoOp,
) {
    suspend fun report(
        step: BackupStep,
        details: BackupRunProgressDetails = BackupRunProgressDetails(),
    ) {
        reporter.report(
            BackupRunProgress(
                runId = runId,
                trigger = trigger,
                startedAt = startedAt,
                step = step,
                details = details,
            ),
        )
    }
}

fun createBackupRunId(
    trigger: String,
    startedAt: Instant,
): String = "$trigger-${startedAt.toEpochMilliseconds()}"
