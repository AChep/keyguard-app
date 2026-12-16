package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.WebDavCredentials
import com.artemchep.keyguard.common.model.WebDavLocation
import com.artemchep.keyguard.util.io.toSource
import com.artemchep.keyguard.util.webdav.WebDavAuthorization
import com.artemchep.keyguard.util.webdav.WebDavByteRange
import com.artemchep.keyguard.util.webdav.WebDavClientConfig
import com.artemchep.keyguard.util.webdav.WebDavOpenResult
import com.artemchep.keyguard.util.webdav.WebDavResource
import com.artemchep.keyguard.util.webdav.WebDavWriteMode
import com.artemchep.keyguard.util.webdav.WebDavWritePrecondition
import com.artemchep.keyguard.util.webdav.WebDavWriteStrategy
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.io.Source

class CheckWebDavConnectionImplTest {
    @Test
    fun `cancelling a collection check during read still deletes the probe`() = runTest {
        val client = FakeWebDavClient(beforeRead = { awaitCancellation() })
        val check = CheckWebDavConnectionImpl { client }
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            check(defaultRequest()).bind()
        }
        val path = assertNotNull(client.writtenPath)
        job.cancelAndJoin()

        assertEquals(path, client.deletedPath)
        assertEquals(listOf("open", "write", "read", "delete", "close"), client.events)
    }

    @Test
    fun `checks web dav connection with basic authorization`() = runTest {
        val client = FakeWebDavClient()
        var capturedConfig: WebDavClientConfig? = null
        val useCase = CheckWebDavConnectionImpl { config ->
            capturedConfig = config
            client
        }

        useCase(
            WebDavLocation.Collection(
                url = "https://example.com/dav/",
                credentials = WebDavCredentials.of(
                    username = " alice ",
                    password = "secret",
                ),
            ),
        ).bind()

        assertEquals(
            WebDavClientConfig(
                baseUrl = "https://example.com/dav/",
                authorization = WebDavAuthorization.Basic(
                    username = "alice",
                    password = "secret",
                ),
                writeStrategy = WebDavWriteStrategy.RequireAtomic,
            ),
            capturedConfig,
        )
        assertEquals(listOf("open", "write", "read", "delete", "close"), client.events)
        assertEquals(WebDavWriteMode.Create, client.writtenMode)
        assertTrue(assertNotNull(client.writtenPath).startsWith("health-check/"))
        assertTrue(assertNotNull(client.writtenPath).endsWith(".probe"))
        assertEquals(client.writtenPath, client.readPath)
        assertEquals(client.writtenPath, client.deletedPath)
        assertContentEquals(
            "keyguard-webdav-test\n".encodeToByteArray(),
            assertNotNull(client.writtenBytes),
        )
    }

    @Test
    fun `omits authorization without username`() = runTest {
        val client = FakeWebDavClient()
        var capturedConfig: WebDavClientConfig? = null
        val useCase = CheckWebDavConnectionImpl { config ->
            capturedConfig = config
            client
        }

        useCase(
            WebDavLocation.Collection(
                url = "https://example.com/dav/",
                credentials = WebDavCredentials.of(
                    username = " ",
                    password = "secret",
                ),
            ),
        ).bind()

        assertEquals(
            WebDavClientConfig(
                baseUrl = "https://example.com/dav/",
                authorization = null,
                writeStrategy = WebDavWriteStrategy.RequireAtomic,
            ),
            capturedConfig,
        )
    }

    @Test
    fun `checks keepass database connection with read-only access`() = runTest {
        val client = FakeWebDavClient()
        var capturedConfig: WebDavClientConfig? = null
        val useCase = CheckWebDavConnectionImpl { config ->
            capturedConfig = config
            client
        }

        useCase(
            WebDavLocation.File(
                url = "https://example.com/dav/vault.kdbx",
            ),
        ).bind()

        assertEquals(listOf("open", "stat", "close"), client.events)
        assertEquals("vault.kdbx", client.statPath)
        assertEquals("https://example.com/dav/", capturedConfig?.baseUrl)
        assertEquals(null, client.writtenPath)
        assertEquals(null, client.readPath)
        assertEquals(null, client.deletedPath)
    }

    @Test
    fun `rejects encoded file path separator before creating client`() = runTest {
        var clientCreated = false
        val useCase = CheckWebDavConnectionImpl {
            clientCreated = true
            FakeWebDavClient()
        }

        assertFailsWith<IllegalArgumentException> {
            useCase(
                WebDavLocation.File(
                    url = "https://example.com/dav/a%2Fb.kdbx",
                ),
            ).bind()
        }

        assertFalse(clientCreated)
    }

    @Test
    fun `propagates read mismatch and closes client`() = runTest {
        val client = FakeWebDavClient(
            readBytes = "unexpected".encodeToByteArray(),
        )
        val useCase = CheckWebDavConnectionImpl { client }

        val error = assertFailsWith<IllegalStateException> {
            useCase(defaultRequest()).bind()
        }

        assertTrue(error.message.orEmpty().contains("different bytes"))
        assertEquals(listOf("open", "write", "read", "delete", "close"), client.events)
    }

    @Test
    fun `stalled cleanup times out without masking the read failure`() = runTest {
        var finished = false
        val client = FakeWebDavClient(
            readBytes = "unexpected".encodeToByteArray(),
            onDelete = {
                delay(6.seconds)
                finished = true
            },
        )
        val check = CheckWebDavConnectionImpl { client }

        val error = assertFailsWith<IllegalStateException> { check(defaultRequest()).bind() }

        assertFalse(finished)
        assertTrue(error.message.orEmpty().contains("different bytes"))
        assertEquals(listOf("open", "write", "read", "delete", "close"), client.events)
    }

    @Test
    fun `suppresses delete failure and closes client`() = runTest {
        val client = FakeWebDavClient(
            deleteError = RuntimeException("delete failed"),
        )
        val useCase = CheckWebDavConnectionImpl { client }

        useCase(defaultRequest()).bind()

        assertEquals(listOf("open", "write", "read", "delete", "close"), client.events)
    }
}

