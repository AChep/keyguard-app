package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.staging.StagingPurpose
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.test.MemoryStagingSpoolFactory
import com.artemchep.keyguard.util.io.readByteArrayAndClose
import com.artemchep.keyguard.util.io.toSource
import com.artemchep.keyguard.util.webdav.WebDavAuthorization
import com.artemchep.keyguard.util.webdav.WebDavByteRange
import com.artemchep.keyguard.util.webdav.WebDavClient
import com.artemchep.keyguard.util.webdav.WebDavClientConfig
import com.artemchep.keyguard.util.webdav.WebDavException
import com.artemchep.keyguard.util.webdav.WebDavOpenResult
import com.artemchep.keyguard.util.webdav.WebDavOperation
import com.artemchep.keyguard.util.webdav.WebDavResource
import com.artemchep.keyguard.util.webdav.WebDavWriteMode
import com.artemchep.keyguard.util.webdav.WebDavWritePrecondition
import com.artemchep.keyguard.util.webdav.WebDavWriteStrategy
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlinx.io.write

class WebDavBackupObjectStoreTest {
    private val stagingSpoolFactory = MemoryStagingSpoolFactory()

    @Test
    fun openingAMissingWebDavFolderPreservesTheCauseForSetup() = runTest {
        val client = object : WebDavClient by FakeWebDavClient() {
            override suspend fun open(): WebDavOpenResult = throw WebDavException.NotFound(WebDavOperation.Open, null)
        }
        val factory = WebDavBackupObjectStoreFactory(WebDavClientFactory { client }, stagingSpoolFactory)
        val missing = assertFailsWith<BackupObjectStoreException.PermissionDenied> {
            factory.open(BackupStoreConfig.WebDav("https://example.com/missing/"))
        }
        assertIs<WebDavException.NotFound>(missing.cause)
    }

    @Test
    fun enrollmentAllowsOnlyTheEmptyProbeCollection() = runTest {
        val probe = resource("health-check", isCollection = true)
        val foreign = resource("photos", isCollection = true)
        val leftover = resource("health-check/leftover.probe")
        suspend fun empty(vararg entries: WebDavResource) =
            store(FakeWebDavClient(listResources = entries.toList())).isEmptyDestination()
        assertEquals(true, empty(probe))
        assertEquals(false, empty(probe, leftover))
        assertEquals(false, empty(foreign))
    }

    @Test
    fun `write sends the object size and delegates create mode`() = runTest {
        val client = FakeWebDavClient()
        val store = store(client)
        val bytes = "payload".encodeToByteArray()

        val info = store.write(
            key = BackupObjectKey("snapshots/one.zip"),
            mode = BackupWriteMode.Create,
        ) { sink ->
            sink.write(bytes)
        }

        assertEquals("snapshots/one.zip", client.writtenPath)
        assertEquals(WebDavWriteMode.Create, client.writtenMode)
        assertEquals(bytes.size.toLong(), client.writtenContentLength)
        assertContentEquals(bytes, client.writtenBytes)
        assertEquals(BackupObjectKey("snapshots/one.zip"), info.key)
        assertEquals(bytes.size.toLong(), info.size)
        assertEquals(listOf(StagingPurpose.BackupObjectUpload), stagingSpoolFactory.purposes)
    }

    @Test
    fun `read delegates range and exposes source`() = runTest {
        val client = FakeWebDavClient(
            readBytes = "zabc".encodeToByteArray(),
        )
        val store = store(client)
        val range = BackupByteRange(
            offset = 1L,
            length = 3L,
        )

        val bytes = store
            .read(
                key = BackupObjectKey("object.zip"),
                range = range,
            )
            .readByteArrayAndClose()

        assertContentEquals("abc".encodeToByteArray(), bytes)
        assertEquals(WebDavByteRange(1L, 3L), client.readRange)
    }

    @Test
    fun `list maps resources to sorted backup object infos`() = runTest {
        val client = FakeWebDavClient(
            listResources = listOf(
                resource("snapshots/two.zip", size = 2L),
                resource("snapshots/folder", isCollection = true),
                resource("snapshots/one.zip", size = 1L),
            ),
        )
        val store = store(client)

        val page = store.list(BackupObjectKeyPrefix("snapshots/"))

        assertEquals(
            listOf("snapshots/one.zip", "snapshots/two.zip"),
            page.items.map { item -> item.key.value },
        )
        assertEquals(listOf(1L, 2L), page.items.map { item -> item.size })
        assertEquals(null, page.nextCursor)
    }

    @Test
    fun `test validates backend and cleans up probe`() = runTest {
        val client = FakeWebDavClient()
        val store = store(client)

        val result = store.test()

        assertEquals(true, result.probeKey.value.startsWith("health-check/"))
        assertEquals(result.bytesWritten, result.bytesRead)
        assertEquals(true, result.listed)
        assertEquals(true, result.deleted)
        assertEquals(true, result.rangeRead)
        assertEquals(store.capabilities, result.capabilities)
        assertEquals(emptyMap(), client.objects)
    }

