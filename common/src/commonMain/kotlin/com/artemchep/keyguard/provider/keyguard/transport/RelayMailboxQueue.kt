package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.util.isLowerHexDigit
import com.artemchep.keyguard.common.util.readBodyAtMostOrNull
import com.artemchep.keyguard.feature.p2psync.model.JsonLimits
import io.ktor.client.HttpClient
import io.ktor.client.plugins.CurlUserAgent
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.coroutines.coroutineContext

/**
 * A queue slot the relay keeps: the [slot] name, 32 bytes in lowercase hex, asked for under
 * the [ticket] of an open relay connection, in a room or not, see [RelayHoldState.Open.ticket].
 * Both are capabilities: they go in headers, never in a URL, a log line or a message.
 */
class RelayQueueRef(
    val ticket: String,
    val slot: String,
) {
    init {
        require(RelayCodec.isTicket(ticket)) { "Not a relay ticket" }
        require(slot.length == SLOT_LENGTH && slot.all(Char::isLowerHexDigit)) { "Not a slot name" }
    }

    override fun toString(): String = "RelayQueueRef"

    companion object {
        /** The characters of a slot name: 32 bytes in lowercase hex. */
        const val SLOT_LENGTH: Int = 64

        /** The characters of an entry: 16 bytes in lowercase hex. */
        const val ENTRY_LENGTH: Int = 32

        /** `true` if [value] is an entry: 16 bytes in lowercase hex. */
        fun isEntry(value: String): Boolean =
            value.length == ENTRY_LENGTH && value.all(Char::isLowerHexDigit)
    }
}

/** An item the relay added to a slot: its [entry], and when it expires, in Unix seconds, if the relay said. */
data class RelayQueueAdded(
    val entry: String,
    val expiresAt: Long?,
)

/**
 * An item of a slot as the relay lists it: its [entry], its [length] in bytes and when it
 * [expiresAt], in Unix seconds.
 */
data class RelayQueueEntry(
    val entry: String,
    val length: Long,
    val expiresAt: Long,
)

/** An item fetched from a slot: its [entry], the [body] whose hash it is, and when it expires, if the relay said. */
class RelayQueueItem(
    val entry: String,
    val body: ByteArray,
    val expiresAt: Long?,
)

/** How a request for a queue slot went, see [RelayMailboxQueue]. */
sealed interface RelayQueueResult<out T> {
    /** The request did what it asks, with the [value] it returns. */
    data class Done<out T>(val value: T) : RelayQueueResult<T>

    /** 404 to a fetch: the slot holds no such item; it was never added, it expired or it was deleted. */
    data object NotFound : RelayQueueResult<Nothing>

    /** 507 `slot_full`: the slot holds as many items or bytes as it may; nothing more fits for [retryAfterSeconds]. */
    data class SlotFull(val retryAfterSeconds: Long?) : RelayQueueResult<Nothing>

    /**
     * The relay is full, [RelayMailboxError.STORAGE_FULL], over an allowance of this address,
     * [RelayMailboxError.RATE_LIMITED], or keeps no items for now,
     * [RelayMailboxError.STORAGE_UNAVAILABLE]: no request to it should go out for the
     * [retryAfterSeconds] it names. A 503 or 507 with an unreadable or unknown body uses
     * the storage error for that status and still carries the delay.
     */
    data class RetryLater(
        val error: RelayMailboxError,
        val retryAfterSeconds: Long?,
    ) : RelayQueueResult<Nothing>

    /** 403: the ticket is not one of an open connection that sent a frame recently. */
    data object TicketRequired : RelayQueueResult<Nothing>

    /**
     * The relay keeps no queue slots: 405, or 404 to anything but a fetch. A relay that has
     * them names [RelayCodec.FEATURE_MAILBOX_QUEUE] in its welcome.
     */
    data object Unsupported : RelayQueueResult<Nothing>

    /** 413, or a body over [RelayMailboxQueueLimits.MAX_ITEM_BYTES]: the item is larger than the relay takes. */
    data class TooLarge(val retryAfterSeconds: Long? = null) : RelayQueueResult<Nothing>

