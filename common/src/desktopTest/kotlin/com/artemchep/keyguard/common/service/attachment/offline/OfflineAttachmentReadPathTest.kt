package com.artemchep.keyguard.common.service.attachment.offline

import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AttachmentPreviewException
import com.artemchep.keyguard.common.model.AttachmentPreviewLimits
import com.artemchep.keyguard.common.model.AttachmentPreviewRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentReaderImpl
import com.artemchep.keyguard.common.service.download.BitwardenAttachmentHttpClientProvider
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoaderImpl
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadQueueRequest
import com.artemchep.keyguard.common.service.download.DownloadServiceImpl
import com.artemchep.keyguard.common.service.download.DownloadSnapshotWriter
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.download.UnusedDownloadTask
import com.artemchep.keyguard.common.service.download.awaitCompleteResult
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.session.AttachmentSessionAccess
import com.artemchep.keyguard.common.service.session.BitwardenAttachmentSessionAccess
import com.artemchep.keyguard.common.service.session.NativeAttachmentSessionAccess
import com.artemchep.keyguard.common.service.session.OfflineAttachmentSessionAccess
import com.artemchep.keyguard.common.service.session.testMasterSessionKey
import com.artemchep.keyguard.common.service.staging.SpoolLimits
import com.artemchep.keyguard.common.service.text.impl.Base32ServiceImpl
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentPreviewImpl
import com.artemchep.keyguard.common.usecase.impl.OfflineFirstDownloadAttachmentMetadata
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.crypto.FileEncryptionCodecJvm
import com.artemchep.keyguard.nativecrypto.SealedPieces
import com.artemchep.keyguard.test.MemoryStagingSpoolFactory
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryDestination
import com.artemchep.keyguard.util.io.atomic.AtomicFileDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import java.net.UnknownHostException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class OfflineAttachmentReadPathTest {
    @Test
    fun `offline, the metadata points at the copy without the real source`() = withReadPath { path ->
        val meta = path.metadata(REQUEST).bind()

        assertEquals(DownloadAttachmentRequestData.OfflineCopySource, meta.source)
        assertNull(meta.encryptionKey)
        assertEquals("attachment.bin", meta.name)
        assertEquals(TEST_CIPHER_ID, meta.localCipherId)
        assertEquals(REMOTE_CIPHER_ID, meta.remoteCipherId)
        assertEquals(TEST_ATTACHMENT_ID, meta.attachmentId)
        assertEquals(0, path.realMetadata.requests.get())
    }

    @Test
    fun `offline, the loader writes the copy into a sink`() = withReadPath { path ->
        val meta = path.metadata(REQUEST).bind()
        val output = Buffer()

        val events = path.loader.fileLoader(meta, DownloadWriter.SinkWriter(output)).toList()

        assertIs<Either.Right<String?>>(assertIs<DownloadProgress.Complete>(events.last()).result)
        assertTrue(DownloadProgress.Loading(downloaded = 0L, total = CONTENT.size.toLong()) in events)
        assertContentEquals(CONTENT, output.readByteArray())
        assertEquals(0, path.fallbackLoader.requests.get())
    }

    @Test
    fun `offline, the loader reports the progress of the copy`() = withReadPath(content = LARGE_CONTENT) { path ->
        val meta = path.metadata(REQUEST).bind()
        val output = Buffer()

        val events = path.loader.fileLoader(meta, DownloadWriter.SinkWriter(output)).toList()

        val total = LARGE_CONTENT.size.toLong()
        val progress = events
            .filterIsInstance<DownloadProgress.Loading>()
            .filter { it.downloaded != null }
        assertTrue(progress.all { it.total == total })
        val downloaded = progress.map { checkNotNull(it.downloaded) }
        assertEquals(0L, downloaded.first())
        assertEquals(total, downloaded.last())
        assertTrue(downloaded.size > 2)
        assertTrue(downloaded.zipWithNext().all { (a, b) -> a < b })
        // The last progress is right before the end.
        assertEquals(progress.last(), events[events.lastIndex - 1])
        assertIs<Either.Right<String?>>(assertIs<DownloadProgress.Complete>(events.last()).result)
        assertContentEquals(LARGE_CONTENT, output.readByteArray())
    }

    @Test
    fun `offline, the loader writes the copy into a snapshot`() = withReadPath { path ->
        val meta = path.metadata(REQUEST).bind()

        val bytes = DownloadSnapshotWriter(MemoryStagingSpoolFactory()).use { writer ->
            path.loader.fileLoader(meta, writer)
                .awaitCompleteResult()
                .onLeft { throw it }
            writer.takeSnapshot().use { snapshot ->
                snapshot.openSource().use { it.readByteArray() }
            }
        }

        assertContentEquals(CONTENT, bytes)
        assertEquals(0, path.fallbackLoader.requests.get())
    }

    @Test
    fun `offline, a backup writes the copy into its sink`() = withReadPath { path ->
        // As the backup runner does: a buffered sink it flushes after the load.
        val output = Buffer()
        val sink = object : RawSink by output {}.buffered()

        val meta = path.metadata(REQUEST).bind()
        path.loader.fileLoader(meta, DownloadWriter.SinkWriter(sink))
            .awaitCompleteResult()
            .onLeft { throw it }
        sink.flush()

        assertContentEquals(CONTENT, output.readByteArray())
    }

    @Test
    fun `offline, the loader writes the copy into a file`() = withReadPath(content = LARGE_CONTENT) { path ->
        val meta = path.metadata(REQUEST).bind()
        val destination = path.downloadDestination()

        val result = path.loader.fileLoader(meta, DownloadWriter.LocalPathWriter(destination))
            .awaitCompleteResult()

        assertIs<Either.Right<String?>>(result)
        assertContentEquals(LARGE_CONTENT, Path.of(destination.path.value).readBytes())
        assertEquals(0, path.fallbackLoader.requests.get())
    }

    @Test
    fun `offline, the loader writes the copy into a sealed file`() = withReadPath(content = LARGE_CONTENT) { path ->
        val meta = path.metadata(REQUEST).bind()

        val bytes = path.loadIntoSealedFile(meta)

        assertContentEquals(LARGE_CONTENT, bytes)
        assertEquals(0, path.fallbackLoader.requests.get())
    }

    @Test
    fun `offline, the preview reads a copy of several pieces`() = withReadPath(content = LARGE_CONTENT) { path ->
        val payload = path.preview(PREVIEW_REQUEST).bind()

        assertContentEquals(LARGE_CONTENT, payload.bytes)
        assertEquals(0, path.fallbackLoader.requests.get())
    }

    @Test
    fun `offline, the preview reads the copy`() = withReadPath { path ->
        val payload = path.preview(PREVIEW_REQUEST).bind()

        assertEquals("attachment.bin", payload.fileName)
        assertContentEquals(CONTENT, payload.bytes)
        assertEquals(0, path.realMetadata.requests.get())
        assertEquals(0, path.fallbackLoader.requests.get())
    }

    @Test
    fun `offline, a copy over the preview limit is too large and kept`() = withReadPath(
        content = ByteArray(AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES.toInt() + 1),
    ) { path ->
        assertFailsWith<AttachmentPreviewException.TooLarge> {
            path.preview(PREVIEW_REQUEST).bind()
        }

        assertEquals(path.copy, path.fixture.pin().offlineCopy)
        assertEquals(0, path.fallbackLoader.requests.get())
    }

    @Test
    fun `the download request carries neither the key nor the file`() = withReadPath { path ->
        val manager = RecordingDownloadManager()
        val service = DownloadServiceImpl(
            downloadManager = manager,
            cryptoGenerator = CryptoGeneratorJvm(),
            base32Service = Base32ServiceImpl(),
        )

        service.download(path.metadata(REQUEST).bind()).bind()

        val request = manager.requests.single()
        val source = assertIs<DownloadQueueRequest.Source.Offline>(request.source)
        assertEquals("keyguard-offline://$TEST_CIPHER_ID/$TEST_ATTACHMENT_ID", source.url)
        assertFalse(source.urlIsOneTime)
        assertNull(request.key)
        assertFalse(path.copy.keyBase64 in source.url)
        assertFalse(path.copy.fileId in source.url)
        assertFalse(path.fixture.pin().pinId in source.url)
    }
}

