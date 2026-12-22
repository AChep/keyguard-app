package com.artemchep.keyguard.provider.bitwarden.upload

import com.artemchep.keyguard.provider.bitwarden.upload.impl.PendingUploadCoordinatorImpl
import com.artemchep.keyguard.util.io.toSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.Source

class PendingUploadCoordinatorTest {
    @Test
    fun `stage maps cipher attachment and send targets to low level encrypted service`() = runTest {
        val encryptedService = FakeEncryptedFilePendingUploadService()
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)

        coordinator.stage(
            target = PendingUploadTarget.CipherAttachment(
                accountId = "account-1",
                cipherId = "cipher-1",
                attachmentId = "attachment-1",
            ),
            sourceUri = "file:///tmp/report.pdf",
            fileKey = "cipher-key".encodeToByteArray(),
        )
        coordinator.stage(
            target = PendingUploadTarget.SendFile(
                accountId = "account-2",
                sendId = "send-1",
            ),
            sourceUri = "file:///tmp/send.pdf",
            fileKey = "send-key".encodeToByteArray(),
        )

        assertEquals(
            listOf(
                StageCall(
                    accountId = "account-1",
                    namespace = "cipher_attachment_uploads",
                    fileId = "cipher-1.attachment-1",
                    input = "file:///tmp/report.pdf",
                    fileKey = "cipher-key",
                ),
                StageCall(
                    accountId = "account-2",
                    namespace = "send_uploads",
                    fileId = "send-1",
                    input = "file:///tmp/send.pdf",
                    fileKey = "send-key",
                ),
            ),
            encryptedService.stageCalls,
        )
    }

    @Test
    fun `stage passes a borrowed source through to the low level encrypted service`() = runTest {
        val encryptedService = FakeEncryptedFilePendingUploadService()
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)
        val source = "plain".toSource()

        coordinator.stage(
            target = PendingUploadTarget.SendFile(
                accountId = "account-2",
                sendId = "send-1",
            ),
            source = source,
            fileKey = "send-key".encodeToByteArray(),
        )

        assertEquals(
            listOf(
                StageCall(
                    accountId = "account-2",
                    namespace = "send_uploads",
                    fileId = "send-1",
                    input = source,
                    fileKey = "send-key",
                ),
            ),
            encryptedService.stageCalls,
        )
    }

    @Test
    fun `persist rolls back newly created staged files when persistence fails`() = runTest {
        val encryptedService = FakeEncryptedFilePendingUploadService()
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)
        val createdPendingUpload = pendingUploadFile("/tmp/new-upload.bin")
        val removedPendingUpload = pendingUploadFile("/tmp/old-upload.bin")

        val error = assertFailsWith<IllegalStateException> {
            coordinator.persist(
                createdPendingUploads = listOf(createdPendingUpload),
                removedPendingUploads = listOf(removedPendingUpload),
            ) {
                throw IllegalStateException("boom")
            }
        }

        assertEquals("boom", error.message)
        assertEquals(listOf(createdPendingUpload), encryptedService.deletedUploads)
    }

    @Test
    fun `persist rolls back newly created staged files when persistence is cancelled`() = runTest {
        val encryptedService = FakeEncryptedFilePendingUploadService()
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)
        val createdPendingUpload = pendingUploadFile("/tmp/new-upload.bin")

        val job = launch {
            coordinator.persist(
                createdPendingUploads = listOf(createdPendingUpload),
            ) {
                awaitCancellation()
            }
        }
        runCurrent()
        job.cancelAndJoin()

        assertEquals(listOf(createdPendingUpload), encryptedService.deletedUploads)
    }

    @Test
    fun `persist cleans up removed staged files after successful persistence`() = runTest {
        val encryptedService = FakeEncryptedFilePendingUploadService()
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)
        val createdPendingUpload = pendingUploadFile("/tmp/new-upload.bin")
        val removedPendingUpload = pendingUploadFile("/tmp/old-upload.bin")

        val result = coordinator.persist(
            createdPendingUploads = listOf(createdPendingUpload),
            removedPendingUploads = listOf(removedPendingUpload),
        ) {
            "ok"
        }

        assertEquals("ok", result)
        assertEquals(listOf(removedPendingUpload), encryptedService.deletedUploads)
    }

    @Test
    fun `persist deduplicates cleanup paths and continues after delete failures`() = runTest {
        val failingUpload = pendingUploadFile("/tmp/failing.bin")
        val succeedingUpload = pendingUploadFile("/tmp/succeeding.bin")
        val encryptedService = FakeEncryptedFilePendingUploadService(
            deleteFailures = setOf(failingUpload.path),
        )
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)

        val result = coordinator.persist(
            createdPendingUploads = emptyList(),
            removedPendingUploads = listOf(
                failingUpload,
                failingUpload.copy(plainSize = failingUpload.plainSize + 1L),
                succeedingUpload,
            ),
        ) {
            "ok"
        }

        assertEquals("ok", result)
        assertEquals(listOf(failingUpload, succeedingUpload), encryptedService.deletedUploads)
    }

    @Test
    fun `mark uploaded makes pending upload report uploaded`() = runTest {
        val encryptedService = FakeEncryptedFilePendingUploadService()
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)
        val pendingUpload = pendingUploadFile("/tmp/send-1.bin")

        assertFalse(coordinator.isUploaded(pendingUpload))

        coordinator.markUploaded(pendingUpload)

        assertTrue(coordinator.isUploaded(pendingUpload))

        coordinator.clearUploadMarker(pendingUpload)
        assertFalse(coordinator.isUploaded(pendingUpload))
        assertTrue(encryptedService.deletedUploads.isEmpty())
    }

    @Test
    fun `delete clears uploaded marker`() = runTest {
        val encryptedService = FakeEncryptedFilePendingUploadService()
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)
        val pendingUpload = pendingUploadFile("/tmp/send-1.bin")

        coordinator.markUploaded(pendingUpload)
        coordinator.delete(pendingUpload)

        assertFalse(coordinator.isUploaded(pendingUpload))
    }

    @Test
    fun `sweep orphans delegates one account namespace and its references`() = runTest {
        val encryptedService = FakeEncryptedFilePendingUploadService()
        val coordinator = PendingUploadCoordinatorImpl(encryptedService)
        val olderThan = Instant.parse("2026-07-26T07:00:00Z")

        coordinator.sweepOrphans(
            accountId = "account-1",
            namespace = PendingUploadTarget.CipherAttachment.NAMESPACE,
            referencedPaths = setOf("/tmp/referenced.bin"),
            olderThan = olderThan,
        )

        assertEquals(
            listOf(
                SweepCall(
                    accountId = "account-1",
                    namespace = "cipher_attachment_uploads",
                    referencedPaths = setOf("/tmp/referenced.bin"),
                    olderThan = olderThan,
                ),
            ),
            encryptedService.sweepCalls,
        )
    }
}

