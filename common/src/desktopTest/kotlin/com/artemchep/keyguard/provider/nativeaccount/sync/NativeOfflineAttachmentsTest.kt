package com.artemchep.keyguard.provider.nativeaccount.sync

import arrow.core.Either
import com.artemchep.keyguard.common.exception.NativeAttachmentUnreadableException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AttachmentsOfflineAll
import com.artemchep.keyguard.common.model.AttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentFetch
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineKeptBy
import com.artemchep.keyguard.common.service.attachment.offline.FakeNetworkGate
import com.artemchep.keyguard.common.service.attachment.offline.FakeSourceLoader
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.common.service.attachment.offline.OfflineTestDirProvider
import com.artemchep.keyguard.common.service.attachment.offline.RecordingFetcher
import com.artemchep.keyguard.common.service.attachment.offline.impl.AttachmentOfflineRepositoryImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentFetcherImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentFileStoreImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentReconcilerImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentServiceImpl
import com.artemchep.keyguard.common.service.attachment.offline.offlineAttachmentFingerprint
import com.artemchep.keyguard.common.service.attachment.offline.writeTestCopy
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflinePolicy
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipherRepositoryImpl
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.core.store.bitwarden.ServiceTokenRepositoryImpl
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.provider.nativeaccount.NativeImportFiles
import com.artemchep.keyguard.provider.nativeaccount.NativeImportTarget
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.nativeFilePlan
import com.artemchep.keyguard.provider.nativeaccount.openAsDownload
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.intakeOf
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.testNativeAttachmentStore
import com.artemchep.keyguard.test.RecordingLogRepository
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.encoding.Base64
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeBytes
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

@Suppress("TooManyFunctions") // One test per pin, transfer and recovery scenario on the same three devices.
class NativeOfflineAttachmentsTest {
    @Test
    fun `an offline pin keeps the only local file readable and available to a third device`() = withDevices {
        connected(a, b) { assertTrue(demand.fetch(b.accountId, id)) }
        service.pin(tag).bind()
        jobs.awaitAll()
        assertBound(AttachmentOfflineKeptBy.PINNED)
        assertEquals(0, directory.prepareCount)
        b.now += 25.hours
        b.blobs.sweep(b.accountId)
        assertEquals(0, assertNotNull(NativeStorageUsage(b.manager).usage(b.accountId).first()).elsewhere)
        connected(b, c) { assertTrue(NativeBlobOnDemand(c.sessions).fetch(c.accountId, id)) }
        val key = Base64.decode(checkNotNull(attachment.keyBase64))
        val bytes = c.blobs.open(c.accountId, id, key).buffered().use { it.readByteArray() }
        assertContentEquals(content, bytes)
        service.unpin(tag).bind()
        b.blobs.sweep(b.accountId)
        assertFalse(b.blobs.isHeld(b.accountId, id))
        service.pin(tag).bind()
        service.unpin(tag).bind()
        assertNull(repository.getByTag(tag).bind())
    }