/**
 * Without a valid copy the read path reaches the real source.
 */
@Suppress("TooManyFunctions")
class OfflineAttachmentFallbackTest {
    @Test
    fun `without a pin the real source is used`() = withReadPath(pin = false) { path ->
        path.realMetadata.result = FALLBACK_REQUEST

        val meta = path.metadata(REQUEST).bind()

        assertEquals(FALLBACK_REQUEST, meta)
        assertEquals(1, path.realMetadata.requests.get())
    }

    @Test
    fun `an out of date copy is forgotten, fetched again and read from the real source`() = withReadPath { path ->
        // The attachment changed since the copy was made.
        path.fixture.putCipher(OTHER_CONTENT)
        path.realMetadata.result = FALLBACK_REQUEST
        val gate = path.holdFetches()
        val meta = path.metadata(REQUEST).bind()
        val output = Buffer()

        val result = path.loader.fileLoader(meta, DownloadWriter.SinkWriter(output))
            .awaitCompleteResult()

        assertEquals(DownloadAttachmentRequestData.OfflineCopySource, meta.source)
        assertIs<Either.Right<String?>>(result)
        assertContentEquals(FALLBACK_CONTENT, output.readByteArray())
        path.assertForgotten()

        gate.complete(Unit)
        path.fixture.fetcher.awaitAll()
        val pin = path.fixture.pin()
        assertEquals("bw:$TEST_ATTACHMENT_ID:${OTHER_CONTENT.size}", pin.offlineCopy?.fingerprint)
        assertContentEquals(OTHER_CONTENT, path.fixture.readCopy(pin))
    }

