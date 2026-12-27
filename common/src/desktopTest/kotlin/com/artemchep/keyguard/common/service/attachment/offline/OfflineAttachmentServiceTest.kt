package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

@Suppress("TooManyFunctions")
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
        val service = fixture.createService(repository = repository)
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
    fun `pinning for the setting only inserts the pins`() = withOfflineAttachmentFixture { fixture ->
        val gone = AttachmentOfflineEntity.Tag("cipher-gone", "attachment-gone")
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG)

        // The item went after the caller read it: the
        // other pins of the batch must not go with it.
        fixture.service.pinByRule(
            listOf(TEST_TAG, OTHER_TAG, gone).associateWith { TEST_ACCOUNT_ID },
        ).bind()

        val pins = fixture.repository.getAll().bind()
        assertEquals(setOf(TEST_TAG, OTHER_TAG), pins.map { it.tag }.toSet())
        pins.forEach { pin ->
            assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
            assertEquals(TEST_ACCOUNT_ID, pin.accountId)
            assertNull(pin.offlineCopy)
        }
        // The caller starts the fetches.
        assertEquals(emptyList(), fixture.fetcher.launched)
    }

    @Test
    fun `pinning for the setting keeps the pins that exist`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG)
        val manual = fixture.pinAndAwait()
        fixture.service.pinByRule(mapOf(OTHER_TAG to TEST_ACCOUNT_ID)).bind()
        val error = DownloadInfoEntity.Error(code = 404, attempt = 1)
        fixture.repository.updateError(OTHER_TAG, fixture.pin(OTHER_TAG).pinId, error).bind()
        val failed = fixture.pin(OTHER_TAG)

        fixture.service.pinByRule(listOf(TEST_TAG, OTHER_TAG).associateWith { TEST_ACCOUNT_ID }).bind()

        assertEquals(manual, fixture.pin())
        assertEquals(failed, fixture.pin(OTHER_TAG))
        assertEquals(listOf(TEST_TAG), fixture.fetcher.launched)
    }

    @Test
    fun `unpinning for the setting keeps a pin made by hand since`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG)
        val tags = listOf(TEST_TAG, OTHER_TAG)
        fixture.service.pinByRule(tags.associateWith { TEST_ACCOUNT_ID }).bind()
        // As the reconciler does.
        tags.forEach { tag -> fixture.fetcher.launch(tag) }
        fixture.fetcher.awaitAll()
        assertEquals(2, fixture.fileNames().size)

        // The reconciler read both pins as made by the setting,
        // then the user pinned one of them by hand.
        fixture.service.pin(TEST_TAG).bind()
        fixture.fetcher.awaitAll()
        val manual = fixture.pin()
        val manualCopy = assertNotNull(manual.offlineCopy)
        fixture.service.unpinByRule(tags).bind()

        assertEquals(listOf(manual), fixture.repository.getAll().bind())
        assertEquals(listOf("${manualCopy.fileId}.bin"), fixture.fileNames())
        assertContentEquals(CONTENT, fixture.readCopy(manual))
    }

    @Test
    fun `pinning by hand keeps the pin the setting made, as one by hand`() =
        withOfflineAttachmentFixture { fixture ->
            fixture.addAccount()
            fixture.putCipher(CONTENT)
            fixture.service.pinByRule(mapOf(TEST_TAG to TEST_ACCOUNT_ID)).bind()
            val byRule = fixture.pin()
            assertEquals(AttachmentOfflineKeptBy.RULE, byRule.keptBy)

            val manual = fixture.pinAndAwait()

            assertEquals(
                byRule.copy(keptBy = AttachmentOfflineKeptBy.PINNED),
                manual.copy(offlineCopy = null),
            )
            assertNotNull(manual.offlineCopy)
            assertEquals(1, fixture.sourceLoader.requests.get())
        }

    @Test
    fun `the statuses of several attachments share the pins`() = withOfflineAttachmentFixture { fixture ->
        val other = AttachmentOfflineEntity.Tag(TEST_CIPHER_ID, "attachment-2")
        fixture.addAccount()
        fixture.putCipher(
            content = CONTENT,
            attachments = listOf(TEST_ATTACHMENT_ID, other.attachmentId).map { id ->
                remoteAttachment(id, size = CONTENT.size.toLong(), fileName = "$id.bin")
            },
        )
        fixture.sourceLoader.contents[other.attachmentId] = CONTENT
        fixture.pinAndAwait()

        var queries = 0
        val repository = object : AttachmentOfflineRepository by fixture.repository {
            override fun getAllFlow(): Flow<List<AttachmentOfflineEntity>> =
                fixture.repository.getAllFlow().onStart { queries++ }
        }
        val service = fixture.createService(repository = repository)

        // Two attachments on the screen at the same time.
        val statuses = combine(
            service.status(TEST_TAG),
            service.status(other),
        ) { status, otherStatus ->
            listOf(status, otherStatus)
        }.first()

        assertEquals(listOf(OfflineAttachmentStatus.Available, OfflineAttachmentStatus.None), statuses)
        assertEquals(1, queries)
    }

    @Test
    fun `a pin of the setting waits for an unmetered network`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        // A metered network.
        fixture.allowsRuleFetches.value = false
        fixture.service.pinByRule(mapOf(TEST_TAG to TEST_ACCOUNT_ID)).bind()
        val status = fixture.service.status(TEST_TAG)
        assertEquals(OfflineAttachmentStatus.WaitingForNetwork, status.first())

        // An unmetered network.
        fixture.allowsRuleFetches.value = true
        status.await(OfflineAttachmentStatus.Saving())

        // As the reconciler does once the network allows it.
        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        fixture.fetcher.launch(TEST_TAG)
        status.first { it is OfflineAttachmentStatus.Saving && it.downloaded != null }
        gate.complete(Unit)
        fixture.fetcher.awaitAll()
        status.await(OfflineAttachmentStatus.Available)
    }

    @Test
    fun `a pin by hand does not wait for the network`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        // A metered network.
        fixture.allowsRuleFetches.value = false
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