    /**
     * To a fetch: the body the relay returned is not the one the entry names. The relay holds
     * bytes nobody added under it, and returns them again each time: only a delete ends it.
     */
    data object Mismatch : RelayQueueResult<Nothing>

    /**
     * The request failed with [error]. [RelayMailboxError.NETWORK] and
     * [RelayMailboxError.TIMEOUT] permit an idempotent retry, since the outcome of a
     * write may be unknown. [RelayMailboxError.BAD_REQUEST] and
     * [RelayMailboxError.BAD_RESPONSE] require fixing the protocol, and
     * [RelayMailboxError.UNAUTHORIZED] requires correcting the credentials.
     */
    data class Failed(val error: RelayMailboxError) : RelayQueueResult<Nothing>
}

/**
 * The queue slots a relay keeps, `{relay}/v1/mailbox/queue`: one device adds items to a
 * slot, the other lists, fetches and deletes them. An item's entry is the first 16 bytes of
 * the SHA-256 of its body, so the same body added twice is one item. Both [list] and
 * [listMany] return each entry at most once per slot.
 */
interface RelayMailboxQueue {
    /**
     * Adds the sealed [body] to the slot, for [ttlSeconds] at most, or the longest the relay
     * keeps an item. A body the slot holds already is the same item: the answer names its
     * entry and its first expiry.
     */
    suspend fun add(
        ref: RelayQueueRef,
        body: ByteArray,
        ttlSeconds: Long? = null,
    ): RelayQueueResult<RelayQueueAdded>

    /** Lists the live items of the slot, oldest first; a slot nobody used is empty. */
    suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>>

    /**
     * Returns the item [entry] of the slot. A body over [maxBytes] or the protocol's
     * [RelayMailboxQueueLimits.MAX_ITEM_BYTES] cap fails as [RelayMailboxError.BAD_RESPONSE].
     * A body that is not the one [entry] names is [RelayQueueResult.Mismatch].
     */
    suspend fun fetch(
        ref: RelayQueueRef,
        entry: String,
        maxBytes: Int,
    ): RelayQueueResult<RelayQueueItem>

    /** Deletes the item [entry] of the slot; one that is gone already is deleted too. */
    suspend fun delete(
        ref: RelayQueueRef,
        entry: String,
    ): RelayQueueResult<Unit>

    /**
     * Lists the live items of each slot of [refs], oldest first, in the order of [refs], in
     * one request: the relay's batch list, for a relay that has one
     * ([RelayMailboxQueueLimits.batch]), of at most [RelayMailboxQueueBatchLimits.slots]
     * distinct slots under one ticket. A relay without it answers
     * [RelayQueueResult.Unsupported]: [listEach] lists them one by one. By default, this
     * does too.
     */
    suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
        listBatchTicket(refs)
        return listEach(refs)
    }

    /**
     * Deletes each of [items], a slot and the entry of an item in it, in one request: the
     * relay's batch delete, as [listMany] is its batch list, of at most
     * [RelayMailboxQueueBatchLimits.items] distinct items under one ticket. One that is gone
     * already is deleted too. Returns the indices of [items] the relay could not delete:
     * they stay. A failed or cancelled request may have removed a prefix of the items.
     * It is safe to replay every unconfirmed item. By default, [deleteEach] deletes
     * them one by one.
     */
    suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
        deleteBatchTicket(items)
        return deleteEach(items)
    }
}

/** Validates the slots before any request; an empty batch needs no ticket. */
internal fun listBatchTicket(refs: List<RelayQueueRef>): String? {
    val ticket = refs.firstOrNull()?.ticket ?: return null
    require(refs.size <= RelayMailboxQueueBatchLimits.MAX_SLOTS) { "Too many slots" }
    require(refs.all { it.ticket == ticket }) { "The slots are of different tickets" }
    require(refs.distinctBy { it.slot }.size == refs.size) { "A slot is named twice" }
    return ticket
}