    @Test
    fun `a copy whose file is gone is forgotten, fetched again and read from the real source`() = withReadPath { path ->
        path.fixture.fileStore.delete(TEST_ACCOUNT_ID, path.copy.fileId)
        path.realMetadata.result = FALLBACK_REQUEST
        val gate = path.holdFetches()
        val meta = path.metadata(REQUEST).bind()
        val output = Buffer()

        val result = path.loader.fileLoader(meta, DownloadWriter.SinkWriter(output))
            .awaitCompleteResult()

        assertEquals(DownloadAttachmentRequestData.OfflineCopySource, meta.source)
        assertIs<Either.Right<String?>>(result)
        assertContentEquals(FALLBACK_CONTENT, output.readByteArray())
        path.assertForgotten()

        gate.complete(Unit)
        path.assertInvalidated()
    }

    @Test
    fun `a copy whose key does not decode is forgotten and read from the real source`() = withReadPath { path ->
        val meta = path.metadata(REQUEST).bind()
        val pin = path.fixture.pin()
        path.fixture.repository.updateCopy(
            tag = TEST_TAG,
            pinId = pin.pinId,
            copy = path.copy.copy(keyBase64 = "not a key!"),
        ).bind()
        path.realMetadata.result = FALLBACK_REQUEST
        val output = Buffer()

        val result = path.loader.fileLoader(meta, DownloadWriter.SinkWriter(output))
            .awaitCompleteResult()

        assertIs<Either.Right<String?>>(result)
        assertContentEquals(FALLBACK_CONTENT, output.readByteArray())
        assertEquals(1, path.fallbackLoader.requests.get())
        path.assertInvalidated()
    }

    @Test
    fun `a failed lookup falls back to the real source`() = withReadPath { path ->
        path.realMetadata.result = FALLBACK_REQUEST
        val failingRepository = object : AttachmentOfflineRepository by path.fixture.repository {
            override fun getByTag(
                tag: AttachmentOfflineEntity.Tag,
            ): IO<AttachmentOfflineEntity?> = { throw IOException("The vault is broken.") }
        }
        val metadata = OfflineFirstDownloadAttachmentMetadata(
            delegate = path.realMetadata,
            repository = failingRepository,
            cipherRepository = path.fixture.cipherRepository,
            fileStore = path.fixture.fileStore,
            logRepository = path.fixture.log,
        )

        val meta = metadata(REQUEST).bind()

        assertEquals(FALLBACK_REQUEST, meta)
    }

