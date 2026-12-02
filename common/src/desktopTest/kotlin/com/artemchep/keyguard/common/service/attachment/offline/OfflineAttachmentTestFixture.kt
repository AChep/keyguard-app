package com.artemchep.keyguard.common.service.attachment.offline

import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.attachment.offline.impl.AttachmentOfflineRepositoryImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentFetcherImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentFileStoreImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentReconcilerImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentServiceImpl
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.download.locationUri
import com.artemchep.keyguard.common.service.download.writeVerifiedSource
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipherRepositoryImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.ServiceTokenRepositoryImpl
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertLocalCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.test.RecordingLogRepository
import com.artemchep.keyguard.test.withTempDirectory
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

internal const val TEST_ACCOUNT_ID = "account-1"
internal const val TEST_CIPHER_ID = "cipher-1"
internal const val TEST_ATTACHMENT_ID = "attachment-1"

internal val TEST_TAG = AttachmentOfflineEntity.Tag(
    localCipherId = TEST_CIPHER_ID,
    attachmentId = TEST_ATTACHMENT_ID,
)

internal fun withOfflineAttachmentFixture(
    block: suspend TestScope.(OfflineAttachmentTestFixture) -> Unit,
) = withTempDirectory("offline-attachments") { directory ->
    runTest {
        val fixture = OfflineAttachmentTestFixture(
            directory = directory,
            scope = backgroundScope,
        )
        block(fixture)
    }
}

/**
 * The offline attachment services over a real vault table and a real
 * file store, with a fake attachment source.
 */
internal class OfflineAttachmentTestFixture(
    directory: Path,
    scope: CoroutineScope,
) {
    val database = createUploadTestDatabase()

    private val databaseManager = UploadTestVaultDatabaseManager(database)

    val repository = AttachmentOfflineRepositoryImpl(
        databaseManager = databaseManager,
        dispatcher = Dispatchers.Unconfined,
    )

    val dirProvider = OfflineTestDirProvider(directory)

    val fileStore = OfflineAttachmentFileStoreImpl(
        dirProvider = dirProvider,
        cryptoGenerator = CryptoGeneratorJvm(),
    )

    val sourceLoader = FakeSourceLoader()

    val log = RecordingLogRepository()

    val base64Service = Base64ServiceImpl()

    val cipherRepository = BitwardenCipherRepositoryImpl(
        databaseManager = databaseManager,
        dispatcher = Dispatchers.Unconfined,
    )

    val fetcher = RecordingFetcher(
        OfflineAttachmentFetcherImpl(
            scope = scope,
            repository = repository,
            cipherRepository = cipherRepository,
            downloadAttachmentMetadata = FakeMetadata,
            sourceLoader = sourceLoader,
            fileStore = fileStore,
            base64Service = base64Service,
            logRepository = log,
        ),
    )

    val service = OfflineAttachmentServiceImpl(
        scope = scope,
        repository = repository,
        cipherRepository = cipherRepository,
        fileStore = fileStore,
        fetcher = fetcher,
        cryptoGenerator = CryptoGeneratorJvm(),
    )

    val reconciler = OfflineAttachmentReconcilerImpl(
        repository = repository,
        cipherRepository = cipherRepository,
        tokenRepository = ServiceTokenRepositoryImpl(
            databaseManager = databaseManager,
            dispatcher = Dispatchers.Unconfined,
        ),
        fileStore = fileStore,
        fetcher = fetcher,
        service = service,
        logRepository = log,
    )

    fun addAccount(
        accountId: String = TEST_ACCOUNT_ID,
    ) {
        insertAccount(database, accountId = accountId)
    }

    /**
     * Puts the cipher with a synced attachment of the [content].
     */
    fun putCipher(
        content: ByteArray,
        cipherId: String = TEST_CIPHER_ID,
        attachmentId: String = TEST_ATTACHMENT_ID,
        accountId: String = TEST_ACCOUNT_ID,
        deletedDate: Instant? = null,
        attachments: List<BitwardenCipher.Attachment> = listOf(
            BitwardenCipher.Attachment.Remote(
                id = attachmentId,
                url = "https://example.com/attachments/$attachmentId",
                fileName = "attachment.bin",
                keyBase64 = "attachment-key",
                size = content.size.toLong(),
            ),
        ),
    ) {
        sourceLoader.contents[attachmentId] = content
        val cipher = testBitwardenCipher(
            cipherId = cipherId,
            accountId = accountId,
        ).copy(
            service = BitwardenService(
                remote = BitwardenService.Remote(
                    id = "remote-$cipherId",
                    revisionDate = Instant.parse("2024-01-01T00:00:00Z"),
                    deletedDate = deletedDate,
                ),
                version = BitwardenService.VERSION,
            ),
            deletedDate = deletedDate,
            attachments = attachments,
        )
        insertLocalCipher(database, cipher)
    }

    fun deleteCipher(
        cipherId: String = TEST_CIPHER_ID,
    ) {
        database.cipherQueries.deleteByCipherId(cipherId)
    }

    /** Pins the attachment and waits for its copy. */
    suspend fun pinAndAwait(
        tag: AttachmentOfflineEntity.Tag = TEST_TAG,
    ): AttachmentOfflineEntity {
        service.pin(tag).bind()
        fetcher.awaitAll()
        return pin(tag)
    }

    suspend fun pin(
        tag: AttachmentOfflineEntity.Tag = TEST_TAG,
    ): AttachmentOfflineEntity = checkNotNull(repository.getByTag(tag).bind())

    suspend fun readCopy(
        pin: AttachmentOfflineEntity,
    ): ByteArray {
        val copy = checkNotNull(pin.offlineCopy)
        val key = base64Service.decode(copy.keyBase64)
        return fileStore.openPlaintext(pin.accountId, copy.fileId, key).use { source ->
            withContext(Dispatchers.IO) { source.readByteArray() }
        }
    }

    /** Makes the copy older than the grace period of the sweep. */
    fun makeStale(
        fileId: String,
        accountId: String = TEST_ACCOUNT_ID,
    ) {
        dirProvider.rootPath.resolve(accountId).resolve("$fileId.bin").makeStale()
    }

    /** The names of the files in the directory of the account. */
    fun fileNames(
        accountId: String = TEST_ACCOUNT_ID,
    ): List<String> = dirProvider.rootPath.resolve(accountId).entryNames()
}