    @Test
    fun `web dav authorization maps basic credentials from store config`() = runTest {
        val configs = mutableListOf<WebDavClientConfig>()
        val factory = WebDavBackupObjectStoreFactory(
            webDavClientFactory = WebDavClientFactory { config ->
                configs += config
                FakeWebDavClient()
            },
            stagingSpoolFactory = stagingSpoolFactory,
        )

        factory.open(
            BackupStoreConfig.WebDav(
                url = "https://example.com/dav/",
                username = " alice ",
                password = Password("secret"),
            ),
        )

        assertEquals(
            WebDavClientConfig(
                baseUrl = "https://example.com/dav/",
                authorization = WebDavAuthorization.Basic(
                    username = "alice",
                    password = "secret",
                ),
                writeStrategy = WebDavWriteStrategy.RequireAtomic,
            ),
            configs.single(),
        )
    }

    @Test
    fun `failed open is mapped to backup store error`() = runTest {
        val factory = WebDavBackupObjectStoreFactory(
            webDavClientFactory = WebDavClientFactory {
                FakeWebDavClient(
                    openError = WebDavException.AuthenticationFailed(
                        operation = WebDavOperation.Open,
                    ),
                )
            },
            stagingSpoolFactory = stagingSpoolFactory,
        )

        val error = assertFailsWith<BackupObjectStoreException.AuthenticationFailed> {
            factory.open(BackupStoreConfig.WebDav(url = "https://example.com/dav/"))
        }

        assertEquals(BackupObjectStoreOperation.Open, error.operation)
    }

    @Test
    fun `exception mapping preserves store semantics`() = runTest {
        val key = BackupObjectKey("object.zip")
        assertFailsWith<BackupObjectStoreException.NotFound> {
            store(
                FakeWebDavClient(
                    readError = WebDavException.NotFound(
                        operation = WebDavOperation.Read,
                        path = key.value,
                    ),
                ),
            ).read(key).readByteArrayAndClose()
        }
        assertFailsWith<BackupObjectStoreException.InvalidRange> {
            store(
                FakeWebDavClient(
                    readError = WebDavException.InvalidRange(
                        operation = WebDavOperation.Read,
                        path = key.value,
                    ),
                ),
            ).read(
                key = key,
                range = BackupByteRange(10L, 1L),
            ).readByteArrayAndClose()
        }
        assertFailsWith<BackupObjectStoreException.AuthenticationFailed> {
            store(
                FakeWebDavClient(
                    readError = WebDavException.AuthenticationFailed(
                        operation = WebDavOperation.Read,
                    ),
                ),
            ).read(key).readByteArrayAndClose()
        }
        assertFailsWith<BackupObjectStoreException.Transient> {
            store(
                FakeWebDavClient(
                    readError = WebDavException.Transient(
                        operation = WebDavOperation.Read,
                        path = key.value,
                    ),
                ),
            ).read(key).readByteArrayAndClose()
        }
    }

    @Test
    fun `streaming read errors are mapped to backup store errors`() = runTest {
        val key = BackupObjectKey("object.zip")

        assertFailsWith<BackupObjectStoreException.Transient> {
            store(
                FakeWebDavClient(
                    readSourceError = WebDavException.Transient(
                        operation = WebDavOperation.Read,
                        path = key.value,
                    ),
                ),
            ).read(key).readByteArrayAndClose()
        }
    }

    @Test
    fun `atomic write unsupported is mapped to backup store error`() = runTest {
        val key = BackupObjectKey("object.zip")
        val store = store(
            FakeWebDavClient(
                writeError = WebDavException.AtomicWriteUnsupported(
                    path = key.value,
                    statusCode = 405,
                ),
            ),
        )

        val error = assertFailsWith<BackupObjectStoreException.AtomicWriteUnsupported> {
            store.write(
                key = key,
                mode = BackupWriteMode.Create,
            ) { sink ->
                sink.write("payload".encodeToByteArray())
            }
        }

        assertEquals(key, error.key)
        assertEquals(false, error.retryable)
    }

    @Test
    fun `a full server is insufficient storage`() = runTest {
        val key = BackupObjectKey("object.zip")
        val store = store(
            FakeWebDavClient(
                writeError = WebDavException.InsufficientStorage(
                    operation = WebDavOperation.Write,
                    path = key.value,
                    statusCode = 507,
                ),
            ),
        )

        val error = assertFailsWith<BackupObjectStoreException.InsufficientStorage> {
            store.write(
                key = key,
                mode = BackupWriteMode.Create,
            ) { sink ->
                sink.write("payload".encodeToByteArray())
            }
        }

        assertEquals(key, error.key)
        assertEquals(false, error.retryable)
    }

