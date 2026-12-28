package com.artemchep.keyguard.provider.bitwarden.upload

import kotlin.test.assertContentEquals
import kotlin.time.Instant

/**
 * Asserts that borrowed key material was zeroed once its operation finished.
 */
internal fun assertKeyCleared(
    key: ByteArray,
) = assertContentEquals(ByteArray(key.size), key)

/** Absolute path for installed-profile fixtures only. */
internal val PendingUploadFile.path: String get() = ref.absolutePath().value

internal fun pendingUploadFile(
    path: String,
) = PendingUploadFile(
    ref = PendingUploadRef(path),
    plainSize = 123L,
    encryptedSize = 321L,
)

internal data class SweepCall(
    val scope: PendingUploadScope,
    val references: Set<PendingUploadRef>,
    val olderThan: Instant,
)

/**
 * Coordinator that hands out [stagedUploads] in order, recording each staging
 * call and the key buffer it was given so a test can assert the key was
 * cleared afterwards.
 */
internal class StagingPendingUploadCoordinator(
    stagedUploads: List<PendingUploadFile> = emptyList(),
) : PendingUploadCoordinator by FailingPendingUploadCoordinator {
    private val stagedUploads = ArrayDeque(stagedUploads)

    data class StageCall(
        val target: PendingUploadTarget,
        val sourceUri: String,
        val fileKey: String,
    )

    val stageCalls = mutableListOf<StageCall>()
    val stageFileKeyRefs = mutableListOf<ByteArray>()
    val deleteCalls = mutableListOf<PendingUploadFile>()

    override suspend fun stage(
        target: PendingUploadTarget,
        sourceUri: String,
        fileKey: ByteArray,
    ): PendingUploadFile {
        stageCalls += StageCall(
            target = target,
            sourceUri = sourceUri,
            fileKey = fileKey.decodeToString(),
        )
        stageFileKeyRefs += fileKey
        return stagedUploads.removeFirstOrNull()
            ?: error("No staged upload prepared for test")
    }

    override suspend fun delete(
        pendingUpload: PendingUploadFile,
    ) {
        deleteCalls += pendingUpload
    }
}

/**
 * Records orphan sweeps, optionally failing the sweep of a given namespace.
 */
internal class SweepRecordingEncryptedFilePendingUploadService(
    private val sweepFailures: Map<String, Throwable> = emptyMap(),
) : EncryptedFilePendingUploadService by FailingEncryptedFilePendingUploadService {
    val sweepCalls = mutableListOf<SweepCall>()

    override suspend fun sweepOrphans(
        scope: PendingUploadScope,
        references: Set<PendingUploadRef>,
        olderThan: Instant,
    ) {
        sweepCalls += SweepCall(
            scope = scope,
            references = references,
            olderThan = olderThan,
        )
        sweepFailures[scope.namespace]?.let { failure -> throw failure }
    }
}
