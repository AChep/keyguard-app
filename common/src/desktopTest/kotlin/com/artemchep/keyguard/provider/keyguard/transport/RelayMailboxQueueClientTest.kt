package com.artemchep.keyguard.provider.keyguard.transport

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

// One function per request and per kind of answer.
@Suppress("TooManyFunctions")
class RelayMailboxQueueClientTest {
    private val ticket = "00112233445566778899aabbccddeeff"
    private val slot = "cd".repeat(32)
    private val ref = RelayQueueRef(ticket, slot)
    private val body = byteArrayOf(1, 2, 3)
    private val entry = entryOf(body)

    private val requests = mutableListOf<HttpRequestData>()

    // The engine answers on its own threads, so the tests run in real time: a virtual
    // clock would reach the request timeout at once.
    private fun client(
        endpoint: RelayEndpoint = RelayEndpoint("wss://relay.example.com/v1/ws", token = "relay-token"),
        requestTimeoutMs: Long = RelayMailboxClient.REQUEST_TIMEOUT_MS,
        reply: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = RelayMailboxQueueClient(
        httpClient = HttpClient(
            MockEngine { request ->
                requests += request
                reply(request)
            },
        ),
        endpoint = endpoint,
        sha256 = { MessageDigest.getInstance("SHA-256").digest(it) },
        requestTimeoutMs = requestTimeoutMs,
    )

    private fun MockRequestHandleScope.status(
        status: HttpStatusCode,
        vararg headers: Pair<String, String>,
    ) = respond(
        content = ByteReadChannel.Empty,
        status = status,
        headers = headersOf(*headers.map { (name, value) -> name to listOf(value) }.toTypedArray()),
    )

    private fun MockRequestHandleScope.error(
        status: HttpStatusCode,
        code: String,
        vararg headers: Pair<String, String>,
    ) = respond(
        content = """{"error":"$code"}""",
        status = status,
        headers = headersOf(
            *(headers.toList() + (HttpHeaders.ContentType to "application/json"))
                .map { (name, value) -> name to listOf(value) }
                .toTypedArray(),
        ),
    )

    /** Every request carried the token, the ticket and the slot in headers, and neither of the last two in its URL. */
    private fun assertCapabilitiesInHeaders() {
        requests.forEach { request ->
            val url = request.url.toString()
            assertFalse(slot in url, url)
            assertFalse(ticket in url, url)
            assertEquals("Bearer relay-token", request.headers[HttpHeaders.Authorization])
            assertEquals(ticket, request.headers["X-Keyguard-Ticket"])
            assertEquals(slot, request.headers["X-Keyguard-Item"])
            assertNull(request.headers["X-Keyguard-Tag"])
        }
    }

    @Test
    fun `an add carries the slot and the lifetime, and checks the entry of the answer`() = runBlocking<Unit> {
        val queue = client {
            status(HttpStatusCode.NoContent, "X-Keyguard-Entry" to entry, "X-Keyguard-Expires" to "1700000000")
        }
        val result = queue.add(ref, body, ttlSeconds = 3_600)
        assertEquals(RelayQueueResult.Done(RelayQueueAdded(entry, expiresAt = 1_700_000_000)), result)
        val request = requests.single()
        assertEquals(HttpMethod.Put, request.method)
        assertEquals("https://relay.example.com/v1/mailbox/queue", request.url.toString())
        assertEquals("3600", request.headers["X-Keyguard-Ttl"])
        val sent = assertIs<OutgoingContent.ByteArrayContent>(request.body)
        assertContentEquals(body, sent.bytes())
        assertEquals(3L, sent.contentLength)

        // Without a lifetime, the relay gives the longest.
        queue.add(ref, body)
        assertNull(requests.last().headers["X-Keyguard-Ttl"])
        assertCapabilitiesInHeaders()
    }

    @Test
    fun `an add answered with another entry, or none, breaks the protocol`() = runBlocking<Unit> {
        val badResponse = RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE)
        val other = client { status(HttpStatusCode.NoContent, "X-Keyguard-Entry" to entryOf(byteArrayOf(9))) }
        assertEquals(badResponse, other.add(ref, body))
        val none = client { status(HttpStatusCode.NoContent) }
        assertEquals(badResponse, none.add(ref, body))
    }

