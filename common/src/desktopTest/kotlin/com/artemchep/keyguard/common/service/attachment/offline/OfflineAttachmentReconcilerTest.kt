package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@Suppress("TooManyFunctions")
class OfflineAttachmentReconcilerTest {
    @Test
    fun `pins of deleted items and attachments go with their files`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG)
        val deleted = fixture.pinAndAwait()
        fixture.pinAndAwait(OTHER_TAG)
        assertEquals(2, fixture.fileNames().size)

        // The pin goes with its item, and the sweep deletes
        // its file once the file is past the grace period.
        fixture.deleteCipher()
        assertNull(fixture.repository.getByTag(deleted.tag).bind())
        fixture.makeStale(checkNotNull(deleted.offlineCopy).fileId)
        fixture.putCipher(CONTENT, tag = OTHER_TAG, attachments = emptyList())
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
        fixture.reconcileAndAwait()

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
        fixture.reconcileAndAwait()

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
        fixture.reconcileAndAwait()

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
            fixture.reconcileAndAwait()
        }
        assertEquals(3, fixture.pin().error?.attempt)

        fixture.reconcileAndAwait()
        assertEquals(4, fixture.pin().error?.attempt)

        // Out of attempts.
        fixture.reconcileAndAwait()
        assertEquals(4, fixture.sourceLoader.requests.get())

        // A sync starts the count anew.
        fixture.reconcileAndAwait(resetAttempts = true)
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
        fixture.reconcileAndAwait()
        assertEquals(DownloadInfoEntity.Error(code = 404, attempt = 1), fixture.pin().error)
        assertEquals(1, fixture.sourceLoader.requests.get())

        fixture.reconcileAndAwait(resetAttempts = true)
        val pin = fixture.pin()
        assertNull(pin.error)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @Test
    fun `a sync reconciles the copies of its account only`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.addAccount("account-2")
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG, accountId = "account-2")
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.NotFound, null, null)
        fixture.pinAndAwait()
        fixture.pinAndAwait(OTHER_TAG)
        // An old file of the other account that nothing refers to.
        val orphan = fixture.fileStore.writeTestCopy(
            accountId = "account-2",
            plaintext = CONTENT,
        )
        fixture.makeStale(orphan.fileId, accountId = "account-2")

        fixture.sourceLoader.failure = null
        fixture.reconcileAndAwait(accountId = TEST_ACCOUNT_ID, resetAttempts = true)

        val pin = fixture.pin()
        assertNull(pin.error)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
        // The other account keeps its failure, its attempts and its files.
        assertEquals(DownloadInfoEntity.Error(code = 404, attempt = 1), fixture.pin(OTHER_TAG).error)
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

        val launched = fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        val second = assertNotNull(fixture.pin().offlineCopy)
        fixture.fileStore.delete(TEST_ACCOUNT_ID, second.fileId)
        // The app launches the reconciler again each time it starts.
        launched.cancel()
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)

        assertEquals(second, fixture.pin().offlineCopy)
        assertEquals(2, fixture.sourceLoader.requests.get())
    }

    @Test
    fun `the setting pins every synced attachment`() = withOfflineAttachmentFixture { fixture ->
        val trashed = AttachmentOfflineEntity.Tag("cipher-trash", "attachment-trash")
        fixture.addAccount()
        fixture.addAccount("account-2")
        fixture.putCipher(
            content = CONTENT,
            attachments = listOf(
                remoteAttachment(TEST_ATTACHMENT_ID, size = CONTENT.size.toLong()),
                // Waits for its upload.
                BitwardenCipher.Attachment.Local(
                    id = "attachment-local",
                    url = "file:///attachment.bin",
                    fileName = "attachment.bin",
                ),
            ),
        )
        fixture.putCipher(CONTENT, tag = OTHER_TAG, accountId = "account-2")
        fixture.putCipher(CONTENT, tag = trashed, deletedDate = Instant.parse("2024-02-01T00:00:00Z"))
        fixture.putCipher(
            content = CONTENT,
            tag = AttachmentOfflineEntity.Tag("cipher-deleted", "attachment-deleted"),
            serviceDeleted = true,
        )

        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()

        val pins = fixture.repository.getAll().bind()
        val tags = setOf(TEST_TAG, OTHER_TAG, trashed)
        assertEquals(tags, pins.map { it.tag }.toSet())
        assertEquals(tags, fixture.fetcher.launched.toSet())
        pins.forEach { pin ->
            assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
            assertContentEquals(CONTENT, fixture.readCopy(pin))
        }
    }

    @Test
    fun `the setting leaves the pins that exist to their rules`() = withOfflineAttachmentFixture { fixture ->
        val failed = OTHER_TAG
        val unpinned = AttachmentOfflineEntity.Tag("cipher-3", "attachment-3")
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = failed)
        fixture.putCipher(CONTENT, tag = unpinned)
        val manual = fixture.pinAndAwait()
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.NotFound, null, null)
        fixture.pinAndAwait(failed)

        fixture.sourceLoader.failure = null
        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()

        // A pin by hand stays one.
        assertEquals(manual, fixture.pin())
        // A failure that cannot be retried still waits for a sync.
        assertEquals(DownloadInfoEntity.Error(code = 404, attempt = 1), fixture.pin(failed).error)
        assertEquals(AttachmentOfflineKeptBy.RULE, fixture.pin(unpinned).keptBy)
        assertEquals(3, fixture.sourceLoader.requests.get())
    }

    @Test
    fun `the setting pins the attachments of the synced account only`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.addAccount("account-2")
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG, accountId = "account-2")

        fixture.offlineAll.value = true
        fixture.reconcileAndAwait(accountId = TEST_ACCOUNT_ID, resetAttempts = true)

        assertEquals(listOf(TEST_TAG), fixture.repository.getAll().bind().map { it.tag })
        assertEquals(setOf(TEST_TAG), fixture.fetcher.launched.toSet())
        assertNull(fixture.repository.getByTag(OTHER_TAG).bind())
    }

    @Test
    fun `turning the setting off removes the pins it made`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG)
        val manual = fixture.pinAndAwait()
        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()
        assertEquals(2, fixture.fileNames().size)

        fixture.offlineAll.value = false
        fixture.reconcileAndAwait()

        assertEquals(listOf(manual), fixture.repository.getAll().bind())
        assertEquals(listOf("${checkNotNull(manual.offlineCopy).fileId}.bin"), fixture.fileNames())
        assertContentEquals(CONTENT, fixture.readCopy(manual))
    }

    @Test
    fun `turning the setting off in a sync unpins its account only`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.addAccount("account-2")
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG, accountId = "account-2")
        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()

        fixture.offlineAll.value = false
        fixture.reconcileAndAwait(accountId = TEST_ACCOUNT_ID, resetAttempts = true)

        val pin = fixture.pin(OTHER_TAG)
        assertEquals(listOf(pin), fixture.repository.getAll().bind())
        assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
        assertEquals(emptyList(), fixture.fileNames())
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @Test
    fun `a change of the setting reconciles every account`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.addAccount("account-2")
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG, accountId = "account-2")
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        assertEquals(emptyList(), fixture.repository.getAll().bind())

        fixture.offlineAll.value = true
        awaitLaunchedRun(fixture)
        val pins = fixture.repository.getAll().bind()
        assertEquals(setOf(TEST_TAG, OTHER_TAG), pins.map { it.tag }.toSet())
        assertTrue(pins.all { it.keptBy == AttachmentOfflineKeptBy.RULE })
        assertEquals(1, fixture.fileNames().size)
        assertEquals(1, fixture.fileNames("account-2").size)

        fixture.offlineAll.value = false
        awaitLaunchedRun(fixture)
        assertEquals(emptyList(), fixture.repository.getAll().bind())
        assertEquals(emptyList(), fixture.fileNames())
        assertEquals(emptyList(), fixture.fileNames("account-2"))
    }

    @Test
    fun `the setting fetches a new pin once`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.sourceLoader.failure = HttpException(HttpStatusCode.InternalServerError, null, null)

        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()

        assertEquals(listOf(TEST_TAG), fixture.fetcher.launched)
        assertEquals(1, fixture.sourceLoader.requests.get())
        assertEquals(1, fixture.pin().error?.attempt)
    }

    @Test
    fun `turning the setting off goes on after a copy fails to go`() = withOfflineAttachmentFixture { fixture ->
        val tags = listOf(TEST_TAG, OTHER_TAG, AttachmentOfflineEntity.Tag("cipher-3", "attachment-3"))
        fixture.addAccount()
        tags.forEach { tag -> fixture.putCipher(CONTENT, tag = tag) }
        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()
        assertEquals(3, fixture.fileNames().size)
        val failingFileId = checkNotNull(fixture.pin(TEST_TAG).offlineCopy).fileId

        val fileStore = FailingDeleteFileStore(fixture.fileStore, failingFileId)
        val reconciler = fixture.createReconciler(
            service = fixture.createService(fileStore = fileStore),
        )
        fixture.offlineAll.value = false
        reconciler.reconcile().bind()

        // The pins go, and the other copies with them. The
        // sweep deletes the file that failed to go later.
        assertEquals(emptyList(), fixture.repository.getAll().bind())
        assertEquals(listOf("$failingFileId.bin"), fixture.fileNames())
        assertTrue(
            fixture.log.messages.any { it.startsWith("Failed to remove the offline attachments of the setting") },
        )
    }

    @Test
    fun `a pin the setting failed to remove gets no fetch`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()
        val failing = fixture.pin()

        val reconciler = fixture.createReconciler(
            service = FailingUnpinByRuleService(fixture.service),
        )
        fixture.offlineAll.value = false
        reconciler.reconcile().bind()
        assertEquals(listOf(failing), fixture.repository.getAll().bind())
        assertTrue(
            fixture.log.messages.any { it.startsWith("Failed to remove the offline attachments of the setting") },
        )

        // A sync neither retries nor fetches the copy the user asked to remove.
        val error = DownloadInfoEntity.Error(code = 404, attempt = 1)
        fixture.fileStore.delete(TEST_ACCOUNT_ID, checkNotNull(failing.offlineCopy).fileId)
        fixture.repository.updateError(TEST_TAG, failing.pinId, error).bind()
        fixture.fetcher.launched.clear()
        fixture.reconcileAndAwait(accountId = TEST_ACCOUNT_ID, resetAttempts = true, reconciler = reconciler)

        assertEquals(emptyList(), fixture.fetcher.launched)
        assertEquals(error, fixture.pin().error)
    }

    @Test
    fun `a relaunch applies the setting again after a failure`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()
        assertEquals(AttachmentOfflineKeptBy.RULE, fixture.pin().keptBy)

        val reconciler = fixture.createReconciler(
            service = FailingUnpinByRuleService(fixture.service, failures = 1),
        )
        fixture.offlineAll.value = false
        val launched = reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture, reconciler)
        assertEquals(AttachmentOfflineKeptBy.RULE, fixture.pin().keptBy)

        // The app launches the reconciler again each time it starts.
        launched.cancel()
        reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture, reconciler)

        assertEquals(emptyList(), fixture.repository.getAll().bind())
        assertEquals(emptyList(), fixture.fileNames())
    }

    @Test
    fun `a change that failed in part does not hide the next one`() = withOfflineAttachmentFixture { fixture ->
        val tags = setOf(TEST_TAG, OTHER_TAG, AttachmentOfflineEntity.Tag("cipher-3", "attachment-3"))
        fixture.addAccount()
        tags.forEach { tag -> fixture.putCipher(CONTENT, tag = tag) }
        val fileStore = FailingDeleteFileStore(fixture.fileStore)
        val reconciler = fixture.createReconciler(
            service = fixture.createService(fileStore = fileStore),
        )
        fixture.offlineAll.value = true
        reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture, reconciler)
        assertEquals(tags, fixture.repository.getAll().bind().map { it.tag }.toSet())

        // The pins go, one copy fails to go.
        fileStore.failingFileId = checkNotNull(fixture.pin(TEST_TAG).offlineCopy).fileId
        fixture.offlineAll.value = false
        awaitLaunchedRun(fixture, reconciler)
        assertEquals(emptyList(), fixture.repository.getAll().bind())

        fixture.offlineAll.value = true
        awaitLaunchedRun(fixture, reconciler)
        val pins = fixture.repository.getAll().bind()
        assertEquals(tags, pins.map { it.tag }.toSet())
        pins.forEach { pin ->
            assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
            assertContentEquals(CONTENT, fixture.readCopy(pin))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the changes during a run collapse to the latest one`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        val pinByRuleCalls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val offlineAll = Channel<Boolean>(Channel.UNLIMITED)
        val reconciler = fixture.createReconciler(
            service = HookedPinByRuleService(
                delegate = fixture.service,
                before = {
                    pinByRuleCalls.incrementAndGet()
                    gate.await()
                },
            ),
            offlineAll = offlineAll.receiveAsFlow(),
            // Complete, so the launched job ends with the channel.
            maxSize = flowOf(AttachmentsOfflineMaxSize.DEFAULT),
            networkGate = FakeNetworkGate(fixture.allowsRuleFetches.take(1)),
        )
        offlineAll.send(true)
        val launched = reconciler.launch(backgroundScope)
        runCurrent()
        // The user turns it off and on again while the run waits.
        offlineAll.send(false)
        offlineAll.send(true)
        offlineAll.close()
        runCurrent()
        gate.complete(Unit)
        launched.join()
        fixture.fetcher.awaitAll()

        assertEquals(1, pinByRuleCalls.get())
        val pin = fixture.pin()
        assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @Test
    fun `an item that goes during the run gets no pin`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(CONTENT, tag = OTHER_TAG)
        val reconciler = fixture.createReconciler(
            service = HookedPinByRuleService(
                delegate = fixture.service,
                // As a deletion between the read of the vault and the insert.
                before = { fixture.deleteCipher() },
            ),
        )

        fixture.offlineAll.value = true
        fixture.reconcileAndAwait(reconciler = reconciler)

        // The other pins of the batch stay.
        assertEquals(listOf(OTHER_TAG), fixture.repository.getAll().bind().map { it.tag })
        assertEquals(listOf(OTHER_TAG), fixture.fetcher.launched)
        assertEquals(1, fixture.fileNames().size)
    }

    @Test
    fun `the setting skips the attachments above the maximum size`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(LARGE_CONTENT, tag = OTHER_TAG)

        // The attachment at the limit counts.
        fixture.maxSize.value = CONTENT.size.toLong()
        fixture.offlineAll.value = true
        fixture.reconcileAndAwait()

        assertEquals(listOf(TEST_TAG), fixture.repository.getAll().bind().map { it.tag })
        assertEquals(listOf(TEST_TAG), fixture.fetcher.launched)
        assertEquals(1, fixture.sourceLoader.requests.get())
        assertContentEquals(CONTENT, fixture.readCopy(fixture.pin()))
    }

    @Test
    fun `lowering the maximum size removes the pins that no longer fit`() = withOfflineAttachmentFixture { fixture ->
        val large = OTHER_TAG
        val largeManual = AttachmentOfflineEntity.Tag("cipher-3", "attachment-3")
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(LARGE_CONTENT, tag = large)
        fixture.putCipher(LARGE_CONTENT, tag = largeManual)
        val manual = fixture.pinAndAwait(largeManual)
        fixture.offlineAll.value = true
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        assertEquals(setOf(TEST_TAG, large, largeManual), fixture.repository.getAll().bind().map { it.tag }.toSet())
        assertEquals(3, fixture.fileNames().size)

        fixture.maxSize.value = SMALL_MAX_SIZE
        awaitLaunchedRun(fixture)

        val small = fixture.pin()
        assertEquals(AttachmentOfflineKeptBy.RULE, small.keptBy)
        assertEquals(setOf(small, manual), fixture.repository.getAll().bind().toSet())
        val fileNames = listOf(small, manual).map { "${checkNotNull(it.offlineCopy).fileId}.bin" }
        assertEquals(fileNames.sorted(), fixture.fileNames())
        assertContentEquals(LARGE_CONTENT, fixture.readCopy(manual))
    }

    @Test
    fun `a failed listing of the directories still applies a lower maximum size`() =
        withOfflineAttachmentFixture { fixture ->
            fixture.addAccount()
            fixture.putCipher(CONTENT)
            fixture.putCipher(LARGE_CONTENT, tag = OTHER_TAG)
            fixture.offlineAll.value = true
            fixture.reconcileAndAwait()
            assertEquals(2, fixture.fileNames().size)
            // Left by an account that is gone.
            val orphan = fixture.fileStore.writeTestCopy(
                accountId = "account-gone",
                plaintext = CONTENT,
            )

            val reconciler = fixture.createReconciler(
                fileStore = FailingAccountIdsFileStore(fixture.fileStore),
            )
            fixture.maxSize.value = SMALL_MAX_SIZE
            fixture.reconcileAndAwait(reconciler = reconciler)

            val small = fixture.pin()
            assertEquals(listOf(small), fixture.repository.getAll().bind())
            assertEquals(listOf("${checkNotNull(small.offlineCopy).fileId}.bin"), fixture.fileNames())
            // With no listing, the run purges nothing.
            assertEquals(listOf("${orphan.fileId}.bin"), fixture.fileNames("account-gone"))
            assertTrue(
                fixture.log.messages.any { it.startsWith("Failed to list the offline attachment directories") },
            )
        }

    @Test
    fun `raising the maximum size pins the attachments it skipped`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.putCipher(LARGE_CONTENT, tag = OTHER_TAG)
        fixture.maxSize.value = SMALL_MAX_SIZE
        fixture.offlineAll.value = true
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        assertEquals(listOf(TEST_TAG), fixture.repository.getAll().bind().map { it.tag })

        fixture.maxSize.value = AttachmentsOfflineMaxSize.NO_LIMIT
        awaitLaunchedRun(fixture)

        val pins = fixture.repository.getAll().bind()
        assertEquals(setOf(TEST_TAG, OTHER_TAG), pins.map { it.tag }.toSet())
        assertTrue(pins.all { it.keptBy == AttachmentOfflineKeptBy.RULE })
        assertContentEquals(LARGE_CONTENT, fixture.readCopy(fixture.pin(OTHER_TAG)))
        assertEquals(2, fixture.fileNames().size)
        assertEquals(2, fixture.sourceLoader.requests.get())
    }

    @Test
    fun `an attachment that grows above the maximum size loses its pin in a sync`() =
        withOfflineAttachmentFixture { fixture ->
            fixture.addAccount()
            fixture.putCipher(CONTENT)
            fixture.maxSize.value = SMALL_MAX_SIZE
            fixture.offlineAll.value = true
            fixture.reconcileAndAwait()
            assertEquals(AttachmentOfflineKeptBy.RULE, fixture.pin().keptBy)
            assertEquals(1, fixture.fileNames().size)

            fixture.putCipher(LARGE_CONTENT)
            fixture.fetcher.launched.clear()
            fixture.reconcileAndAwait(accountId = TEST_ACCOUNT_ID, resetAttempts = true)

            assertEquals(emptyList(), fixture.repository.getAll().bind())
            assertEquals(emptyList(), fixture.fileNames())
            assertEquals(emptyList(), fixture.fetcher.launched)
            assertEquals(1, fixture.sourceLoader.requests.get())
        }

    @Test
    fun `a relaunch runs again for a change of the maximum size only`() = withOfflineAttachmentFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.offlineAll.value = true
        val launched = fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        val first = assertNotNull(fixture.pin().offlineCopy)
        // A run would fetch the copy again.
        fixture.fileStore.delete(TEST_ACCOUNT_ID, first.fileId)

        // The app launches the reconciler again each time it starts.
        launched.cancel()
        val relaunched = fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        assertEquals(first, fixture.pin().offlineCopy)
        assertEquals(1, fixture.sourceLoader.requests.get())

        // The maximum size changes while no reconciler runs.
        relaunched.cancel()
        fixture.maxSize.value = AttachmentsOfflineMaxSize.NO_LIMIT
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        val second = assertNotNull(fixture.pin().offlineCopy)
        assertNotEquals(first.fileId, second.fileId)
        assertEquals(2, fixture.sourceLoader.requests.get())
    }
}

/** Fails to list the directories of the accounts. */
private class FailingAccountIdsFileStore(
    private val delegate: OfflineAttachmentFileStore,
) : OfflineAttachmentFileStore by delegate {
    override suspend fun accountIds(): Set<String> = throw IOException("Permission denied")
}

/** Fails to delete the file of the [failingFileId]. */
private class FailingDeleteFileStore(
    private val delegate: OfflineAttachmentFileStore,
    @Volatile
    var failingFileId: String? = null,
) : OfflineAttachmentFileStore by delegate {
    override suspend fun delete(
        accountId: String,
        fileId: String,
    ) {
        if (fileId == failingFileId) {
            throw IOException("Permission denied")
        }
        delegate.delete(accountId, fileId)
    }
}

/** Runs [before] the pins of the setting. */
private class HookedPinByRuleService(
    private val delegate: OfflineAttachmentService,
    private val before: suspend () -> Unit,
) : OfflineAttachmentService by delegate {
    override fun pinByRule(
        accountIdsByTag: Map<AttachmentOfflineEntity.Tag, String>,
    ): IO<Unit> = ioEffect {
        before()
        delegate.pinByRule(accountIdsByTag).bind()
    }
}

/** Fails the unpins of the setting, the first [failures] times. */
private class FailingUnpinByRuleService(
    private val delegate: OfflineAttachmentService,
    failures: Int = Int.MAX_VALUE,
) : OfflineAttachmentService by delegate {
    private val failuresLeft = AtomicInteger(failures)

    override fun unpinByRule(
        tags: Collection<AttachmentOfflineEntity.Tag>,
    ): IO<Unit> = ioEffect {
        if (failuresLeft.getAndDecrement() > 0) {
            error("Failed to unpin")
        }
        delegate.unpinByRule(tags).bind()
    }
}

/**
 * Waits for the run the launched reconciler starts, if any, and its
 * fetches. The run takes the lock first, and runs go one at a time: a run
 * of an account that does not exist waits for it and changes nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun TestScope.awaitLaunchedRun(
    fixture: OfflineAttachmentTestFixture,
    reconciler: OfflineAttachmentReconciler = fixture.reconciler,
) {
    runCurrent()
    fixture.reconcileAndAwait(accountId = "account-none", reconciler = reconciler)
}

private val CONTENT = "offline attachment".encodeToByteArray()

private val OTHER_CONTENT = "the attachment, changed".encodeToByteArray()

private val LARGE_CONTENT = ByteArray(64) { it.toByte() }

/** Above the size of [CONTENT] and below the size of [LARGE_CONTENT]. */
private const val SMALL_MAX_SIZE = 32L