    @Test
    fun `an automatic pin on a local replica needs no network and unpinning preserves the replica`() = withDevices {
        b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.UpTo16MiB)
        settle(listOf(a, b))
        assertTrue(b.blobs.isHeld(b.accountId, id))
        allowed.value = false
        reconcile()
        assertBound(AttachmentOfflineKeptBy.RULE)
        policy.value = policy.value.copy(enabled = false)
        reconcile()
        assertNull(repository.getByTag(tag).bind())
        b.now += 25.hours
        b.blobs.sweep(b.accountId)
        assertTrue(b.blobs.isHeld(b.accountId, id))
        assertEquals(0, directory.prepareCount)
    }

    @Test
    fun `a local pin cannot start a transfer if the file disappears after planning`() = withDevices {
        connected(a, b) {
            assertTrue(demand.fetch(b.accountId, id))
            service.pinByRule(mapOf(tag to b.accountId)).bind()
            val pin = assertNotNull(repository.getByTag(tag).bind())
            assertTrue(native.checkHeld(pin, id))
            blobFile().deleteExisting()
            native.retain(pin, attachment, id, AttachmentFetch.LocalOnly) { _, _ -> error("Unexpected download") }
            assertFalse(b.blobs.isHeld(b.accountId, id))
            assertNull(repository.getByTag(tag).bind()?.nativeBlobId)
        }
    }

    @Test
    fun `automatic pins respect the network and debit the shared writer once`() = withDevices(shared = true) {
        allowed.value = false
        reconcile()
        assertEquals(OfflineAttachmentStatus.WaitingForNetwork, service.status(tag).first())
        assertFalse(b.blobs.isHeld(b.accountId, id))
        val before = b.intakeOf(a.person, IntakeKind.Entries)
        allowed.value = true
        connected(a, b) { reconcile() }
        assertBound(AttachmentOfflineKeptBy.RULE)
        assertEquals(before + nativeBlobStoredSize(content.size.toLong()), b.intakeOf(a.person, IntakeKind.Entries))
        service.pin(tag).bind()
        jobs.awaitAll()
        policy.value = policy.value.copy(enabled = false)
        reconcile()
        assertBound(AttachmentOfflineKeptBy.PINNED)
    }

    @Test
    fun `the all attachments setting cannot bypass exhausted shared intake but a manual pin can`() =
        withDevices(shared = true, exhausted = true) {
            connected(a, b) {
                // Both the first denial and a cached denial should release the waiter
                // without waiting for the much longer peer stall timeout.
                withTimeout(10_000) {
                    repeat(2) {
                        assertFalse(b.sessions.fetchOnDemand(b.accountId, id, 60_000, automatic = true) { _, _ -> })
                    }
                }
                reconcile()
                assertFalse(b.blobs.isHeld(b.accountId, id))
                service.pin(tag).bind()
                jobs.awaitAll()
            }
            assertBound(AttachmentOfflineKeptBy.PINNED)
        }

    @Test
    fun `a manual pin joining an automatic fetch uses its own allowance`() =
        withDevices(shared = true, exhausted = true) {
            val checking = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            b.blobs.onRecoveryClaim = { _, owner ->
                if (owner) {
                    checking.complete(Unit)
                    resume.await()
                }
            }
            connected(a, b) {
                service.pinByRule(mapOf(tag to b.accountId)).bind()
                jobs.launch(tag)
                withTimeout(10_000) { checking.await() }
                service.pin(tag).bind()
                resume.complete(Unit)
                jobs.awaitAll()
            }
            assertBound(AttachmentOfflineKeptBy.PINNED)
        }

    @Test
    fun `opening a lost offline file restores its pin before the next sweep`() = withDevices {
        connected(a, b) {
            service.pin(tag).bind()
            jobs.awaitAll()
        }
        assertBound(AttachmentOfflineKeptBy.PINNED)
        val original = repository.getByTag(tag).bind()?.pinId
        blobFile().deleteExisting()
        connected(a, b) {
            val opened = native.openAsDownload(tag.localCipherId, attachment)
            assertContentEquals(content, assertIs<Either.Right<ByteArray>>(opened).value)
        }
        assertEquals(original, repository.getByTag(tag).bind()?.pinId)
        b.now += 25.hours
        b.blobs.sweep(b.accountId)
        assertBound(AttachmentOfflineKeptBy.PINNED)
        assertEquals(0, directory.prepareCount)
    }

    @Test
    fun `a failed ordinary open of a damaged pin offers retry`() = withDevices {
        connected(a, b) {
            service.pin(tag).bind()
            jobs.awaitAll()
        }
        assertBound(AttachmentOfflineKeptBy.PINNED)
        blobFile().writeBytes(byteArrayOf(1))
        assertIs<Either.Left<Throwable>>(native.openAsDownload(tag.localCipherId, attachment))
        assertEquals(OfflineAttachmentStatus.Failed, service.status(tag).first())
        connected(a, b) {
            service.retry(tag).bind()
            jobs.awaitAll()
        }
        assertBound(AttachmentOfflineKeptBy.PINNED)
        service.unpin(tag).bind()
        reconcile()
        assertBound(AttachmentOfflineKeptBy.RULE)
        blobFile().writeBytes(byteArrayOf(1))
        assertIs<Either.Left<Throwable>>(native.openAsDownload(tag.localCipherId, attachment))
        assertEquals(OfflineAttachmentStatus.Failed, service.status(tag).first())
    }

    @Test
    fun `an ordinary download never commits to a replacement pin`() = withDevices {
        val tags = mapOf(tag to b.accountId)
        service.pinByRule(tags).bind()
        val original = assertNotNull(repository.getByTag(tag).bind())
        b.onBlobPiece = { _, _, _, _ ->
            b.onBlobPiece = { _, _, _, _ -> }
            service.unpin(tag).bind()
            service.pinByRule(tags).bind()
        }
        connected(a, b) {
            val opened = native.openAsDownload(tag.localCipherId, attachment)
            assertContentEquals(content, assertIs<Either.Right<ByteArray>>(opened).value)
        }
        val replacement = assertNotNull(repository.getByTag(tag).bind())
        assertTrue(original.pinId != replacement.pinId)
        assertNull(replacement.nativeBlobId)
        reconcile()
        assertBound(AttachmentOfflineKeptBy.RULE)
    }

    @Test
    fun `losing a pinned file while metered clears availability until the next download`() = withDevices {
        connected(a, b) { reconcile() }
        assertBound(AttachmentOfflineKeptBy.RULE)
        blobFile().deleteExisting()
        allowed.value = false
        reconcile()
        assertEquals(OfflineAttachmentStatus.WaitingForNetwork, service.status(tag).first())
        allowed.value = true
        connected(a, b) { reconcile() }
        assertBound(AttachmentOfflineKeptBy.RULE)
    }

    @Test
    fun `a bad key keeps good bytes and retry replaces damaged bytes from a peer`() = withDevices {
        connected(a, b) { assertTrue(demand.fetch(b.accountId, id)) }
        val wrong = Random(3).nextBytes(32)
        assertFailsWith<NativeAttachmentUnreadableException> {
            b.blobs.readAttachment(b.accountId, id, wrong) { it.readByteArray() }
        }
        assertTrue(wrong.all { it == 0.toByte() })
        assertTrue(b.blobs.isHeld(b.accountId, id))
        blobFile().writeBytes(byteArrayOf(1))
        service.pin(tag).bind()
        jobs.awaitAll()
        assertEquals(OfflineAttachmentStatus.Failed, service.status(tag).first())
        assertFalse(b.blobs.isHeld(b.accountId, id))
        connected(a, b) {
            service.retry(tag).bind()
            jobs.awaitAll()
        }
        assertBound(AttachmentOfflineKeptBy.PINNED)
    }

    @Test
    fun `a closed gate releases a running automatic fetch without failing its pin`() = withDevices {
        b.onBlobPiece = { _, _, _, _ -> allowed.value = false }
        connected(a, b) { reconcile() }
        assertEquals(OfflineAttachmentStatus.WaitingForNetwork, service.status(tag).first())
        assertNull(repository.getByTag(tag).bind()?.error)
        b.onBlobPiece = { _, _, _, _ -> }
        allowed.value = true
        connected(a, b) { reconcile() }
        assertBound(AttachmentOfflineKeptBy.RULE)
    }

    @Test
    fun `a legacy offline copy stays readable until a verified native file replaces it`() = withDevices {
        val old = files.writeTestCopy(b.accountId, content)
        val copy = AttachmentOfflineEntity.Copy(
            old.fileId,
            Base64.encode(old.key),
            offlineAttachmentFingerprint(attachment),
            old.plainSize,
            b.now,
        )
        repository.insertIfAbsent(
            AttachmentOfflineEntity(
                tag.localCipherId,
                tag.attachmentId,
                b.accountId,
                "old",
                b.now,
                offlineCopy = copy,
            ),
        ).bind()
        reconcile()
        assertEquals(copy, repository.getByTag(tag).bind()?.offlineCopy)
        assertEquals(OfflineAttachmentStatus.Available, service.status(tag).first())
        val bytes = files.openPlaintext(b.accountId, old.fileId, old.key).use { it.readByteArray() }
        assertContentEquals(content, bytes)
        connected(a, b) { reconcile() }
        assertBound(AttachmentOfflineKeptBy.PINNED)
        assertFalse(files.exists(b.accountId, old.fileId))
    }

    private fun withDevices(
        shared: Boolean = false,
        exhausted: Boolean = false,
        block: suspend Fixture.() -> Unit,
    ) = runBlocking(Dispatchers.Default) {
        val a = if (shared) shareableHost("A") else firstDevice("A")
        val collection = if (shared) a.hostCreate("Work") else null
        val b = if (shared) inviteGuest(a, "B") else pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            if (collection != null) {
                a.hostGrant(collection, b.person, GrantLevel.View)
                handOver(a, b)
            }
            val content = Random(14).nextBytes(5 * 1024 * 1024)
            val target = NativeImportTarget(a)
            target.write(
                nativeFilePlan("sample"),
                NativeImportFiles { Buffer().apply { write(content) } },
                collectionId = collection?.toString(),
            )
            settle(listOf(a, b, c))
            if (exhausted) {
                b.intakeLimits = IntakeLimits(entries = b.intakeOf(a.person, IntakeKind.Entries))
                b.restart()
            }
            val cipher = checkNotNull(b.cipher(target.items().single().cipherId)).data_
            Fixture(a, b, c, scope, cipher, content).block()
        } finally {
            scope.cancel()
            listOf(a, b, c).forEach {
                it.driver.close()
                it.blobRoot.toFile().deleteRecursively()
            }
        }
    }

    private class Fixture(
        val a: SyncDevice,
        val b: SyncDevice,
        val c: SyncDevice,
        scope: CoroutineScope,
        cipher: BitwardenCipher,
        val content: ByteArray,
    ) {
        val attachment = cipher.attachments.single() as BitwardenCipher.Attachment.Remote
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        val tag = AttachmentOfflineEntity.Tag(cipher.cipherId, attachment.id)
        val demand = NativeBlobOnDemand(b.sessions, stallMillis = 3_000)
        val repository = AttachmentOfflineRepositoryImpl(b.manager, Dispatchers.Unconfined)
        val directory = OfflineTestDirProvider(b.blobRoot)
        val allowed = MutableStateFlow(true)
        val policy = MutableStateFlow(AttachmentsOfflineAll(true, AttachmentsOfflineMaxSize.DEFAULT))
        private val ciphers = BitwardenCipherRepositoryImpl(b.manager, Dispatchers.Unconfined)
        private val gate = FakeNetworkGate(allowed)
        private val crypto = CryptoGeneratorJvm()
        private val log = RecordingLogRepository()
        val native = testNativeAttachmentStore(b.manager, b.blobs, demand, log)
        val files = OfflineAttachmentFileStoreImpl(directory, crypto)
        val jobs = RecordingFetcher(
            OfflineAttachmentFetcherImpl(
                scope,
                repository,
                ciphers,
                object : DownloadAttachmentMetadata {
                    override fun invoke(request: DownloadAttachmentRequest) = error("Unexpected copy download")
                },
                FakeSourceLoader(),
                files,
                Base64ServiceImpl(),
                gate,
                log,
                native,
            ),
        )
        val service = OfflineAttachmentServiceImpl(scope, repository, ciphers, files, jobs, gate, crypto)
        private val reconciler = OfflineAttachmentReconcilerImpl(
            repository,
            ciphers,
            ServiceTokenRepositoryImpl(b.manager, Dispatchers.Unconfined),
            files,
            jobs,
            service,
            object : GetAttachmentsOfflinePolicy {
                override fun invoke() = policy
            },
            gate,
            log,
        )

        suspend fun blobFile(): Path =
            Path.of(b.blobs.blobDirectory(b.accountId).path.toKotlinxIoPath().toString(), id.toString())

        suspend fun reconcile() {
            reconciler.reconcile(b.accountId, true).bind()
            jobs.awaitAll()
        }

        suspend fun assertBound(reason: AttachmentOfflineKeptBy) {
            val pin = assertNotNull(repository.getByTag(tag).bind())
            assertEquals(reason, pin.keptBy)
            assertNull(pin.offlineCopy)
            assertEquals(id, pin.nativeBlobId, "Pin error ${pin.error}, log ${log.messages}")
            assertTrue(b.blobs.isHeld(b.accountId, id))
            assertEquals(OfflineAttachmentStatus.Available, service.status(tag).first())
        }

        suspend fun connected(
            from: SyncDevice,
            to: SyncDevice,
            block: suspend () -> Unit,
        ) = coroutineScope {
            val connection = link(from, to, AtomicLong())
            try {
                block()
            } finally {
                connection.link.cut()
                connection.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }
}