/** Validates every item before any request; an empty batch needs no ticket. */
internal fun deleteBatchTicket(items: List<Pair<RelayQueueRef, String>>): String? {
    val ticket = items.firstOrNull()?.first?.ticket ?: return null
    require(items.size <= RelayMailboxQueueBatchLimits.MAX_ITEMS) { "Too many items" }
    require(items.all { (ref, _) -> ref.ticket == ticket }) { "The items are of different tickets" }
    require(items.all { (_, entry) -> RelayQueueRef.isEntry(entry) }) { "Not an entry" }
    require(items.distinctBy { (ref, entry) -> ref.slot to entry }.size == items.size) { "An item is named twice" }
    return ticket
}

/**
 * Lists each slot of [refs] with its own request, in order; the first answer that is not
 * [RelayQueueResult.Done] ends it, and is the answer.
 */
suspend fun RelayMailboxQueue.listEach(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
    val listed = ArrayList<List<RelayQueueEntry>>(refs.size)
    for (ref in refs) {
        coroutineContext[RelayQueueGate]?.pass?.invoke()
        when (val answer = list(ref)) {
            is RelayQueueResult.Done -> listed += answer.value
            else -> return answer.notDone()
        }
    }
    return RelayQueueResult.Done(listed)
}

/**
 * Deletes each of [items] with its own request, in order; the first answer that is not
 * [RelayQueueResult.Done] ends it, and is the answer. A failure or cancellation may
 * leave a prefix deleted. It is safe to replay every unconfirmed item.
 */
suspend fun RelayMailboxQueue.deleteEach(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
    for ((ref, entry) in items) {
        coroutineContext[RelayQueueGate]?.pass?.invoke()
        val answer = delete(ref, entry)
        if (answer !is RelayQueueResult.Done) return answer.notDone()
    }
    return RelayQueueResult.Done(emptySet())
}

/** This answer, which is not [RelayQueueResult.Done], as one of any type. */
private fun RelayQueueResult<*>.notDone(): RelayQueueResult<Nothing> = when (this) {
    is RelayQueueResult.Done -> RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE)
    is RelayQueueResult.SlotFull -> this
    is RelayQueueResult.RetryLater -> this
    is RelayQueueResult.Failed -> this
    RelayQueueResult.NotFound -> RelayQueueResult.NotFound
    RelayQueueResult.TicketRequired -> RelayQueueResult.TicketRequired
    RelayQueueResult.Unsupported -> RelayQueueResult.Unsupported
    is RelayQueueResult.TooLarge -> this
    RelayQueueResult.Mismatch -> RelayQueueResult.Mismatch
}

/** The entry of [body] in a queue slot: the first 16 bytes of its [sha256], in lowercase hex. */
fun relayQueueEntryOf(
    body: ByteArray,
    sha256: (ByteArray) -> ByteArray,
): String = sha256(body).copyOf(RelayQueueRef.ENTRY_LENGTH / 2).toHexString()

/** Returns the [RelayMailboxQueue] of a relay. */
fun interface KeyguardRelayQueues {
    fun get(endpoint: RelayEndpoint): RelayMailboxQueue

    companion object {
        /** No relay keeps queue slots: every request fails as the network would. */
        val NONE: KeyguardRelayQueues = KeyguardRelayQueues { UnreachableRelayMailboxQueue }
    }
}

/**
 * The [RelayMailboxQueueClient]s of the relays, over the engine of [httpClient]: its
 * connections, timeouts and trust settings, but none of its plugins, as
 * [KtorKeyguardRelayMailboxes] does. [sha256] names the entry of a body.
 */
class KtorKeyguardRelayQueues(
    httpClient: HttpClient,
    private val sha256: (ByteArray) -> ByteArray,
) : KeyguardRelayQueues, AutoCloseable {
    /**
     * Shares the engine, which it does not close. It follows no redirect: the ticket and the
     * slot name go in headers, which a redirect to another host would carry along.
     */
    private val httpClient = HttpClient(httpClient.engine) {
        CurlUserAgent()
        followRedirects = false
    }

    override fun get(endpoint: RelayEndpoint): RelayMailboxQueue = RelayMailboxQueueClient(httpClient, endpoint, sha256)

    /**
     * Ends its client. An owner closes it before the client it was made from: the engine
     * waits for every client of its own before it stops.
     */
    override fun close() {
        httpClient.close()
    }
}

