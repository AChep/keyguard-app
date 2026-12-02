package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class OfflineAttachmentReconcilerTest {
    @Test
    fun `pins of deleted items and attachments go with their files`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT, cipherId = "cipher-1", attachmentId = "attachment-1")
        fixture.putCipher(CONTENT, cipherId = "cipher-2", attachmentId = "attachment-2")
        val deleted = fixture.pinAndAwait(AttachmentOfflineEntity.Tag("cipher-1", "attachment-1"))
        fixture.pinAndAwait(AttachmentOfflineEntity.Tag("cipher-2", "attachment-2"))
        assertEquals(2, fixture.fileNames().size)

        // The pin goes with its item, and the sweep deletes
        // its file once the file is past the grace period.
        fixture.deleteCipher("cipher-1")
        assertNull(fixture.repository.getByTag(deleted.tag).bind())
        fixture.makeStale(checkNotNull(deleted.offlineCopy).fileId)
        fixture.putCipher(CONTENT, cipherId = "cipher-2", attachments = emptyList())
        fixture.reconciler.reconcile().bind()

        assertEquals(emptyList(), fixture.repository.getAll().bind())
        assertEquals(emptyList(), fixture.fileNames())
    }

    @Test
    fun `items in the trash keep their copies`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val pin = fixture.pinAndAwait()

        fixture.putCipher(CONTENT, deletedDate = Instant.parse("2024-02-01T00:00:00Z"))
        fixture.reconciler.reconcile().bind()
        fixture.fetcher.awaitAll()

        assertEquals(pin, fixture.pin())
        assertContentEquals(CONTENT, fixture.readCopy(pin))
        assertEquals(1, fixture.sourceLoader.requests.get())
    }

    @Test
    fun `a changed attachment is fetched again`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.pinAndAwait()

        fixture.putCipher(OTHER_CONTENT)
        fixture.reconciler.reconcile().bind()
        fixture.fetcher.awaitAll()

        val pin = fixture.pin()
        assertEquals("bw:$TEST_ATTACHMENT_ID:${OTHER_CONTENT.size}", pin.offlineCopy?.fingerprint)
        assertContentEquals(OTHER_CONTENT, fixture.readCopy(pin))
        assertEquals(1, fixture.fileNames().size)
    }

    @Test
    fun `a missing file is fetched again`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val first = assertNotNull(fixture.pinAndAwait().offlineCopy)

        fixture.fileStore.delete(TEST_ACCOUNT_ID, first.fileId)
        fixture.reconciler.reconcile().bind()
        fixture.fetcher.awaitAll()

        val pin = fixture.pin()
        assertNotEquals(first.fileId, pin.offlineCopy?.fileId)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @Test
    fun `failed copies are retried until the attempts run out`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.InternalServerError, null, null)
        fixture.pinAndAwait()
        repeat(2) {
            fixture.reconciler.reconcile().bind()
            fixture.fetcher.awaitAll()
        }
        assertEquals(3, fixture.pin().error?.attempt)

        fixture.reconciler.reconcile().bind()
        fixture.fetcher.awaitAll()
        assertEquals(4, fixture.pin().error?.attempt)

        // Out of attempts.
        fixture.reconciler.reconcile().bind()
        fixture.fetcher.awaitAll()
        assertEquals(4, fixture.sourceLoader.requests.get())

        // A sync starts the count anew.
        fixture.reconciler.reconcile(resetAttempts = true).bind()
        fixture.fetcher.awaitAll()
        assertEquals(5, fixture.sourceLoader.requests.get())
        assertEquals(1, fixture.pin().error?.attempt)
    }

    @Test
    fun `a failure that cannot be retried waits for a sync`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.NotFound, null, null)
        fixture.pinAndAwait()

        fixture.sourceLoader.failure = null
        fixture.reconciler.reconcile().bind()
        fixture.fetcher.awaitAll()
        assertEquals(DownloadInfoEntity.Error(code = 404, attempt = 1), fixture.pin().error)
        assertEquals(1, fixture.sourceLoader.requests.get())

        fixture.reconciler.reconcile(resetAttempts = true).bind()
        fixture.fetcher.awaitAll()
        val pin = fixture.pin()
        assertNull(pin.error)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @Test
    fun `a sync reconciles the copies of its account only`() = withOfflineAttachmentFixture { fixture ->
        val other = AttachmentOfflineEntity.Tag("cipher-2", "attachment-2")
        fixture.addAccount()
        fixture.addAccount("account-2")
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, cipherId = "cipher-2", attachmentId = "attachment-2", accountId = "account-2")
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.NotFound, null, null)
        fixture.pinAndAwait()
        fixture.pinAndAwait(other)
        // An old file of the other account that nothing refers to.
        val orphan = fixture.fileStore.writeTestCopy(
            accountId = "account-2",
            plaintext = CONTENT,
        )
        fixture.makeStale(orphan.fileId, accountId = "account-2")

        fixture.sourceLoader.failure = null
        fixture.reconciler.reconcile(accountId = TEST_ACCOUNT_ID, resetAttempts = true).bind()
        fixture.fetcher.awaitAll()

        val pin = fixture.pin()
        assertNull(pin.error)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
        // The other account keeps its failure, its attempts and its files.
        assertEquals(DownloadInfoEntity.Error(code = 404, attempt = 1), fixture.pin(other).error)
        assertEquals(listOf("${orphan.fileId}.bin"), fixture.fileNames("account-2"))
    }

    @Test
    fun `directories of unknown accounts are purged`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val pin = fixture.pinAndAwait()
        // Left by an account that is gone, or by a vault that was created anew.
        fixture.fileStore.writeTestCopy(
            accountId = "account-gone",
            plaintext = CONTENT,
        )
        assertEquals(setOf(TEST_ACCOUNT_ID, "account-gone"), fixture.fileStore.accountIds())

        fixture.reconciler.reconcile().bind()

        assertEquals(setOf(TEST_ACCOUNT_ID), fixture.fileStore.accountIds())
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @Test
    fun `pins of a removed account go with their files`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.pinAndAwait()

        fixture.database.accountQueries.deleteByAccountId(TEST_ACCOUNT_ID)
        fixture.reconciler.reconcile().bind()

        assertEquals(emptyList(), fixture.repository.getAll().bind())
        assertEquals(emptySet(), fixture.fileStore.accountIds())
    }

    @Test
    fun `a removed account loses its pins and purge deletes its copies`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.pinAndAwait()

        // As the removal of an account does.
        fixture.database.accountQueries.deleteByAccountId(TEST_ACCOUNT_ID)
        fixture.reconciler.purge(TEST_ACCOUNT_ID).bind()

        assertEquals(emptyList(), fixture.repository.getAll().bind())
        assertEquals(emptySet(), fixture.fileStore.accountIds())
    }

    @Test
    fun `the unlock reconciles once in the session`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val first = assertNotNull(fixture.pinAndAwait().offlineCopy)
        fixture.fileStore.delete(TEST_ACCOUNT_ID, first.fileId)

        fixture.reconciler.launch(this).join()
        fixture.fetcher.awaitAll()
        val second = assertNotNull(fixture.pin().offlineCopy)
        fixture.fileStore.delete(TEST_ACCOUNT_ID, second.fileId)
        fixture.reconciler.launch(this).join()
        fixture.fetcher.awaitAll()

        assertEquals(second, fixture.pin().offlineCopy)
        assertEquals(2, fixture.sourceLoader.requests.get())
    }
}

private val CONTENT = "offline attachment".encodeToByteArray()

private val OTHER_CONTENT = "the attachment, changed".encodeToByteArray()