    @Test
    fun `write collision is mapped to already exists`() = runTest {
        val key = BackupObjectKey("object.zip")
        val store = store(
            FakeWebDavClient(
                writeError = WebDavException.AlreadyExists(
                    operation = WebDavOperation.Write,
                    path = key.value,
                    statusCode = 412,
                ),
            ),
        )

        val error = assertFailsWith<BackupObjectStoreException.AlreadyExists> {
            store.write(
                key = key,
                mode = BackupWriteMode.Create,
            ) { sink ->
                sink.write("payload".encodeToByteArray())
            }
        }

        assertEquals(key, error.key)
    }

    private fun store(client: WebDavClient) = WebDavBackupObjectStore(client, stagingSpoolFactory)
}

private class FakeWebDavClient(
    private val openError: WebDavException? = null,
    private val readBytes: ByteArray? = null,
    private val listResources: List<WebDavResource>? = null,
    private val readError: WebDavException? = null,
    private val readSourceError: WebDavException? = null,
    private val writeError: WebDavException? = null,
) : WebDavClient {
    val objects = mutableMapOf<String, ByteArray>()
    var writtenPath: String? = null
    var writtenMode: WebDavWriteMode? = null
    var writtenContentLength: Long? = null
    var writtenBytes: ByteArray? = null
    var readRange: WebDavByteRange? = null
    var closeCalls: Int = 0

    override suspend fun open(): WebDavOpenResult {
        openError?.let { throw it }
        return WebDavOpenResult(
            dav = "1",
            allow = null,
        )
    }

    override suspend fun stat(
        path: String,
    ): WebDavResource? = objects[path]?.let { bytes ->
        resource(
            path = path,
            size = bytes.size.toLong(),
        )
    }

    override suspend fun read(
        path: String,
        range: WebDavByteRange?,
    ): Source {
        readError?.let { throw it }
        readRange = range
        readSourceError?.let { return failingSource(it) }
        val bytes = readBytes
            ?: objects[path]
            ?: throw WebDavException.NotFound(
                operation = WebDavOperation.Read,
                path = path,
            )
        return (range
            ?.let { bytes.sliceRange(it) }
            ?: bytes)
            .toSource()
    }

    override suspend fun write(
        path: String,
        mode: WebDavWriteMode,
        bytes: ByteArray,
        precondition: WebDavWritePrecondition?,
    ): WebDavResource {
        writeError?.let { throw it }
        writtenContentLength = bytes.size.toLong()
        return writeBytes(
            path = path,
            mode = mode,
            bytes = bytes,
        )
    }

    override suspend fun write(
        path: String,
        mode: WebDavWriteMode,
        contentLength: Long,
        precondition: WebDavWritePrecondition?,
        write: suspend (Sink) -> Unit,
    ): WebDavResource {
        writeError?.let { throw it }
        val buffer = Buffer()
        write(buffer)
        writtenContentLength = contentLength
        return writeBytes(
            path = path,
            mode = mode,
            bytes = buffer.readByteArray(),
        )
    }

    private fun writeBytes(
        path: String,
        mode: WebDavWriteMode,
        bytes: ByteArray,
    ): WebDavResource {
        writtenPath = path
        writtenMode = mode
        writtenBytes = bytes
        objects[path] = bytes
        return resource(
            path = path,
            size = bytes.size.toLong(),
        )
    }

    override suspend fun list(
        prefix: String,
    ): List<WebDavResource> = listResources
        ?: objects
            .filterKeys { key -> key.startsWith(prefix) }
            .map { (path, bytes) ->
                resource(
                    path = path,
                    size = bytes.size.toLong(),
                )
            }

    override suspend fun listChildren(
        collectionPath: String,
    ): List<WebDavResource> = listResources.orEmpty().filter {
        it.path.substringBeforeLast('/', "") == collectionPath
    }

    override suspend fun delete(
        path: String,
    ) {
        objects.remove(path)
    }

    override suspend fun close() {
        closeCalls += 1
    }

    private fun ByteArray.sliceRange(
        range: WebDavByteRange,
    ): ByteArray {
        if (range.offset >= size) {
            throw WebDavException.InvalidRange(
                operation = WebDavOperation.Read,
                path = null,
            )
        }
        val startIndex = range.offset.toInt()
        val endIndex = range.length
            ?.let { length -> startIndex + length.toInt() }
            ?.coerceAtMost(size)
            ?: size
        return copyOfRange(startIndex, endIndex)
    }
}

private fun failingSource(
    error: WebDavException,
): Source = object : RawSource {
    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        throw error
    }

    override fun close() {
        // no-op
    }
}.buffered()

private fun resource(
    path: String,
    size: Long? = null,
    isCollection: Boolean = false,
): WebDavResource = WebDavResource(
    path = path,
    isCollection = isCollection,
    size = size,
    lastModified = Instant.fromEpochMilliseconds(0L),
    etag = null,
)