private object UnreachableRelayMailboxQueue : RelayMailboxQueue {
    private val failure = RelayQueueResult.Failed(RelayMailboxError.NETWORK)

    override suspend fun add(ref: RelayQueueRef, body: ByteArray, ttlSeconds: Long?) = failure

    override suspend fun list(ref: RelayQueueRef) = failure

    override suspend fun fetch(ref: RelayQueueRef, entry: String, maxBytes: Int) = failure

    override suspend fun delete(ref: RelayQueueRef, entry: String) = failure
}

/**
 * The [RelayMailboxQueue] of the relay at [endpoint], over HTTP on [httpClient]. Every
 * request carries the token of the relay, if it has one, the ticket and the slot name, see
 * [RelayQueueRef]; an entry goes in the path, as the relay asks. A body is streamed and
 * read up to one byte past its limit by this client, and checked against
 * its entry with [sha256].
 */
// One function per request of the protocol, and its parts.
@Suppress("TooManyFunctions")
class RelayMailboxQueueClient(
    private val httpClient: HttpClient,
    private val endpoint: RelayEndpoint,
    private val sha256: (ByteArray) -> ByteArray,
    private val requestTimeoutMs: Long = RelayMailboxClient.REQUEST_TIMEOUT_MS,
) : RelayMailboxQueue {
    companion object {
        const val HEADER_ENTRY: String = "X-Keyguard-Entry"

        /** The longest listing this client reads: 64 items take less than 6 KiB. */
        private const val MAX_LIST_BYTES = 64L * 1024L

        /** The longest error body this client reads. */
        private const val MAX_ERROR_BYTES = 1024L

        /** How long the subtype of a known refusal may take to arrive. */
        private const val ERROR_BODY_TIMEOUT_MS = 250L

        private const val SLOT_FULL = "slot_full"

        private const val RATE_LIMITED = "rate_limited"

        /** The paths of the batches, after `queue/`. */
        private const val BATCH_LIST = "list"
        private const val BATCH_DELETE = "delete"

        /** The longest batch listing this client reads: 128 slots of 64 items take about 750 KiB. */
        private const val MAX_LIST_MANY_BYTES = 1024L * 1024L

        /** The longest answer to a batch delete this client reads: 256 indices take under 2 KiB. */
        private const val MAX_DELETE_MANY_BYTES = 16L * 1024L
    }

    override suspend fun add(
        ref: RelayQueueRef,
        body: ByteArray,
        ttlSeconds: Long?,
    ): RelayQueueResult<RelayQueueAdded> {
        // The relay refuses it before its body: it need not go out.
        if (body.size > RelayMailboxQueueLimits.MAX_ITEM_BYTES) return RelayQueueResult.TooLarge()
        val entry = entryOf(body)
        return exchange(
            method = HttpMethod.Put,
            ref = ref,
            configure = {
                ttlSeconds?.let { header(RelayMailboxClient.HEADER_TTL, it.toString()) }
                setBody(ByteArrayContent(body, ContentType.Application.OctetStream))
            },
        ) { response ->
            // The relay names the item by the body it took.
            if (response.status == HttpStatusCode.NoContent && response.headers[HEADER_ENTRY] == entry) {
                RelayQueueResult.Done(RelayQueueAdded(entry, response.expiresAt()))
            } else {
                badResponse
            }
        }
    }

    override suspend fun list(
        ref: RelayQueueRef,
    ): RelayQueueResult<List<RelayQueueEntry>> = exchange(
        method = HttpMethod.Get,
        ref = ref,
    ) { response ->
        response
            .takeIf { it.status == HttpStatusCode.OK }
            ?.readBodyAtMostOrNull(MAX_LIST_BYTES)
            ?.let(::decodeListing)
            ?.let { RelayQueueResult.Done(it) }
            ?: badResponse
    }

    override suspend fun fetch(
        ref: RelayQueueRef,
        entry: String,
        maxBytes: Int,
    ): RelayQueueResult<RelayQueueItem> {
        require(RelayQueueRef.isEntry(entry)) { "Not an entry" }
        return exchange(
            method = HttpMethod.Get,
            ref = ref,
            entry = entry,
        ) { response ->
            val body = response
                .takeIf { it.status == HttpStatusCode.OK && maxBytes >= 0 }
                ?.readBodyAtMostOrNull(minOf(maxBytes, RelayMailboxQueueLimits.MAX_ITEM_BYTES).toLong())
            when {
                body == null -> badResponse
                // A body that is not the one asked for: the relay holds it under a name not its own.
                entryOf(body) != entry -> RelayQueueResult.Mismatch
                else -> RelayQueueResult.Done(RelayQueueItem(entry, body, response.expiresAt()))
            }
        }
    }

    override suspend fun delete(
        ref: RelayQueueRef,
        entry: String,
    ): RelayQueueResult<Unit> {
        require(RelayQueueRef.isEntry(entry)) { "Not an entry" }
        return exchange(
            method = HttpMethod.Delete,
            ref = ref,
            entry = entry,
        ) { response ->
            // Any other success is not the relay's answer, such as a proxy's page.
            if (response.status == HttpStatusCode.NoContent) RelayQueueResult.Done(Unit) else badResponse
        }
    }

    override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
        val ticket = listBatchTicket(refs) ?: return RelayQueueResult.Done(emptyList())
        val body = queueJson.encodeToString(ListManyJson.serializer(), ListManyJson(refs.map { it.slot }))
        return exchange(
            method = HttpMethod.Post,
            ticket = ticket,
            slot = null,
            entry = BATCH_LIST,
            configure = { setBody(TextContent(body, ContentType.Application.Json)) },
        ) { response ->
            response
                .takeIf { it.status == HttpStatusCode.OK }
                ?.readBodyAtMostOrNull(MAX_LIST_MANY_BYTES)
                ?.let { decodeListMany(it, slots = refs.size) }
                ?.let { RelayQueueResult.Done(it) }
                ?: badResponse
        }
    }

    override suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
        val ticket = deleteBatchTicket(items) ?: return RelayQueueResult.Done(emptySet())
        val json = DeleteManyJson(items.map { (ref, entry) -> SlotEntryJson(ref.slot, entry) })
        val body = queueJson.encodeToString(DeleteManyJson.serializer(), json)
        return exchange(
            method = HttpMethod.Post,
            ticket = ticket,
            slot = null,
            entry = BATCH_DELETE,
            configure = { setBody(TextContent(body, ContentType.Application.Json)) },
        ) { response ->
            response
                .takeIf { it.status == HttpStatusCode.OK }
                ?.readBodyAtMostOrNull(MAX_DELETE_MANY_BYTES)
                ?.let { decodeFailed(it, items = items.size) }
                ?.let { RelayQueueResult.Done(it) }
                ?: badResponse
        }
    }

    private fun entryOf(body: ByteArray): String = relayQueueEntryOf(body, sha256)

    /**
     * Sends a request for the slot of [ref], or for its item [entry], and returns what
     * [onSuccess] makes of a 2xx answer, or the refusal; a network failure, or a request that
     * takes longer than [requestTimeoutMs], is [RelayMailboxError.NETWORK].
     */
    private suspend fun <T> exchange(
        method: HttpMethod,
        ref: RelayQueueRef,
        entry: String? = null,
        configure: HttpRequestBuilder.() -> Unit = {},
        onSuccess: suspend (HttpResponse) -> RelayQueueResult<T>,
    ): RelayQueueResult<T> = exchange(method, ref.ticket, ref.slot, entry, configure, onSuccess)

    /**
     * [exchange] under [ticket], for the slot [slot] if the request names one in a header;
     * a batch names its slots in its body.
     */
    @Suppress("LongParameterList") // A request's method, capabilities, path, body and answer.
    private suspend fun <T> exchange(
        method: HttpMethod,
        ticket: String,
        slot: String?,
        entry: String?,
        configure: HttpRequestBuilder.() -> Unit,
        onSuccess: suspend (HttpResponse) -> RelayQueueResult<T>,
    ): RelayQueueResult<T> {
        var retryOnFailure: RelayQueueResult.RetryLater? = null
        val answer = withTimeoutOrNull(requestTimeoutMs) {
            runCatchingUnlessCancelled {
                // A plain request buffers the whole body before returning: the body is streamed instead.
                httpClient.prepareRequest(endpoint.mailboxQueueUrl(entry)) {
                    this.method = method
                    relayRequest(endpoint.token)
                    header(RelayMailboxClient.HEADER_TICKET, ticket)
                    slot?.let { header(RelayMailboxClient.HEADER_ITEM, it) }
                    configure()
                }.execute { response ->
                    if (response.status.isSuccess()) {
                        onSuccess(response)
                    } else {
                        val refusal = refusalOf(response, fetch = method == HttpMethod.Get && entry != null)
                        if (refusal is RelayQueueResult.RetryLater) {
                            // Preserve the status and delay if the request deadline ends during the body.
                            retryOnFailure = refusal
                            refineRefusal(response, refusal)
                        } else {
                            refusal
                        }
                    }
                }
            }.getOrNull()
        }
        return answer ?: retryOnFailure ?: RelayQueueResult.Failed(RelayMailboxError.NETWORK)
    }

    /** The refusal of the [response]; a 404 is [RelayQueueResult.NotFound] only to a [fetch]. */
    private fun refusalOf(
        response: HttpResponse,
        fetch: Boolean,
    ): RelayQueueResult<Nothing> {
        val retryAfter = response.headers[HttpHeaders.RetryAfter]
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it >= 0L }
        return when (response.status) {
            HttpStatusCode.BadRequest -> RelayQueueResult.Failed(RelayMailboxError.BAD_REQUEST)
            HttpStatusCode.Unauthorized -> RelayQueueResult.Failed(RelayMailboxError.UNAUTHORIZED)
            HttpStatusCode.Forbidden -> RelayQueueResult.TicketRequired
            HttpStatusCode.NotFound -> if (fetch) RelayQueueResult.NotFound else RelayQueueResult.Unsupported
            HttpStatusCode.MethodNotAllowed -> RelayQueueResult.Unsupported
            HttpStatusCode.RequestTimeout -> RelayQueueResult.Failed(RelayMailboxError.TIMEOUT)
            HttpStatusCode.PayloadTooLarge -> RelayQueueResult.TooLarge(retryAfter)
            HttpStatusCode.TooManyRequests -> RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, retryAfter)
            HttpStatusCode.ServiceUnavailable ->
                RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_UNAVAILABLE, retryAfter)
            HttpStatusCode.InsufficientStorage ->
                RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_FULL, retryAfter)

            else -> badResponse
        }
    }

    /** A 503 or a 507 may give a more specific reason in its body. */
    private suspend fun refineRefusal(
        response: HttpResponse,
        refusal: RelayQueueResult.RetryLater,
    ): RelayQueueResult<Nothing> {
        if (response.status == HttpStatusCode.TooManyRequests) return refusal
        val code = withTimeoutOrNull(ERROR_BODY_TIMEOUT_MS) {
            runCatchingUnlessCancelled {
                response.readBodyAtMostOrNull(MAX_ERROR_BYTES)?.let { bytes ->
                    queueJson.decodeFromString(ErrorJson.serializer(), bytes.decodeToString()).error
                }
            }.getOrNull()
        }
        return when {
            response.status == HttpStatusCode.ServiceUnavailable && code == RATE_LIMITED ->
                refusal.copy(error = RelayMailboxError.RATE_LIMITED)
            response.status == HttpStatusCode.InsufficientStorage && code == SLOT_FULL ->
                RelayQueueResult.SlotFull(refusal.retryAfterSeconds)
            else -> refusal
        }
    }

    private val badResponse = RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE)
}