    @Test
    fun `a corrupted copy is forgotten, fetched again and read from the real source`() = withReadPath { path ->
        val meta = path.metadata(REQUEST).bind()
        path.corruptCopy()
        path.realMetadata.result = FALLBACK_REQUEST
        val output = Buffer()

        val result = path.loader.fileLoader(meta, DownloadWriter.SinkWriter(output))
            .awaitCompleteResult()

        assertIs<Either.Right<String?>>(result)
        assertContentEquals(FALLBACK_CONTENT, output.readByteArray())
        assertEquals(1, path.fallbackLoader.requests.get())
        path.assertInvalidated()
    }

    @Test
    fun `a copy broken in its last piece falls back into a sink without a part of it`() = withReadPath(
        content = LARGE_CONTENT,
    ) { path ->
        val meta = path.metadata(REQUEST).bind()
        path.corruptCopy(piece = LARGE_CONTENT_LAST_PIECE)
        path.realMetadata.result = FALLBACK_REQUEST
        // As the backup runner does: a buffered sink it flushes after the load.
        val output = Buffer()
        val sink = object : RawSink by output {}.buffered()

        val result = path.loader.fileLoader(meta, DownloadWriter.SinkWriter(sink))
            .awaitCompleteResult()
        sink.flush()

        assertIs<Either.Right<String?>>(result)
        assertContentEquals(FALLBACK_CONTENT, output.readByteArray())
        assertEquals(1, path.fallbackLoader.requests.get())
        path.assertInvalidated()
    }

    @Test
    fun `a copy broken in its last piece falls back into a file`() = withReadPath(
        content = LARGE_CONTENT,
    ) { path ->
        val meta = path.metadata(REQUEST).bind()
        path.corruptCopy(piece = LARGE_CONTENT_LAST_PIECE)
        path.realMetadata.result = FALLBACK_REQUEST
        val destination = path.downloadDestination()

        val result = path.loader.fileLoader(meta, DownloadWriter.LocalPathWriter(destination))
            .awaitCompleteResult()

        assertIs<Either.Right<String?>>(result)
        assertContentEquals(FALLBACK_CONTENT, Path.of(destination.path.value).readBytes())
        path.assertInvalidated()
    }

    @Test
    fun `a copy that breaks after it was verified fails the read into a sink`() = withReadPath(
        content = LARGE_CONTENT,
    ) { path ->
        val meta = path.metadata(REQUEST).bind()
        // Verified whole first, then broken under the read that follows.
        val reader = path.readerBreakingCopyAfterOpens(opens = 1, piece = 0)
        path.realMetadata.result = FALLBACK_REQUEST
        val output = Buffer()

        val events = reader.fileLoader(meta, DownloadWriter.SinkWriter(output)).toList()

        val result = assertIs<DownloadProgress.Complete>(events.last()).result
        assertIs<IOException>(assertIs<Either.Left<Throwable>>(result).value)
        assertEquals(0L, output.size)
        assertEquals(0, path.fallbackLoader.requests.get())

        // The next read finds the copy broken, and falls back.
        val retry = reader.fileLoader(meta, DownloadWriter.SinkWriter(output))
            .awaitCompleteResult()

        assertIs<Either.Right<String?>>(retry)
        assertContentEquals(FALLBACK_CONTENT, output.readByteArray())
        path.assertInvalidated()
    }

    @Test
    fun `a corrupted copy is verified before a sealed file and falls back into it`() = withReadPath(
        content = LARGE_CONTENT,
    ) { path ->
        val meta = path.metadata(REQUEST).bind()
        path.corruptCopy(piece = LARGE_CONTENT_LAST_PIECE)
        path.realMetadata.result = FALLBACK_REQUEST

        val bytes = path.loadIntoSealedFile(meta)

        assertContentEquals(FALLBACK_CONTENT, bytes)
        assertEquals(1, path.fallbackLoader.requests.get())
        path.assertInvalidated()
    }

