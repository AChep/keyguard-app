package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.time.Instant

class OfflineAttachmentServiceTest {
    @Test
    fun `the status follows the pin`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val status = fixture.service.status(TEST_TAG)
        assertEquals(OfflineAttachmentStatus.None, status.first())

        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        fixture.service.pin(TEST_TAG).bind()
        assertEquals(
            OfflineAttachmentStatus.Saving(downloaded = 1, total = CONTENT.size.toLong()),
            status.first { it is OfflineAttachmentStatus.Saving && it.downloaded != null },
        )

        gate.complete(Unit)
        fixture.fetcher.awaitAll()
        status.await(OfflineAttachmentStatus.Available)

        fixture.service.unpin(TEST_TAG).bind()
        status.await(OfflineAttachmentStatus.None)
        assertEquals(emptyList(), fixture.fileNames())
    }

    @Test
    fun `a pin waiting for its fetch is saving`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.repository.insertIfAbsent(
            AttachmentOfflineEntity(
                localCipherId = TEST_CIPHER_ID,
                attachmentId = TEST_ATTACHMENT_ID,
                accountId = TEST_ACCOUNT_ID,
                pinId = "pin-1",
                createdAt = Instant.parse("2024-01-01T00:00:00Z"),
            ),
        ).bind()

        assertEquals(OfflineAttachmentStatus.Saving(), fixture.service.status(TEST_TAG).first())
    }

    @Test
    fun `a failure is reported and retry makes the copy`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.NotFound, null, null)
        fixture.pinAndAwait()
        val status = fixture.service.status(TEST_TAG)
        assertEquals(OfflineAttachmentStatus.Failed, status.first())

        fixture.sourceLoader.failure = null
        fixture.service.retry(TEST_TAG).bind()
        fixture.fetcher.awaitAll()

        status.await(OfflineAttachmentStatus.Available)
        assertContentEquals(CONTENT, fixture.readCopy(fixture.pin()))
    }

    @Test
    fun `a pin right after an unpin gets a fetch of its own`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        // Lets the pin in right after the unpin removed the row: before the
        // unpin cancelled the old fetch, which the new pin would get back.
        val removed = CompletableDeferred<Unit>()
        val repository = object : AttachmentOfflineRepository by fixture.repository {
            override fun removeByTag(
                tag: AttachmentOfflineEntity.Tag,
            ): IO<AttachmentOfflineEntity?> = {
                fixture.repository.removeByTag(tag).bind().also {
                    removed.complete(Unit)
                    yield()
                }
            }
        }
        val service = OfflineAttachmentServiceImpl(
            scope = backgroundScope,
            repository = repository,
            cipherRepository = fixture.cipherRepository,
            fileStore = fixture.fileStore,
            fetcher = fixture.fetcher,
            cryptoGenerator = CryptoGeneratorJvm(),
        )
        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        service.pin(TEST_TAG).bind()
        fixture.fetcher.progress.first { TEST_TAG in it }
        val old = fixture.pin()

        val unpin = launch { service.unpin(TEST_TAG).bind() }
        removed.await()
        service.pin(TEST_TAG).bind()
        unpin.join()
        gate.complete(Unit)
        fixture.fetcher.awaitAll()

        val pin = fixture.pin()
        val copy = assertNotNull(pin.offlineCopy)
        assertNotEquals(old.pinId, pin.pinId)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
        assertEquals(listOf("${copy.fileId}.bin"), fixture.fileNames())
        service.status(TEST_TAG).await(OfflineAttachmentStatus.Available)
    }

    @Test
    fun `pinning twice keeps the first pin`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val pin = fixture.pinAndAwait()

        fixture.service.pin(TEST_TAG).bind()
        fixture.fetcher.awaitAll()

        assertEquals(pin, fixture.pin())
        assertEquals(1, fixture.sourceLoader.requests.get())
    }

    @Test
    fun `only a synced attachment can be pinned`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(
            content = CONTENT,
            attachments = listOf(
                BitwardenCipher.Attachment.Local(
                    id = TEST_ATTACHMENT_ID,
                    url = "file:///attachment.bin",
                    fileName = "attachment.bin",
                ),
            ),
        )

        assertFailsWith<IllegalArgumentException> {
            fixture.service.pin(TEST_TAG).bind()
        }
        assertEquals(emptyList(), fixture.repository.getAll().bind())
    }

    @Test
    fun `the statuses of several attachments share the pins`() = withOfflineAttachmentFixture { fixture ->
        val other = AttachmentOfflineEntity.Tag(TEST_CIPHER_ID, "attachment-2")
        fixture.addAccount()
        fixture.putCipher(
            content = CONTENT,
            attachments = listOf(TEST_ATTACHMENT_ID, other.attachmentId).map { id ->
                BitwardenCipher.Attachment.Remote(
                    id = id,
                    url = "https://example.com/attachments/$id",
                    fileName = "$id.bin",
                    keyBase64 = "attachment-key",
                    size = CONTENT.size.toLong(),
                )
            },
        )
        fixture.sourceLoader.contents[other.attachmentId] = CONTENT
        fixture.pinAndAwait()

        assertEquals(OfflineAttachmentStatus.Available, fixture.service.status(TEST_TAG).first())
        assertEquals(OfflineAttachmentStatus.None, fixture.service.status(other).first())
    }
}

private val CONTENT = "offline attachment".encodeToByteArray()

/**
 * Waits for the [expected] status. The statuses share one flow of the pins,
 * which may replay the state before the last change first.
 */
private suspend fun Flow<OfflineAttachmentStatus>.await(
    expected: OfflineAttachmentStatus,
) {
    first { it == expected }
}