/** Unknown fields are ignored. */
private val queueJson = Json {
    ignoreUnknownKeys = true
}

/** A listing is flat: an object of a list of objects of numbers and strings. */
private val queueJsonLimits = JsonLimits(maxDepth = 4, maxNodes = 1024)

/** A batch listing is flat too, with up to 128 slots of 64 items of 3 fields. */
private val queueManyJsonLimits = JsonLimits(maxDepth = 6, maxNodes = 65_536)

/** The items of a listing, or `null` if it breaks the protocol. */
private fun decodeListing(bytes: ByteArray): List<RelayQueueEntry>? {
    // A SerializationException is an IllegalArgumentException.
    val decoded = try {
        bytes
            .takeIf(queueJsonLimits::admits)
            ?.let { queueJson.decodeFromString(ListingJson.serializer(), it.decodeToString()).items }
    } catch (expected: IllegalArgumentException) {
        null
    }
    return decoded?.let(::entriesOf)
}

/** The items of each of the [slots] of a batch listing, or `null` if it breaks the protocol. */
private fun decodeListMany(bytes: ByteArray, slots: Int): List<List<RelayQueueEntry>>? {
    // A SerializationException is an IllegalArgumentException.
    val decoded = try {
        bytes
            .takeIf(queueManyJsonLimits::admits)
            ?.let { queueJson.decodeFromString(ListManyAnswerJson.serializer(), it.decodeToString()).slots }
    } catch (expected: IllegalArgumentException) {
        null
    }
    return decoded
        ?.takeIf { it.size == slots }
        ?.map { entriesOf(it.items) }
        ?.let { listed -> listed.filterNotNull().takeIf { it.size == listed.size } }
}