    @Test
    fun `a corrupted copy falls back into the same snapshot`() = withReadPath(
        content = LARGE_CONTENT,
    ) { path ->
        val meta = path.metadata(REQUEST).bind()
        path.corruptCopy(piece = LARGE_CONTENT_LAST_PIECE)
        path.realMetadata.result = FALLBACK_REQUEST

        val bytes = DownloadSnapshotWriter(MemoryStagingSpoolFactory()).use { writer ->
            path.loader.fileLoader(meta, writer)
                .awaitCompleteResult()
                .onLeft { throw it }
            writer.takeSnapshot().use { snapshot ->
                snapshot.openSource().use { it.readByteArray() }
            }
        }

        assertContentEquals(FALLBACK_CONTENT, bytes)
        path.assertInvalidated()
    }

    @Test
    fun `a corrupted copy is previewed from the real source`() = withReadPath { path ->
        path.corruptCopy()
        path.realMetadata.result = FALLBACK_REQUEST

        val payload = path.preview(PREVIEW_REQUEST).bind()

        assertContentEquals(FALLBACK_CONTENT, payload.bytes)
        path.assertInvalidated()
    }

    @Test
    fun `a failing destination keeps the copy`() = withReadPath { path ->
        val meta = path.metadata(REQUEST).bind()
        // Smaller than the attachment, as a full drag-out reservation.
        val limits = SpoolLimits(memoryBytes = 4, maximumBytes = 4)

        val result = DownloadSnapshotWriter(MemoryStagingSpoolFactory(), limits).use { writer ->
            path.loader.fileLoader(meta, writer).awaitCompleteResult()
        }

        assertIs<IOException>(assertIs<Either.Left<Throwable>>(result).value)
        assertEquals(path.copy, path.fixture.pin().offlineCopy)
        assertTrue("${path.copy.fileId}.bin" in path.fixture.fileNames())
        assertEquals(0, path.fallbackLoader.requests.get())
        assertEquals(1, path.fixture.fetcher.launched.size)
    }
}

private const val REMOTE_CIPHER_ID = "remote-$TEST_CIPHER_ID"

private val CONTENT = "offline attachment".encodeToByteArray()

/** Several pieces long. */
private val LARGE_CONTENT = ByteArray(3 * SealedPieces.PIECE_SIZE + 17) { (it * 31 + 7).toByte() }

private const val LARGE_CONTENT_LAST_PIECE = 3

private val OTHER_CONTENT = "the attachment, changed".encodeToByteArray()

private val FALLBACK_CONTENT = "the attachment from its real source".encodeToByteArray()

private val REQUEST = DownloadAttachmentRequest.ByLocalCipherAttachment(
    localCipherId = TEST_CIPHER_ID,
    remoteCipherId = REMOTE_CIPHER_ID,
    attachmentId = TEST_ATTACHMENT_ID,
)

private val PREVIEW_REQUEST = AttachmentPreviewRequest(
    localCipherId = TEST_CIPHER_ID,
    remoteCipherId = REMOTE_CIPHER_ID,
    attachmentId = TEST_ATTACHMENT_ID,
    fileName = "attachment.bin",
)

/** What the real source resolves to once the network is back. */
private val FALLBACK_REQUEST = DownloadAttachmentRequestData(
    localCipherId = TEST_CIPHER_ID,
    remoteCipherId = REMOTE_CIPHER_ID,
    attachmentId = TEST_ATTACHMENT_ID,
    source = DownloadAttachmentRequestData.DirectSource(FALLBACK_CONTENT),
    name = "attachment.bin",
    encryptionKey = null,
)

private fun withReadPath(
    pin: Boolean = true,
    content: ByteArray = CONTENT,
    block: suspend (ReadPath) -> Unit,
) = withOfflineAttachmentFixture { fixture ->
    fixture.addAccount()
    fixture.putCipher(content)
    val path = ReadPath(fixture, content)
    if (pin) {
        fixture.pinAndAwait()
        path.init()
    }
    block(path)
}

/**
 * The read path as the vault session wires it, with the real source of
 * the attachment offline until a test brings it back.
 */