/** Makes the file older than the grace period of the sweep. */
internal fun Path.makeStale(): Path = apply {
    val twoDaysAgo = System.currentTimeMillis() - 2.days.inWholeMilliseconds
    Files.setLastModifiedTime(this, FileTime.fromMillis(twoDaysAgo))
}

/** The sorted names of the entries of the directory, none if it does not exist. */
internal fun Path.entryNames(): List<String> =
    if (exists()) listDirectoryEntries().map { it.name }.sorted() else emptyList()

internal class OfflineTestDirProvider(
    directory: Path,
) : OfflineAttachmentDirProvider {
    private val directory = directory.toRealPath()

    val rootPath: Path = this.directory.resolve(OFFLINE_ATTACHMENTS_DIRECTORY_NAME)

    private val prepared = AtomicInteger()

    /** How many times a write prepared the root. */
    val prepareCount: Int
        get() = prepared.get()

    override suspend fun root() = AtomicDirectoryDestination(
        root = directory.toLocalPath(),
        relativePath = AtomicRelativePath.fromComponents(
            AtomicPathComponent.parse(OFFLINE_ATTACHMENTS_DIRECTORY_NAME),
        ),
    )

    override suspend fun prepareForWrite() {
        prepared.incrementAndGet()
    }
}

/** Records the fetches, so a test can wait for them. */
internal class RecordingFetcher(
    private val delegate: OfflineAttachmentFetcher,
) : OfflineAttachmentFetcher by delegate {
    val launched = CopyOnWriteArrayList<AttachmentOfflineEntity.Tag>()

    val jobs = CopyOnWriteArrayList<Job>()

    override fun launch(
        tag: AttachmentOfflineEntity.Tag,
    ): Job = delegate.launch(tag).also { job ->
        launched += tag
        jobs += job
    }

    suspend fun awaitAll() = jobs.joinAll()
}

/** Resolves every attachment, the [FakeSourceLoader] serves its content. */
private object FakeMetadata : DownloadAttachmentMetadata {
    override fun invoke(
        request: DownloadAttachmentRequest,
    ): IO<DownloadAttachmentRequestData> = {
        request as DownloadAttachmentRequest.ByLocalCipherAttachment
        DownloadAttachmentRequestData(
            localCipherId = request.localCipherId,
            remoteCipherId = request.remoteCipherId,
            attachmentId = request.attachmentId,
            source = DownloadAttachmentRequestData.UrlSource(
                url = "https://example.com/download",
                urlIsOneTime = true,
            ),
            name = "attachment.bin",
            encryptionKey = null,
        )
    }
}

internal class FakeSourceLoader : DownloadAttachmentSourceLoader {
    val contents = ConcurrentHashMap<String, ByteArray>()

    val requests = AtomicInteger()

    /** Fails the downloads with this, if set. */
    @Volatile
    var failure: Throwable? = null

    /** Holds the downloads after their first progress until completed, if set. */
    @Volatile
    var gate: CompletableDeferred<Unit>? = null

    /** Runs before the first read of the content, as it is written, if set. */
    @Volatile
    var onFirstRead: (() -> Unit)? = null

    override fun fileLoader(
        request: DownloadAttachmentRequestData,
        writer: DownloadWriter,
    ): Flow<DownloadProgress> = flow {
        requests.incrementAndGet()
        val bytes = contents.getValue(request.attachmentId)
        emit(DownloadProgress.Loading(downloaded = 1, total = bytes.size.toLong()))
        gate?.await()
        val failure = failure
        if (failure != null) {
            emit(DownloadProgress.Complete(failure.left()))
            return@flow
        }
        val context = currentCoroutineContext()
        val onFirstRead = onFirstRead ?: {}
        HoldingRawSource(Buffer().apply { write(bytes) }, onFirstRead).buffered().use { source ->
            withContext(Dispatchers.IO) {
                writer.writeVerifiedSource(source, checkCancellation = context::ensureActive)
            }
        }
        emit(DownloadProgress.Complete(writer.locationUri().right()))
    }
}

/** Runs [onFirstRead] before the first read; borrows the [delegate]. */
internal class HoldingRawSource(
    private val delegate: Source,
    private val onFirstRead: () -> Unit,
) : RawSource {
    private val first = AtomicBoolean(true)

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (first.getAndSet(false)) {
            onFirstRead()
        }
        return delegate.readAtMostTo(sink, byteCount)
    }

    override fun close() = Unit
}

/** A copy as the fetcher writes one, with its key. */
internal class TestCopy(
    val fileId: String,
    val key: ByteArray,
    val plainSize: Long,
)

/** Writes the [plaintext] into a new copy of the account. */
internal suspend fun OfflineAttachmentFileStore.writeTestCopy(
    accountId: String,
    plaintext: ByteArray,
): TestCopy = newCopy(accountId).use { copy ->
    withContext(Dispatchers.IO) {
        Buffer().apply { write(plaintext) }.use { source ->
            copy.writer.writeVerifiedSource(source)
        }
    }
    TestCopy(
        fileId = copy.fileId,
        key = copy.key.copyOf(),
        plainSize = checkNotNull(copy.writer.plainSize),
    )
}