private class FakeEncryptedFilePendingUploadService(
    private val deleteFailures: Set<String> = emptySet(),
) : EncryptedFilePendingUploadService {
    val stageCalls = mutableListOf<StageCall>()
    val deletedUploads = mutableListOf<PendingUploadFile>()
    val sweepCalls = mutableListOf<SweepCall>()
    private val uploadedPaths = mutableSetOf<String>()

    override suspend fun stage(
        accountId: String,
        namespace: String,
        fileId: String,
        sourceUri: String,
        fileKey: ByteArray,
    ): PendingUploadFile {
        stageCalls += StageCall(
            accountId = accountId,
            namespace = namespace,
            fileId = fileId,
            input = sourceUri,
            fileKey = fileKey.decodeToString(),
        )
        return pendingUploadFile("/tmp/$fileId.bin")
    }

    override suspend fun stage(
        accountId: String,
        namespace: String,
        fileId: String,
        source: Source,
        fileKey: ByteArray,
    ): PendingUploadFile {
        stageCalls += StageCall(
            accountId = accountId,
            namespace = namespace,
            fileId = fileId,
            input = source,
            fileKey = fileKey.decodeToString(),
        )
        return pendingUploadFile("/tmp/$fileId.bin")
    }

    override suspend fun delete(
        pendingUpload: PendingUploadFile,
    ) {
        // Like the real service, which switches to the IO dispatcher first.
        currentCoroutineContext().ensureActive()
        deletedUploads += pendingUpload
        uploadedPaths -= pendingUpload.path
        if (pendingUpload.path in deleteFailures) {
            error("delete failure")
        }
    }

    override suspend fun markUploaded(
        pendingUpload: PendingUploadFile,
    ) {
        uploadedPaths += pendingUpload.path
    }

    override suspend fun clearUploadMarker(pendingUpload: PendingUploadFile) {
        uploadedPaths -= pendingUpload.path
    }

    override suspend fun isUploaded(
        pendingUpload: PendingUploadFile,
    ): Boolean = pendingUpload.path in uploadedPaths

    override suspend fun sweepOrphans(
        accountId: String,
        namespace: String,
        referencedPaths: Set<String>,
        olderThan: Instant,
    ) {
        sweepCalls += SweepCall(
            accountId = accountId,
            namespace = namespace,
            referencedPaths = referencedPaths,
            olderThan = olderThan,
        )
    }
}

/** [input] is the source URI string or the borrowed [kotlinx.io.Source] instance. */
private data class StageCall(
    val accountId: String,
    val namespace: String,
    val fileId: String,
    val input: Any,
    val fileKey: String,
)