    @Test
    fun `an item over the cap never goes out`() = runBlocking<Unit> {
        val queue = client { status(HttpStatusCode.NoContent) }
        assertEquals(
            RelayQueueResult.TooLarge(),
            queue.add(ref, ByteArray(RelayMailboxQueueLimits.MAX_ITEM_BYTES + 1)),
        )
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a list returns the items oldest first`() = runBlocking<Unit> {
        val second = entryOf(byteArrayOf(4))
        val queue = client {
            respond(
                content = """{"items":[{"entry":"$entry","length":3,"expires":10},""" +
                    """{"entry":"$second","length":1,"expires":20,"future":true}]}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val result = assertIs<RelayQueueResult.Done<List<RelayQueueEntry>>>(queue.list(ref))
        assertEquals(listOf(RelayQueueEntry(entry, 3, 10), RelayQueueEntry(second, 1, 20)), result.value)
        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("https://relay.example.com/v1/mailbox/queue", request.url.toString())
        assertCapabilitiesInHeaders()

        val empty = client { respond("""{"items":[]}""", HttpStatusCode.OK) }
        assertEquals(RelayQueueResult.Done(emptyList()), empty.list(ref))
    }

    @Test
    fun `a batch list names the slots in its body and returns each listing in order`() = runBlocking<Unit> {
        val other = RelayQueueRef(ticket, "ef".repeat(32))
        val second = entryOf(byteArrayOf(4))
        val queue = client {
            respond(
                content = """{"slots":[{"items":[{"entry":"$entry","length":3,"expires":10},""" +
                    """{"entry":"$second","length":1,"expires":20}]},{"items":[]}]}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val result = queue.listMany(listOf(ref, other))
        assertEquals(
            RelayQueueResult.Done(
                listOf(listOf(RelayQueueEntry(entry, 3, 10), RelayQueueEntry(second, 1, 20)), emptyList()),
            ),
            result,
        )
        val request = requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("https://relay.example.com/v1/mailbox/queue/list", request.url.toString())
        assertEquals(ticket, request.headers["X-Keyguard-Ticket"])
        assertNull(request.headers["X-Keyguard-Item"])
        val sent = assertIs<OutgoingContent.ByteArrayContent>(request.body).bytes().decodeToString()
        assertEquals("""{"slots":["$slot","${other.slot}"]}""", sent)
        assertFalse(slot in request.url.toString())

        // Another number of listings than of slots breaks the protocol.
        val short = client { respond("""{"slots":[{"items":[]}]}""", HttpStatusCode.OK) }
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE), short.listMany(listOf(ref, other)))
        // A relay without batches: the caller lists one by one.
        val older = client { error(HttpStatusCode.MethodNotAllowed, "bad_request") }
        assertEquals(RelayQueueResult.Unsupported, older.listMany(listOf(ref)))
        // Nothing to list: no request.
        val none = client { error(HttpStatusCode.InternalServerError, "") }
        assertEquals(RelayQueueResult.Done(emptyList()), none.listMany(emptyList()))
        assertFailsWith<IllegalArgumentException> { none.listMany(listOf(ref, ref)) }
        assertFailsWith<IllegalArgumentException> {
            none.listMany(listOf(ref, RelayQueueRef("ff".repeat(16), other.slot)))
        }
    }

    @Test
    fun `a batch delete returns the items the relay could not delete`() = runBlocking<Unit> {
        val second = entryOf(byteArrayOf(4))
        val queue = client { respond("""{"failed":[1]}""", HttpStatusCode.OK) }
        assertEquals(RelayQueueResult.Done(setOf(1)), queue.deleteMany(listOf(ref to entry, ref to second)))
        val request = requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("https://relay.example.com/v1/mailbox/queue/delete", request.url.toString())
        assertNull(request.headers["X-Keyguard-Item"])
        val sent = assertIs<OutgoingContent.ByteArrayContent>(request.body).bytes().decodeToString()
        assertEquals(
            """{"items":[{"slot":"$slot","entry":"$entry"},{"slot":"$slot","entry":"$second"}]}""",
            sent,
        )
        // An index that names no item breaks the protocol.
        val bad = client { respond("""{"failed":[2]}""", HttpStatusCode.OK) }
        assertEquals(
            RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE),
            bad.deleteMany(listOf(ref to entry, ref to second)),
        )
        val full = client {
            error(HttpStatusCode.ServiceUnavailable, "storage_unavailable", HttpHeaders.RetryAfter to "60")
        }
        assertEquals(
            RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_UNAVAILABLE, 60),
            full.deleteMany(listOf(ref to entry)),
        )
        assertFailsWith<IllegalArgumentException> { full.deleteMany(listOf(ref to entry, ref to entry)) }
    }

    @Test
    fun `both batch paths validate the whole request before serving any item`() = runBlocking<Unit> {
        val fallback = object : RelayMailboxQueue {
            override suspend fun add(ref: RelayQueueRef, body: ByteArray, ttlSeconds: Long?) = error("Unexpected add")
            override suspend fun list(ref: RelayQueueRef) = error("Unexpected list")
            override suspend fun fetch(ref: RelayQueueRef, entry: String, maxBytes: Int) = error("Unexpected fetch")
            override suspend fun delete(ref: RelayQueueRef, entry: String) = error("Unexpected delete")
        }
        val otherTicket = RelayQueueRef("a".repeat(32), "b".repeat(64))
        val tooManySlots = List(RelayMailboxQueueBatchLimits.MAX_SLOTS + 1) { n ->
            RelayQueueRef(ticket, n.toString(16).padStart(64, '0'))
        }
        val tooManyItems = List(RelayMailboxQueueBatchLimits.MAX_ITEMS + 1) { n ->
            ref to n.toString(16).padStart(32, '0')
        }
        val item = ref to entry
        for (queue in listOf(fallback, client { error("Unexpected HTTP request") })) {
            assertEquals(RelayQueueResult.Done(emptyList()), queue.listMany(emptyList()))
            assertEquals(RelayQueueResult.Done(emptySet()), queue.deleteMany(emptyList()))
            assertFailsWith<IllegalArgumentException> { queue.listMany(listOf(ref, otherTicket)) }
            assertFailsWith<IllegalArgumentException> { queue.listMany(listOf(ref, ref)) }
            assertFailsWith<IllegalArgumentException> { queue.listMany(tooManySlots) }
            assertFailsWith<IllegalArgumentException> { queue.deleteMany(listOf(item, otherTicket to entry)) }
            assertFailsWith<IllegalArgumentException> { queue.deleteMany(listOf(item, item)) }
            assertFailsWith<IllegalArgumentException> { queue.deleteMany(listOf(item, ref to "bad")) }
            assertFailsWith<IllegalArgumentException> { queue.deleteMany(tooManyItems) }
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `without a batch, each slot and item goes by its own request`() = runBlocking<Unit> {
        val calls = mutableListOf<String>()
        val single = object : RelayMailboxQueue {
            override suspend fun add(ref: RelayQueueRef, body: ByteArray, ttlSeconds: Long?) =
                RelayQueueResult.Failed(RelayMailboxError.NETWORK)

            override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> {
                calls += "list"
                return RelayQueueResult.Done(listOf(RelayQueueEntry(entry, 3, 10)))
            }

            override suspend fun fetch(ref: RelayQueueRef, entry: String, maxBytes: Int) =
                RelayQueueResult.Failed(RelayMailboxError.NETWORK)

            override suspend fun delete(ref: RelayQueueRef, entry: String): RelayQueueResult<Unit> {
                calls += "delete"
                val first = calls.count { it == "delete" } < 2
                return if (first) RelayQueueResult.Done(Unit) else RelayQueueResult.TicketRequired
            }
        }
        val other = RelayQueueRef(ticket, "ef".repeat(32))
        assertEquals(
            RelayQueueResult.Done(listOf(listOf(RelayQueueEntry(entry, 3, 10)), listOf(RelayQueueEntry(entry, 3, 10)))),
            single.listMany(listOf(ref, other)),
        )
        // The first answer that is not done ends it.
        assertEquals(
            RelayQueueResult.TicketRequired,
            single.deleteMany(listOf(ref to entry, other to entry, ref to "00".repeat(16))),
        )
        assertEquals(listOf("list", "list", "delete", "delete"), calls)
    }

    @Test
    fun `a listing that breaks the protocol is a bad response`() = runBlocking<Unit> {
        val item = """{"entry":"$entry","length":3,"expires":10}"""
        listOf(
            "not json",
            """{"items":{}}""",
            """{"items":[{"entry":"${entry.uppercase()}","length":3,"expires":10}]}""",
            """{"items":[{"entry":"$entry","length":-1,"expires":10}]}""",
            """{"items":[{"entry":"$entry","length":262145,"expires":10}]}""",
            """{"items":[{"entry":"$entry","length":3}]}""",
            // More items than a slot holds.
            """{"items":[${List(RelayMailboxQueueLimits.MAX_ITEMS + 1) { item }.joinToString(",")}]}""",
            // Longer than any listing.
            """{"items":[${" ".repeat(70_000)}]}""",
        ).forEach { listing ->
            val queue = client { respond(listing, HttpStatusCode.OK) }
            assertEquals(RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE), queue.list(ref), listing.take(80))
        }
        val spaces = ByteArray(1_000_000) { ' '.code.toByte() }
        val streamed = client { respond(ByteReadChannel(spaces), HttpStatusCode.OK) }
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE), streamed.list(ref))
    }

    /**
     * An entry names its item: a listing that names one twice breaks the protocol, as one slot
     * of a batch listing does. A caller that deletes what it listed would name an item twice.
     */
    @Test
    fun `a listing that names an entry twice is a bad response`() = runBlocking<Unit> {
        val item = """{"entry":"$entry","length":3,"expires":10}"""
        val twice = client { respond("""{"items":[$item,$item]}""", HttpStatusCode.OK) }
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE), twice.list(ref))
        val other = RelayQueueRef(ticket, "ef".repeat(32))
        val many = client { respond("""{"slots":[{"items":[$item]},{"items":[$item,$item]}]}""", HttpStatusCode.OK) }
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE), many.listMany(listOf(ref, other)))
        // The same entry in two slots is two items.
        val apart = client { respond("""{"slots":[{"items":[$item]},{"items":[$item]}]}""", HttpStatusCode.OK) }
        assertIs<RelayQueueResult.Done<List<List<RelayQueueEntry>>>>(apart.listMany(listOf(ref, other)))
    }

    @Test
    fun `a fetch names the entry in the path and checks the body against it`() = runBlocking<Unit> {
        val queue = client {
            respond(content = body, status = HttpStatusCode.OK, headers = headersOf("X-Keyguard-Expires", "42"))
        }
        val result = assertIs<RelayQueueResult.Done<RelayQueueItem>>(queue.fetch(ref, entry, maxBytes = 3))
        assertEquals(entry, result.value.entry)
        assertContentEquals(body, result.value.body)
        assertEquals(42L, result.value.expiresAt)
        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("https://relay.example.com/v1/mailbox/queue/$entry", request.url.toString())
        assertCapabilitiesInHeaders()

        // Another body than the entry names: the relay holds bytes under a name not theirs.
        val wrong = client { respond(content = byteArrayOf(9, 9, 9), status = HttpStatusCode.OK) }
        assertEquals(RelayQueueResult.Mismatch, wrong.fetch(ref, entry, maxBytes = 3))
        val gone = client { error(HttpStatusCode.NotFound, "not_found") }
        assertEquals(RelayQueueResult.NotFound, gone.fetch(ref, entry, maxBytes = 3))
    }

    @Test
    fun `a body past the cap is never read whole`() = runBlocking<Unit> {
        // A declared length over the cap: the body is not read, not even up to the cap. (Closing a
        // response may look at whether a body has more, which takes a segment of it.)
        val declaredBody = CountingSource(1_000_000)
        val declared = client {
            respond(
                content = ByteReadChannel(declaredBody.buffered()),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentLength, "1000000"),
            )
        }
        assertEquals(
            RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE),
            declared.fetch(ref, entry, maxBytes = 50_000),
        )
        assertTrue(declaredBody.read.get() < 50_000, "${declaredBody.read.get()} bytes read")
        // A body without a length is read up to the cap and one byte more.
        // The channel takes a buffer's worth ahead of what is read of it, and no more.
        val streamedBody = ByteChannel(autoFlush = true)
        val written = AtomicLong()
        val writer = launch(Dispatchers.Default) {
            runCatching {
                repeat(10 * 1024) {
                    streamedBody.writeFully(ByteArray(1024))
                    written.addAndGet(1024)
                }
                streamedBody.flushAndClose()
            }
        }
        val streamed = client { respond(content = streamedBody, status = HttpStatusCode.OK) }
        assertEquals(
            RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE),
            streamed.fetch(ref, entry, maxBytes = 1_000),
        )
        writer.cancelAndJoin()
        assertTrue(written.get() < 3 * 1024 * 1024, "${written.get()} bytes written")
    }

    @Test
    fun `fetch uses the protocol cap even if the caller accepts more`() = runBlocking<Unit> {
        val large = ByteArray(RelayMailboxQueueLimits.MAX_ITEM_BYTES + 1)
        val queue = client { respond(content = ByteReadChannel(large), status = HttpStatusCode.OK) }
        assertEquals(
            RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE),
            queue.fetch(ref, entryOf(large), maxBytes = large.size),
        )
    }

    /** A body of [size] zero bytes that counts the bytes [read] of it. */
    private class CountingSource(
        private val size: Long,
    ) : RawSource {
        val read = AtomicLong()

        override fun readAtMostTo(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            val left = size - read.get()
            if (left <= 0L) return -1L
            val count = minOf(byteCount, left)
            sink.write(ByteArray(count.toInt()))
            read.addAndGet(count)
            return count
        }

        override fun close() = Unit
    }

    @Test
    fun `a delete names the entry, and a gone item is deleted`() = runBlocking<Unit> {
        val queue = client { status(HttpStatusCode.NoContent) }
        assertEquals(RelayQueueResult.Done(Unit), queue.delete(ref, entry))
        val request = requests.single()
        assertEquals(HttpMethod.Delete, request.method)
        assertEquals("https://relay.example.com/v1/mailbox/queue/$entry", request.url.toString())
        assertCapabilitiesInHeaders()
    }

    @Test
    fun `a success other than the relay's answer is a bad response`() = runBlocking<Unit> {
        val badResponse = RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE)
        // Such as a proxy's page.
        val page = client { status(HttpStatusCode.OK, "X-Keyguard-Entry" to entry) }
        assertEquals(badResponse, page.delete(ref, entry))
        assertEquals(badResponse, page.add(ref, body))
    }

    @Test
    fun `a redirect is not followed, so the capabilities stay with the relay`() = runBlocking<Unit> {
        val engine = MockEngine { request ->
            requests += request
            respond(
                content = ByteReadChannel.Empty,
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "https://elsewhere.example.com/"),
            )
        }
        val queues = KtorKeyguardRelayQueues(HttpClient(engine)) { MessageDigest.getInstance("SHA-256").digest(it) }
        val queue = queues.get(RelayEndpoint("wss://relay.example.com/v1/ws"))
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE), queue.list(ref))
        assertEquals("relay.example.com", requests.single().url.host)
        queues.close()
    }

    @Test
    fun `an entry that is not one never goes out, nor in the message`() = runBlocking<Unit> {
        val queue = client { status(HttpStatusCode.NoContent) }
        val bad = "zz" + entry.drop(2)
        val e = assertFailsWith<IllegalArgumentException> { queue.fetch(ref, bad, maxBytes = 3) }
        assertFalse(e.message.orEmpty().contains(bad))
        assertFailsWith<IllegalArgumentException> { queue.delete(ref, entry.uppercase()) }
        assertTrue(requests.isEmpty())
        // Neither a slot name nor a ticket shows in a message or a string.
        val badSlot = assertFailsWith<IllegalArgumentException> { RelayQueueRef(ticket, slot.drop(2)) }
        assertFalse(badSlot.message.orEmpty().contains(slot.drop(2)))
        assertFalse(ticket in ref.toString() || slot in ref.toString())
        assertFalse(ticket in RelayHoldState.Open("peer", ticket).toString())
        assertFalse(ticket in RelayState.Joined("peer", ticket).toString())
    }

    @Test
    fun `every refusal maps to its result`() = runBlocking<Unit> {
        val retry = HttpHeaders.RetryAfter to "7"
        val cases = listOf(
            Triple(HttpStatusCode.BadRequest, "bad_request", RelayQueueResult.Failed(RelayMailboxError.BAD_REQUEST)),
            Triple(
                HttpStatusCode.Unauthorized,
                "unauthorized",
                RelayQueueResult.Failed(RelayMailboxError.UNAUTHORIZED),
            ),
            Triple(HttpStatusCode.Forbidden, "ticket_required", RelayQueueResult.TicketRequired),
            // A relay without the kind.
            Triple(HttpStatusCode.NotFound, "not_found", RelayQueueResult.Unsupported),
            Triple(HttpStatusCode.MethodNotAllowed, "", RelayQueueResult.Unsupported),
            Triple(HttpStatusCode.RequestTimeout, "timeout", RelayQueueResult.Failed(RelayMailboxError.TIMEOUT)),
            Triple(HttpStatusCode.PayloadTooLarge, "item_too_big", RelayQueueResult.TooLarge(7)),
            Triple(
                HttpStatusCode.TooManyRequests,
                "rate_limited",
                RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, 7),
            ),
            Triple(
                HttpStatusCode.ServiceUnavailable,
                "storage_unavailable",
                RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_UNAVAILABLE, 7),
            ),
            // The relay's own budget of requests, or of downloads in flight.
            Triple(
                HttpStatusCode.ServiceUnavailable,
                "rate_limited",
                RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, 7),
            ),
            Triple(HttpStatusCode.InsufficientStorage, "slot_full", RelayQueueResult.SlotFull(7)),
            Triple(
                HttpStatusCode.InsufficientStorage,
                "storage_full",
                RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_FULL, 7),
            ),
            Triple(
                HttpStatusCode.PreconditionFailed,
                "tag_mismatch",
                RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE),
            ),
            Triple(HttpStatusCode.InternalServerError, "", RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE)),
        )
        cases.forEach { (code, error, expected) ->
            val queue = client { error(code, error, retry) }
            assertEquals(expected, queue.add(ref, body), "$code $error")
        }
        // A list and a delete read them as an add does; a fetch reads a 404 as a gone item.
        val missing = client { error(HttpStatusCode.NotFound, "not_found") }
        assertEquals(RelayQueueResult.Unsupported, missing.list(ref))
        assertEquals(RelayQueueResult.Unsupported, missing.delete(ref, entry))
        assertEquals(RelayQueueResult.NotFound, missing.fetch(ref, entry, maxBytes = 3))
        val full = client { error(HttpStatusCode.ServiceUnavailable, "storage_unavailable", retry) }
        assertEquals(RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_UNAVAILABLE, 7), full.list(ref))
        // A refusal without a time, or without a code, leaves it to the caller.
        val untimed = client { status(HttpStatusCode.InsufficientStorage) }
        assertEquals(RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_FULL, null), untimed.add(ref, body))
    }

    @Test
    fun `a broken or stalled refusal body keeps the retry delay`() = runBlocking<Unit> {
        val retry = headersOf(HttpHeaders.RetryAfter, "7")
        val broken = ByteChannel().apply { cancel(IOException("body cut short")) }
        val unavailable = client { respond(broken, HttpStatusCode.ServiceUnavailable, retry) }
        val full = client { respond(ByteChannel(), HttpStatusCode.InsufficientStorage, retry) }
        val limited = client { respond(ByteChannel(), HttpStatusCode.TooManyRequests, retry) }
        withTimeout(5_000L) {
            assertEquals(
                RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_UNAVAILABLE, 7),
                unavailable.list(ref),
            )
            assertEquals(RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_FULL, 7), full.list(ref))
            assertEquals(RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, 7), limited.list(ref))
        }
    }

    @Test
    fun `a network failure, or a request that takes too long, is reported, not thrown`() = runBlocking<Unit> {
        val failing = client { throw IOException("unreachable") }
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.NETWORK), failing.list(ref))
        val stalled = client(requestTimeoutMs = 100L) { awaitCancellation() }
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.NETWORK), stalled.fetch(ref, entry, maxBytes = 3))
    }

    @Test
    fun `a relay without a token gets none`() = runBlocking<Unit> {
        val queue = client(RelayEndpoint("http://localhost:8080")) { respond("""{"items":[]}""", HttpStatusCode.OK) }
        queue.list(ref)
        val request = requests.single()
        assertEquals("http://localhost:8080/v1/mailbox/queue", request.url.toString())
        assertNull(request.headers[HttpHeaders.Authorization])
    }

    private fun entryOf(body: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(body).copyOf(16).toHexString()
}