/**
 * The indices of the [items] of a batch delete the relay could not delete, or `null` if the
 * answer breaks the protocol.
 */
private fun decodeFailed(bytes: ByteArray, items: Int): Set<Int>? {
    // A SerializationException is an IllegalArgumentException.
    val failed = try {
        bytes
            .takeIf(queueJsonLimits::admits)
            ?.let { queueJson.decodeFromString(DeleteManyAnswerJson.serializer(), it.decodeToString()).failed }
    } catch (expected: IllegalArgumentException) {
        null
    }
    return failed
        ?.takeIf { indices -> indices.all { it in 0 until items } && indices.distinct().size == indices.size }
        ?.toSet()
}

/**
 * The items of a slot's listing, or `null` if they break the protocol: an entry names one item,
 * so a listing that names one twice does too.
 */
private fun entriesOf(items: List<ItemJson>): List<RelayQueueEntry>? {
    val valid = items.size <= RelayMailboxQueueLimits.MAX_ITEMS &&
        items.all { item ->
            RelayQueueRef.isEntry(item.entry) &&
                item.length in 0L..RelayMailboxQueueLimits.MAX_ITEM_BYTES.toLong() &&
                item.expires >= 0L
        } &&
        items.distinctBy { it.entry }.size == items.size
    return items
        .takeIf { valid }
        ?.map { RelayQueueEntry(entry = it.entry, length = it.length, expiresAt = it.expires) }
}

/** `{"items":[{"entry":"<32 hex>","length":N,"expires":S}]}`, as the relay lists a slot. */
@Serializable
private class ListingJson(
    val items: List<ItemJson>,
)

@Serializable
private class ItemJson(
    val entry: String,
    val length: Long,
    val expires: Long,
)

/** `{"slots":["<64 hex>",...]}`, a batch list. */
@Serializable
private class ListManyJson(
    val slots: List<String>,
)

/** `{"slots":[{"items":[...]},...]}`, the relay's batch listing. */
@Serializable
private class ListManyAnswerJson(
    val slots: List<ListingJson>,
)

/** `{"items":[{"slot":"<64 hex>","entry":"<32 hex>"},...]}`, a batch delete. */
@Serializable
private class DeleteManyJson(
    val items: List<SlotEntryJson>,
)

@Serializable
private class SlotEntryJson(
    val slot: String,
    val entry: String,
)

/** `{"failed":[i,...]}`, the relay's answer to a batch delete. */
@Serializable
private class DeleteManyAnswerJson(
    val failed: List<Int>,
)

/** `{"error":"<code>"}`, as the relay refuses a request. */
@Serializable
private class ErrorJson(
    val error: String,
)