private fun defaultRequest() = WebDavLocation.Collection(
    url = "https://example.com/dav/",
)

private class FakeWebDavClient(
    private val beforeRead: suspend () -> Unit = {},
    private val readBytes: ByteArray? = null,
    private val deleteError: Exception? = null,
    private val onDelete: suspend () -> Unit = {},
) : StubWebDavClient() {
    val events = mutableListOf<String>()
    var writtenPath: String? = null
    var writtenMode: WebDavWriteMode? = null
    var writtenBytes: ByteArray? = null
    var statPath: String? = null
    var readPath: String? = null
    var deletedPath: String? = null

    override suspend fun open(): WebDavOpenResult {
        events += "open"
        return WebDavOpenResult(
            dav = null,
            allow = null,
        )
    }

    override suspend fun stat(
        path: String,
    ): WebDavResource? {
        events += "stat"
        statPath = path
        return WebDavResource(
            path = path,
            isCollection = false,
            size = null,
            lastModified = null,
            etag = null,
        )
    }

    override suspend fun read(
        path: String,
        range: WebDavByteRange?,
    ): Source {
        events += "read"
        readPath = path
        beforeRead()
        return (readBytes
            ?: writtenBytes
            ?: error("Nothing was written before read."))
            .toSource()
    }

    override suspend fun write(
        path: String,
        mode: WebDavWriteMode,
        bytes: ByteArray,
        precondition: WebDavWritePrecondition?,
    ): WebDavResource {
        events += "write"
        writtenPath = path
        writtenMode = mode
        writtenBytes = bytes
        return WebDavResource(
            path = path,
            isCollection = false,
            size = bytes.size.toLong(),
            lastModified = null,
            etag = null,
        )
    }

    override suspend fun delete(
        path: String,
    ) {
        yield()
        events += "delete"
        deletedPath = path
        onDelete()
        deleteError?.let { throw it }
    }

    override suspend fun close() {
        events += "close"
    }
}