private class ReadPath(
    val fixture: OfflineAttachmentTestFixture,
    /** The content of the attachment, and of its copy. */
    private val content: ByteArray,
) {
    private val codec = FileEncryptionCodecJvm(CryptoGeneratorJvm())

    val realMetadata = FakeRealMetadata()

    /** The loader the reader falls back to, it serves the real source. */
    val fallbackLoader = FakeSourceLoader().apply {
        contents[TEST_ATTACHMENT_ID] = FALLBACK_CONTENT
    }

    val reader = reader(fixture.fileStore)

    private fun reader(
        fileStore: OfflineAttachmentFileStore,
    ) = OfflineAttachmentReaderImpl(
        repository = fixture.repository,
        cipherRepository = fixture.cipherRepository,
        fileStore = fileStore,
        fetcher = fixture.fetcher,
        downloadAttachmentMetadata = realMetadata,
        sourceLoader = fallbackLoader,
        base64Service = fixture.base64Service,
        logRepository = fixture.log,
    )

    /**
     * A reader whose copy breaks in its [piece] after it was opened
     * [opens] times, as if the disk failed under the read.
     */
    fun readerBreakingCopyAfterOpens(
        opens: Int,
        piece: Int,
    ): OfflineAttachmentReader {
        val count = AtomicInteger()
        val fileStore = object : OfflineAttachmentFileStore by fixture.fileStore {
            override suspend fun openPlaintext(
                accountId: String,
                fileId: String,
                key: ByteArray,
            ): Source {
                if (count.getAndIncrement() == opens) corruptCopy(piece)
                return fixture.fileStore.openPlaintext(accountId, fileId, key)
            }
        }
        return reader(fileStore)
    }

    /**
     * Loads the attachment into a new sealed file, a writer that takes one
     * write, and returns what the file opens to.
     */
    suspend fun loadIntoSealedFile(
        meta: DownloadAttachmentRequestData,
    ): ByteArray {
        val (fileId, key) = fixture.fileStore.newCopy(TEST_ACCOUNT_ID).use { copy ->
            loader.fileLoader(meta, copy.writer)
                .awaitCompleteResult()
                .onLeft { throw it }
            copy.fileId to copy.key.copyOf()
        }
        return fixture.fileStore.openPlaintext(TEST_ACCOUNT_ID, fileId, key).use { source ->
            withContext(Dispatchers.IO) { source.readByteArray() }
        }
    }

    /** Where a download would land, next to the offline copies. */
    fun downloadDestination(): AtomicFileDestination = AtomicDirectoryDestination(
        root = fixture.dirProvider.rootPath.parent.toLocalPath(),
        relativePath = AtomicRelativePath.fromComponents(AtomicPathComponent.parse("downloads")),
    ).resolve(AtomicPathComponent.parse("attachment.bin"))

    val metadata = OfflineFirstDownloadAttachmentMetadata(
        delegate = realMetadata,
        repository = fixture.repository,
        cipherRepository = fixture.cipherRepository,
        fileStore = fixture.fileStore,
        logRepository = fixture.log,
    )

    val loader = DownloadAttachmentSourceLoaderImpl(
        downloadTask = UnusedDownloadTask,
        getVaultSession = UnlockedVaultSession,
        sessionAccess = AttachmentSessionAccess { null },
        bitwardenSessionAccess = BitwardenAttachmentSessionAccess { null },
        offlineSessionAccess = OfflineAttachmentSessionAccess { reader },
        nativeSessionAccess = NativeAttachmentSessionAccess { null },
    )

    val preview = GetAttachmentPreviewImpl(
        downloadAttachmentMetadata = metadata,
        fileEncryptionCodec = codec,
        fileService = FileServiceImpl(),
        httpClientProvider = BitwardenAttachmentHttpClientProvider { _, _ ->
            error("Unexpected network request.")
        },
        downloadAttachmentSourceLoader = loader,
    )

    /** The copy the pin had when the test started. */
    lateinit var copy: AttachmentOfflineEntity.Copy

    suspend fun init() {
        copy = checkNotNull(fixture.pin().offlineCopy)
    }

    /** Flips a byte of the [piece] of the copy, so the piece does not open. */
    fun corruptCopy(
        piece: Int = 0,
    ) {
        val file = fixture.dirProvider.rootPath
            .resolve(TEST_ACCOUNT_ID)
            .resolve("${copy.fileId}.bin")
        val bytes = file.readBytes()
        val index = SealedPieces.pieceOffset(piece.toLong()).toInt() + CORRUPTED_BYTE_OFFSET
        bytes[index] = (bytes[index].toInt() xor 1).toByte()
        file.writeBytes(bytes)
    }

    /** Holds the fetches of new copies until the returned gate opens. */
    fun holdFetches(): CompletableDeferred<Unit> = CompletableDeferred<Unit>()
        .also { fixture.sourceLoader.gate = it }

    /** The copy is gone from the row and the disk, and a new one is being fetched. */
    suspend fun assertForgotten() {
        val file = fixture.dirProvider.rootPath
            .resolve(TEST_ACCOUNT_ID)
            .resolve("${copy.fileId}.bin")
        assertFalse(file.exists())
        assertNull(fixture.pin().offlineCopy)
        // Fetched again: once on pin, once after the read.
        assertEquals(listOf(TEST_TAG, TEST_TAG), fixture.fetcher.launched.toList())
    }

    suspend fun assertInvalidated() {
        val file = fixture.dirProvider.rootPath
            .resolve(TEST_ACCOUNT_ID)
            .resolve("${copy.fileId}.bin")
        assertFalse(file.exists())
        // Fetched again: once on pin, once after the broken read.
        assertEquals(listOf(TEST_TAG, TEST_TAG), fixture.fetcher.launched.toList())
        fixture.fetcher.awaitAll()
        val pin = fixture.pin()
        val refetched = assertNotNull(pin.offlineCopy)
        assertNotEquals(copy.fileId, refetched.fileId)
        assertNotEquals(copy.keyBase64, refetched.keyBase64)
        assertContentEquals(content, fixture.readCopy(pin))
    }

    private companion object {
        const val CORRUPTED_BYTE_OFFSET = 9
    }
}

