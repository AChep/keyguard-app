package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSessionUnavailableException
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.isStepFrom
import com.artemchep.keyguard.nativecrypto.SealedPieces
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.fileSize
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@Suppress("TooManyFunctions")
class OfflineAttachmentFetcherTest {
    @Test
    fun `a fetch writes a copy and commits it`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)

        val pin = fixture.pinAndAwait()

        val copy = assertNotNull(pin.offlineCopy)
        assertEquals("bw:$TEST_ATTACHMENT_ID:${CONTENT.size}", copy.fingerprint)
        assertEquals(CONTENT.size.toLong(), copy.plainSize)
        assertEquals(SealedPieces.KEY_SIZE, fixture.base64Service.decode(copy.keyBase64).size)
        assertNull(pin.error)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
        assertEquals(listOf("${copy.fileId}.bin"), fixture.fileNames())
        val file = fixture.dirProvider.rootPath.resolve(TEST_ACCOUNT_ID).resolve("${copy.fileId}.bin")
        assertEquals(SealedPieces.storedSize(copy.plainSize), file.fileSize())
        assertEquals(emptyMap(), fixture.fetcher.progress.value)
    }

    @Test
    fun `the progress is published a step at a time`() {
        val mib = 1024L * 1024L
        fun published(
            total: Long?,
            size: Long,
        ) = (0L..size step 64 * 1024L)
            .map { downloaded -> DownloadProgress.Loading(downloaded = downloaded, total = total) }
            .fold(listOf(DownloadProgress.Loading())) { published, progress ->
                if (progress.isStepFrom(published.last())) published + progress else published
            }
            .size

        // The first progress, then one per whole percent.
        assertEquals(1 + 101, published(total = 100 * mib, size = 100 * mib))
        // The first progress, then one per MiB of an unknown total.
        assertEquals(1 + 11, published(total = null, size = 10 * mib))
    }

    @Test
    fun `an item deleted on this device is not fetched`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT, serviceDeleted = true)
        fixture.service.pin(TEST_TAG).bind()

        fixture.fetcher.launch(TEST_TAG).join()

        assertEquals(0, fixture.sourceLoader.requests.get())
        assertEquals(null, fixture.pin().offlineCopy)
    }

    @Test
    fun `an up to date copy is not fetched again`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val pin = fixture.pinAndAwait()

        fixture.fetcher.launch(TEST_TAG).join()

        assertEquals(1, fixture.sourceLoader.requests.get())
        assertEquals(pin, fixture.pin())
    }

    @Test
    fun `a fetch that ends after the unpin deletes its file`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        fixture.service.pin(TEST_TAG).bind()
        fixture.fetcher.progress.first { TEST_TAG in it }

        // Removed under the running fetch.
        fixture.repository.removeByTag(TEST_TAG).bind()
        gate.complete(Unit)
        fixture.fetcher.awaitAll()

        assertNull(fixture.repository.getByTag(TEST_TAG).bind())
        assertEquals(emptyList(), fixture.fileNames())
    }

    @Test
    fun `a copy made for an old pin is dropped`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        fixture.service.pin(TEST_TAG).bind()
        fixture.fetcher.progress.first { TEST_TAG in it }

        // Unpinned and pinned again under the running fetch.
        val old = checkNotNull(fixture.repository.removeByTag(TEST_TAG).bind())
        val new = old.copy(pinId = "new-pin")
        fixture.repository.insertIfAbsent(new).bind()
        gate.complete(Unit)
        fixture.fetcher.awaitAll()

        assertEquals(new, fixture.pin())
        assertEquals(emptyList(), fixture.fileNames())
    }

    @Test
    fun `a failure of an old pin is not recorded on the new pin`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.InternalServerError, null, null)
        fixture.service.pin(TEST_TAG).bind()
        fixture.fetcher.progress.first { TEST_TAG in it }

        // Unpinned and pinned again under the running fetch, which fails.
        val old = checkNotNull(fixture.repository.removeByTag(TEST_TAG).bind())
        val new = old.copy(pinId = "new-pin")
        fixture.repository.insertIfAbsent(new).bind()
        gate.complete(Unit)
        fixture.fetcher.awaitAll()

        assertEquals(new, fixture.pin())
        assertEquals(OfflineAttachmentStatus.Saving(), fixture.service.status(TEST_TAG).first())
    }

    @Test
    fun `an attachment that changes during the fetch is fetched again`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        fixture.service.pin(TEST_TAG).bind()
        // The download has read the content as it was.
        fixture.fetcher.progress.first { it[TEST_TAG]?.downloaded != null }

        // Changed under the running fetch: a reconcile
        // that asks for a new copy gets this fetch back.
        fixture.putCipher(OTHER_CONTENT)
        assertSame(fixture.fetcher.jobs.single(), fixture.fetcher.launch(TEST_TAG))
        gate.complete(Unit)
        fixture.fetcher.awaitAll()

        val pin = fixture.pin()
        val copy = assertNotNull(pin.offlineCopy)
        assertEquals(2, fixture.sourceLoader.requests.get())
        assertEquals("bw:$TEST_ATTACHMENT_ID:${OTHER_CONTENT.size}", copy.fingerprint)
        assertContentEquals(OTHER_CONTENT, fixture.readCopy(pin))
        assertEquals(listOf("${copy.fileId}.bin"), fixture.fileNames())
    }

    @Test
    fun `an attachment that keeps changing is fetched a few times at most`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        // Changes under every download.
        val size = AtomicInteger(CONTENT.size)
        fixture.sourceLoader.onFirstRead = {
            fixture.putCipher(ByteArray(size.incrementAndGet()))
        }

        val pin = fixture.pinAndAwait()

        assertEquals(3, fixture.sourceLoader.requests.get())
        assertEquals("bw:$TEST_ATTACHMENT_ID:${CONTENT.size + 2}", pin.offlineCopy?.fingerprint)
        assertEquals(1, fixture.fileNames().size)
    }

    @Test
    fun `a new copy replaces the old file`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val first = assertNotNull(fixture.pinAndAwait().offlineCopy)

        fixture.putCipher(OTHER_CONTENT)
        fixture.fetcher.launch(TEST_TAG).join()

        val pin = fixture.pin()
        val second = assertNotNull(pin.offlineCopy)
        assertNotEquals(first.fileId, second.fileId)
        // A key seals one copy only.
        assertNotEquals(first.keyBase64, second.keyBase64)
        assertEquals("bw:$TEST_ATTACHMENT_ID:${OTHER_CONTENT.size}", second.fingerprint)
        assertContentEquals(OTHER_CONTENT, fixture.readCopy(pin))
        assertEquals(listOf("${second.fileId}.bin"), fixture.fileNames())
    }

    @Test
    fun `a failure records an error and counts the attempts`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.sourceLoader.failure = HttpException(
            statusCode = HttpStatusCode.InternalServerError,
            m = "Failed at https://example.com/secret-name.pdf",
            e = null,
        )

        val pin = fixture.pinAndAwait()
        fixture.fetcher.launch(TEST_TAG).join()

        assertEquals(1, pin.error?.attempt)
        assertEquals(
            DownloadInfoEntity.Error(
                code = 500,
                attempt = 2,
                message = "Failed at https://example.com/secret-name.pdf",
            ),
            fixture.pin().error,
        )
        assertNull(fixture.pin().offlineCopy)
        assertEquals(emptyList(), fixture.fileNames())
        assertEquals(emptyMap(), fixture.fetcher.progress.value)
        // The log names the failure types, never the message.
        assertTrue(fixture.log.messages.any { "HttpException" in it })
        assertTrue(fixture.log.messages.none { "secret-name" in it })
    }

    @Test
    fun `an unavailable vault session does not count an attempt`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.InternalServerError, null, null)
        fixture.pinAndAwait()

        fixture.sourceLoader.failure = DownloadAttachmentSessionUnavailableException()
        fixture.fetcher.launch(TEST_TAG).join()

        assertEquals(1, fixture.pin().error?.attempt)
    }

    @Test
    fun `cancelling a download leaves no file and clears the progress`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.sourceLoader.gate = CompletableDeferred()
        fixture.service.pin(TEST_TAG).bind()
        fixture.fetcher.progress.first { TEST_TAG in it }

        fixture.fetcher.cancel(TEST_TAG)

        assertEquals(emptyMap(), fixture.fetcher.progress.value)
        assertEquals(emptyList(), fixture.fileNames())
        val pin = fixture.pin()
        assertNull(pin.offlineCopy)
        assertNull(pin.error)
    }

    @Test
    fun `cancelling the sealing leaves no file`() {
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        withOfflineAttachmentFixture { fixture ->
            val content = Random.nextBytes(LARGE_CONTENT_SIZE)
            fixture.addAccount()
            fixture.putCipher(content)
            fixture.sourceLoader.holdFirstRead(reading, release)
            fixture.service.pin(TEST_TAG).bind()
            reading.await()

            fixture.fetcher.jobs.single().cancel()
            release.countDown()
            fixture.fetcher.awaitAll()

            assertEquals(emptyMap(), fixture.fetcher.progress.value)
            assertEquals(emptyList(), withContext(Dispatchers.IO) { fixture.fileNames() })
            assertNull(fixture.pin().offlineCopy)
            assertNull(fixture.pin().error)
        }
    }

    @Test
    fun `a fetch launched while the last one stops waits for it`() {
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        withOfflineAttachmentFixture { fixture ->
            val content = Random.nextBytes(LARGE_CONTENT_SIZE)
            fixture.addAccount()
            fixture.putCipher(content)
            fixture.sourceLoader.holdFirstRead(reading, release)
            fixture.service.pin(TEST_TAG).bind()
            reading.await()

            // Unpinned and pinned again: the first fetch is still stopping.
            val first = fixture.fetcher.jobs.single()
            first.cancel()
            val second = fixture.fetcher.launch(TEST_TAG)
            // Gives the second fetch time to start, if it would.
            withContext(Dispatchers.Default) { delay(200.milliseconds) }

            assertNotSame(first, second)
            assertFalse(first.isCompleted)
            assertEquals(1, fixture.sourceLoader.requests.get())

            release.countDown()
            fixture.fetcher.awaitAll()

            val pin = fixture.pin()
            val copy = assertNotNull(pin.offlineCopy)
            assertEquals(2, fixture.sourceLoader.requests.get())
            assertContentEquals(content, fixture.readCopy(pin))
            assertEquals(listOf("${copy.fileId}.bin"), withContext(Dispatchers.IO) { fixture.fileNames() })
        }
    }

    @Test
    fun `a queued fetch of the setting ends if the network turns metered before its turn`() =
        withOfflineAttachmentFixture { fixture ->
            val queued = AttachmentOfflineEntity.Tag("cipher-3", "attachment-3")
            fixture.addAccount()
            listOf(TEST_TAG, OTHER_TAG, queued).forEach { tag -> fixture.putCipher(CONTENT, tag = tag) }
            // Two downloads by hand take both turns.
            val gate = CompletableDeferred<Unit>()
            fixture.sourceLoader.gate = gate
            fixture.service.pin(TEST_TAG).bind()
            fixture.service.pin(OTHER_TAG).bind()
            fixture.fetcher.progress.first { TEST_TAG in it && OTHER_TAG in it }
            fixture.service.pinByRule(mapOf(queued to TEST_ACCOUNT_ID)).bind()
            fixture.fetcher.launch(queued)

            // The network turns metered.
            fixture.allowsRuleFetches.value = false
            gate.complete(Unit)
            fixture.fetcher.awaitAll()

            val pin = fixture.pin(queued)
            assertNull(pin.offlineCopy)
            assertNull(pin.error)
            assertEquals(2, fixture.sourceLoader.requests.get())
            assertEquals(emptyMap(), fixture.fetcher.progress.value)
            // The stop is no failure.
            assertTrue(fixture.log.messages.none { it.startsWith("Failed") })
        }

    @Test
    fun `a download of the setting stops when the network turns metered`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.sourceLoader.gate = CompletableDeferred()
        fixture.service.pinByRule(mapOf(TEST_TAG to TEST_ACCOUNT_ID)).bind()
        fixture.fetcher.launch(TEST_TAG)
        fixture.fetcher.progress.first { TEST_TAG in it }

        // The network turns metered.
        fixture.allowsRuleFetches.value = false
        fixture.fetcher.awaitAll()

        val pin = fixture.pin()
        assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
        assertNull(pin.offlineCopy)
        assertNull(pin.error)
        assertEquals(emptyList(), fixture.fileNames())
        assertEquals(emptyMap(), fixture.fetcher.progress.value)
        // The stop is no failure.
        assertTrue(fixture.log.messages.none { it.startsWith("Failed") })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a download by hand goes on when the network turns metered`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        fixture.service.pin(TEST_TAG).bind()
        fixture.fetcher.progress.first { TEST_TAG in it }

        // The network turns metered.
        fixture.allowsRuleFetches.value = false
        runCurrent()
        gate.complete(Unit)
        fixture.fetcher.awaitAll()

        val pin = fixture.pin()
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a download of the setting pinned by hand meanwhile goes on`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val gate = CompletableDeferred<Unit>()
        fixture.sourceLoader.gate = gate
        fixture.service.pinByRule(mapOf(TEST_TAG to TEST_ACCOUNT_ID)).bind()
        val job = fixture.fetcher.launch(TEST_TAG)
        fixture.fetcher.progress.first { TEST_TAG in it }

        // Gets the running fetch back.
        fixture.service.pin(TEST_TAG).bind()
        // The network turns metered.
        fixture.allowsRuleFetches.value = false
        runCurrent()
        assertTrue(job.isActive)
        gate.complete(Unit)
        fixture.fetcher.awaitAll()

        val pin = fixture.pin()
        assertEquals(AttachmentOfflineKeptBy.PINNED, pin.keptBy)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
        assertEquals(1, fixture.sourceLoader.requests.get())
    }
}

private val CONTENT = "offline attachment".encodeToByteArray()

private val OTHER_CONTENT = "the attachment, changed".encodeToByteArray()

/** Several pieces long, so the sealing reads it more than once. */
private const val LARGE_CONTENT_SIZE = 512 * 1024

/** Holds every write at its first read until the [release]. */
private fun FakeSourceLoader.holdFirstRead(
    reading: CompletableDeferred<Unit>,
    release: CountDownLatch,
) {
    onFirstRead = {
        reading.complete(Unit)
        release.await()
    }
}