/** The real source of the attachment: offline, unless a test sets the [result]. */
private class FakeRealMetadata : DownloadAttachmentMetadata {
    val requests = AtomicInteger()

    @Volatile
    var result: DownloadAttachmentRequestData? = null

    override fun invoke(
        request: DownloadAttachmentRequest,
    ): IO<DownloadAttachmentRequestData> = {
        requests.incrementAndGet()
        result ?: throw UnknownHostException("vault.example.com")
    }
}

private object UnlockedVaultSession : GetVaultSession {
    private val session = testMasterSessionKey(MasterSession.Key.Persisted)

    override val valueOrNull: MasterSession = session

    override fun invoke(): Flow<MasterSession> = MutableStateFlow(session)
}

private class RecordingDownloadManager : DownloadManager {
    val requests = mutableListOf<DownloadQueueRequest>()

    override fun statusByDownloadId2(downloadId: String): Flow<DownloadProgress> =
        error("Unexpected status request.")

    override fun statusByTag(tag: DownloadInfoEntity.AttachmentDownloadTag): Flow<DownloadProgress> =
        error("Unexpected status request.")

    override suspend fun queue(downloadInfo: DownloadInfoEntity): DownloadManager.QueueResult =
        error("Unexpected re-queue.")

    override suspend fun queue(request: DownloadQueueRequest): DownloadManager.QueueResult {
        requests += request
        return DownloadManager.QueueResult(
            info = DownloadInfoEntity(
                id = "download-1",
                localCipherId = request.tag.localCipherId,
                remoteCipherId = request.tag.remoteCipherId,
                attachmentId = request.tag.attachmentId,
                url = request.source.url,
                urlIsOneTime = request.source.urlIsOneTime,
                name = request.name,
                createdDate = Instant.fromEpochMilliseconds(0L),
            ),
            flow = emptyFlow(),
        )
    }

    override suspend fun removeByDownloadId(downloadId: String) = Unit

    override suspend fun removeByTag(tag: DownloadInfoEntity.AttachmentDownloadTag) = Unit
}
