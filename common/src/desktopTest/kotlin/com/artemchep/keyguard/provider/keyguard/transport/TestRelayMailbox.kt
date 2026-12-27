package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.feature.p2psync.mailbox.MailboxKind
import kotlinx.coroutines.awaitCancellation
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * TEST ONLY: the items a [TestRelay] keeps for the devices that are offline, in memory, with
 * the rules of the relay: a request needs a live ticket of the relay, an item is at most as
 * large as its kind allows, a PUT replaces the item there unless it is write-once, see
 * [RelayMailbox.put], a GET with the tag of the item is not modified, and an expired item
 * is gone. Each upload gets a new `ETag`, and a GET with a download that holds the start
 * of the upload gets only the rest, as a 206 carries it, see [RelayMailbox.get].
 *
 * It keeps queue slots too, see [RelayMailboxQueue], with the rules of the relay: an item's
 * entry is the first 16 bytes of the SHA-256 of its body, the same body twice is one item
 * with its first expiry, an item is at most 256 KiB and a slot holds at most 64 items and
 * 4 MiB, checked before the body as the relay does, so a full slot refuses even a body it
 * holds. A lifetime is cut to 60 seconds at least and the queue's cap at most, which is
 * at least two days. An expired item no longer counts, and a slot lists its items oldest first.
 * A queue request takes the ticket of an open connection that sent a frame within five
 * minutes, in a room or not, see [TestRelay.openTicket], or of a joined one.
 *
 * Unlike the relay, it has no relay-wide limits, quotas or request allowances, so a queue
 * request is never `storage_full`, `rate_limited` or `storage_unavailable`; it never
 * answers 405, and the joined tickets of [TestRelay.connector] need no activity.
 */
// The requests of the relay, and what the tests do to its items.
@Suppress("TooManyFunctions")
class TestRelayMailbox(
    /** The limits of the items, as the welcome names them. */
    private val limits: RelayMailboxLimits = RelayMailboxLimits(),
    /** The clock of the relay, in Unix seconds. */
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1_000L },
) : RelayMailbox, RelayMailboxQueue {
    /** An item of a queue slot: its [entry], its sealed [body] and when it [expiresAt], in Unix seconds. */
    class QueueItem(
        val entry: String,
        val body: ByteArray,
        val expiresAt: Long,
    )

    /** An item: its [tag], its sealed [body], when it [expiresAt], in Unix seconds, and the [etag] of its upload. */
    class Item(
        val tag: String,
        val body: ByteArray,
        val expiresAt: Long,
        val etag: String,
    )

    /** A request the relay served: its [method] and the [kind] of its item. */
    data class Request(
        val method: String,
        val kind: MailboxKind,
    )

    private val lock = Any()

    private val items = mutableMapOf<Pair<MailboxKind, String>, Item>()

    /** The uploads so far, under the lock: each one names its `ETag`. */
    private var uploads = 0L

    /** The tickets of direct room clients, whose activity this fake does not track. */
    internal val tickets: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    private data class Connection(val lastActive: Long, val joined: Boolean = false)

    /** The open connections and the two scopes of their tickets. */
    private val connections = ConcurrentHashMap<String, Connection>()

    /** The queue slots, by name; each holds its items oldest first. Under the lock. */
    private val slots = mutableMapOf<String, MutableList<QueueItem>>()

    /** The method of every admitted queue request, in order, including `LIST_MANY` and `DELETE_MANY`. */
    val queueRequests: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** The indices whose deletes fail in a batch, as when the relay cannot unlink some files. */
    @Volatile
    var deleteManyFailed: Set<Int> = emptySet()

    /** If set, lose the batch reply after applying this many items. */
    @Volatile
    var deleteManyFailureAfter: Int? = null

    /** Every request with a live ticket, in order. */
    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())

    /** The item id and the body of every PUT with a live ticket, in order. */
    val putBodies: MutableList<Pair<String, ByteArray>> = Collections.synchronizedList(mutableListOf())

    /** Set to refuse every PUT so, such as a full relay does. */
    @Volatile
    var putRefusal: RelayMailboxResult? = null

    /** The answers to the next state GETs, in order, in place of what the relay holds. */
    val stateGetAnswers: MutableList<RelayMailboxResult> = Collections.synchronizedList(mutableListOf())

    /**
     * Set to have another device write each blob item just before the next write-once PUT
     * of it does, with the same body, as a race of two uploaders does.
     */
    @Volatile
    var raceBlobPuts: Boolean = false

    /**
     * Set to send at most this many bytes of the body of a blob GET with a download, then
     * stall until the request is cancelled, as a slow link at the end of a background sync.
     */
    @Volatile
    var stallBlobGetsAfter: Int? = null

    /** The blob GETs that stalled so far, see [stallBlobGetsAfter]. */
    @Volatile
    var stalls: Int = 0
        private set

    /** The offset of each GET that resumed a download, as a `Range: bytes=N-` asks. */
    val resumes: MutableList<Long> = Collections.synchronizedList(mutableListOf())

    /** The write-once PUTs that found their item there already. */
    @Volatile
    var exists: Int = 0
        private set

    /** The items of the [kind] the relay holds, by item id. */
    fun items(kind: MailboxKind): Map<String, Item> = synchronized(lock) {
        items.filterKeys { it.first == kind }.mapKeys { it.key.second }
    }

    /** Drops every item, as a relay short of space does. */
    fun evictAll() {
        synchronized(lock) { items.clear() }
    }

    /** Drops every item of the [kind], as a relay short of space does. */
    fun evict(kind: MailboxKind) {
        synchronized(lock) { items.keys.removeAll { it.first == kind } }
    }

    /**
     * Replaces the body of the item [id] of the [kind] with [body], as a new upload: as a
     * device that deleted the item and wrote garbage under its id does.
     */
    fun replace(kind: MailboxKind, id: String, body: ByteArray) {
        synchronized(lock) {
            val item = checkNotNull(items[kind to id]) { "No item $id" }
            uploads += 1
            val etag = "\"${uploads.toString(16)}-${body.size.toString(16)}\""
            items[kind to id] = Item(item.tag, body.copyOf(), item.expiresAt, etag)
        }
    }

    /** The PUT requests of the [kind] so far. */
    fun puts(kind: MailboxKind): Int = count("PUT", kind)

    /** The requests of the [kind] with the [method] so far; the workers may send more meanwhile. */
    fun count(method: String, kind: MailboxKind): Int =
        requests.toList().count { it.method == method && it.kind == kind }

    override suspend fun put(
        ref: RelayMailboxRef,
        tag: String,
        ttlSeconds: Long,
        body: ByteArray,
        ifAbsent: Boolean,
    ): RelayMailboxResult = serve("PUT", ref) {
        putBodies += ref.item to body.copyOf()
        val max = if (ref.kind == MailboxKind.STATE) limits.stateBytes else limits.blobBytes
        val expiresAt = nowSeconds() + ttlSeconds.coerceIn(1L, limits.ttlSeconds)
        // Each upload names a new ETag.
        uploads += 1
        val upload = Item(tag, body.copyOf(), expiresAt, etag = "\"${uploads.toString(16)}-${body.size.toString(16)}\"")
        if (ifAbsent && raceBlobPuts && ref.kind == MailboxKind.BLOB) {
            items[ref.kind to ref.item] = upload
        }
        when {
            body.size > max -> RelayMailboxResult.TooLarge
            // Checked before the quota, as the relay does.
            ifAbsent && live(ref) != null -> {
                exists += 1
                RelayMailboxResult.Exists
            }

            else -> putRefusal ?: run {
                items[ref.kind to ref.item] = upload
                RelayMailboxResult.Done(expiresAt)
            }
        }
    }

    override suspend fun get(
        ref: RelayMailboxRef,
        ifNoneMatch: String?,
        maxBytes: Int,
        download: RelayMailboxDownload?,
    ): RelayMailboxResult {
        var served: Item? = null
        val result = serve("GET", ref) {
            val item = live(ref)
            val answer = if (ref.kind == MailboxKind.STATE) stateGetAnswers.removeFirstOrNull() else null
            when {
                answer != null -> answer
                item == null -> RelayMailboxResult.NotFound
                item.tag == ifNoneMatch -> RelayMailboxResult.NotModified
                item.body.size > maxBytes -> RelayMailboxResult.Failed(RelayMailboxError.BAD_RESPONSE)
                else -> RelayMailboxResult.Found(item.tag, item.expiresAt, item.body.copyOf())
                    .also { served = item }
            }
        }
        val item = served
        return if (item != null && download != null) send(ref, item, download) else result
    }

    /**
     * Sends the [item] into the [download], as the relay answers a GET with `Range` and
     * `If-Range`: the rest of the upload whose start it holds, else all of it.
     */
    private suspend fun send(
        ref: RelayMailboxRef,
        item: Item,
        download: RelayMailboxDownload,
    ): RelayMailboxResult {
        val length = item.body.size
        val resumed = download.isResumable && download.etag == item.etag
        if (resumed && download.size >= length) {
            // 416: the range is past the end of the item.
            download.reset()
            return RelayMailboxResult.Failed(RelayMailboxError.NETWORK)
        }
        if (resumed) {
            resumes += download.size
        } else {
            download.reset()
            download.etag = item.etag
            download.total = length.toLong()
        }
        val from = download.size.toInt()
        val stall = stallBlobGetsAfter?.takeIf { ref.kind == MailboxKind.BLOB }
        val end = stall?.let { minOf(length, from + it) } ?: length
        download.append(item.body.copyOfRange(from, end), end - from)
        if (end < length) {
            stalls += 1
            awaitCancellation()
        }
        return RelayMailboxResult.Found(item.tag, item.expiresAt, download.take())
    }

    override suspend fun head(ref: RelayMailboxRef): RelayMailboxResult = serve("HEAD", ref) {
        live(ref)
            ?.let { RelayMailboxResult.Found(it.tag, it.expiresAt, body = null) }
            ?: RelayMailboxResult.NotFound
    }

    override suspend fun delete(ref: RelayMailboxRef): RelayMailboxResult = serve("DELETE", ref) {
        if (live(ref) == null) {
            RelayMailboxResult.NotFound
        } else {
            items.remove(ref.kind to ref.item)
            RelayMailboxResult.Done()
        }
    }

    /** The live items of the slot [slot], oldest first. */
    fun queueItems(slot: String): List<QueueItem> = synchronized(lock) { liveSlot(slot).toList() }

    /** Opens a connection and activates its queue ticket. */
    internal fun open(ticket: String) {
        connections[ticket] = Connection(lastActive = nowSeconds())
    }

    /** Marks the open connection of [ticket] active now, as a frame it sends does. */
    internal fun touch(ticket: String) {
        connections.computeIfPresent(ticket) { _, connection -> connection.copy(lastActive = nowSeconds()) }
    }

    /** Enables or disables the ticket for the state and blob mailbox. */
    internal fun setJoined(ticket: String, joined: Boolean) {
        connections.computeIfPresent(ticket) { _, connection -> connection.copy(joined = joined) }
    }

    internal fun close(ticket: String) {
        connections.remove(ticket)
    }

    override suspend fun add(
        ref: RelayQueueRef,
        body: ByteArray,
        ttlSeconds: Long?,
    ): RelayQueueResult<RelayQueueAdded> = serveQueue("PUT", ref.ticket) {
        if (body.size > RelayMailboxQueueLimits.MAX_ITEM_BYTES) return@serveQueue RelayQueueResult.TooLarge()
        if (ttlSeconds != null && ttlSeconds < 0L) {
            return@serveQueue RelayQueueResult.Failed(RelayMailboxError.BAD_REQUEST)
        }
        val items = liveSlot(ref.slot)
        val entry = entryOf(body)
        val held = items.firstOrNull { it.entry == entry }
        when {
            // From the length alone, before the body, so even a body the slot holds.
            items.size + 1 > RelayMailboxQueueLimits.MAX_ITEMS ||
                items.sumOf { it.body.size } + body.size > RelayMailboxQueueLimits.MAX_SLOT_BYTES ->
                RelayQueueResult.SlotFull(retryAfterSeconds = SLOT_FULL_RETRY_SECONDS)

            held != null -> RelayQueueResult.Done(RelayQueueAdded(entry, held.expiresAt))
            else -> {
                val maxTtl = maxOf(limits.ttlSeconds, QUEUE_MIN_TTL_CAP_SECONDS)
                val ttl = (ttlSeconds ?: maxTtl).coerceIn(MIN_TTL_SECONDS, maxTtl)
                val item = QueueItem(entry, body.copyOf(), nowSeconds() + ttl)
                slots.getOrPut(ref.slot) { mutableListOf() } += item
                RelayQueueResult.Done(RelayQueueAdded(entry, item.expiresAt))
            }
        }
    }

    override suspend fun list(
        ref: RelayQueueRef,
    ): RelayQueueResult<List<RelayQueueEntry>> = serveQueue("LIST", ref.ticket) {
        RelayQueueResult.Done(listing(ref.slot))
    }

    override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
        val ticket = listBatchTicket(refs) ?: return RelayQueueResult.Done(emptyList())
        return serveQueue("LIST_MANY", ticket) {
            RelayQueueResult.Done(refs.map { listing(it.slot) })
        }
    }

    private fun listing(slot: String): List<RelayQueueEntry> =
        liveSlot(slot).map { RelayQueueEntry(it.entry, it.body.size.toLong(), it.expiresAt) }

    override suspend fun fetch(
        ref: RelayQueueRef,
        entry: String,
        maxBytes: Int,
    ): RelayQueueResult<RelayQueueItem> = serveQueue("GET", ref.ticket) {
        val item = liveSlot(ref.slot).firstOrNull { it.entry == entry }
        when {
            item == null -> RelayQueueResult.NotFound
            // As the client reads it.
            item.body.size > maxBytes -> RelayQueueResult.Failed(RelayMailboxError.BAD_RESPONSE)
            else -> RelayQueueResult.Done(RelayQueueItem(item.entry, item.body.copyOf(), item.expiresAt))
        }
    }

    override suspend fun delete(
        ref: RelayQueueRef,
        entry: String,
    ): RelayQueueResult<Unit> = serveQueue("DELETE", ref.ticket) {
        removeEntry(ref.slot, entry)
        RelayQueueResult.Done(Unit)
    }

    override suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
        val ticket = deleteBatchTicket(items) ?: return RelayQueueResult.Done(emptySet())
        return serveQueue("DELETE_MANY", ticket) {
            val prefix = deleteManyFailureAfter?.coerceIn(0, items.size)
            val failed = deleteManyFailed
            val attempted = prefix ?: items.size
            for (index in 0 until attempted) {
                val (ref, entry) = items[index]
                if (index !in failed) removeEntry(ref.slot, entry)
            }
            if (prefix != null) {
                RelayQueueResult.Failed(RelayMailboxError.NETWORK)
            } else {
                RelayQueueResult.Done(failed.filterTo(mutableSetOf()) { it in items.indices })
            }
        }
    }

    private fun removeEntry(slot: String, entry: String) {
        slots[slot]?.removeAll { it.entry == entry }
    }

    /** The items of the slot [slot] that did not expire, after it drops those that did; under the lock. */
    private fun liveSlot(slot: String): MutableList<QueueItem> {
        val items = slots[slot] ?: return mutableListOf()
        val now = nowSeconds()
        items.removeAll { now >= it.expiresAt }
        return items
    }

    private fun activeConnection(ticket: String): Connection? =
        connections[ticket]?.takeIf { nowSeconds() - it.lastActive <= TICKET_ACTIVE_SECONDS }

    private fun <T> serveQueue(
        method: String,
        ticket: String,
        block: () -> RelayQueueResult<T>,
    ): RelayQueueResult<T> {
        if (activeConnection(ticket) == null && ticket !in tickets) return RelayQueueResult.TicketRequired
        queueRequests += method
        return synchronized(lock) { block() }
    }

    /** Returns the item of [ref] unless it expired; under the lock. */
    private fun live(ref: RelayMailboxRef): Item? {
        val key = ref.kind to ref.item
        if (items[key]?.let { it.expiresAt < nowSeconds() } == true) items.remove(key)
        return items[key]
    }

    private fun serve(
        method: String,
        ref: RelayMailboxRef,
        block: () -> RelayMailboxResult,
    ): RelayMailboxResult {
        if (activeConnection(ref.ticket)?.joined != true && ref.ticket !in tickets) {
            return RelayMailboxResult.Failed(RelayMailboxError.TICKET_REQUIRED)
        }
        requests += Request(method, ref.kind)
        return synchronized(lock) { block() }
    }

    private companion object {
        /** The shortest lifetime the relay gives an item. */
        const val MIN_TTL_SECONDS = 60L

        /** The lowest maximum lifetime of a queue item. */
        const val QUEUE_MIN_TTL_CAP_SECONDS = 2L * 24L * 60L * 60L

        /** How long a ticket stays good after its connection's last frame. */
        const val TICKET_ACTIVE_SECONDS = 5L * 60L

        /** The `Retry-After` of a full slot. */
        const val SLOT_FULL_RETRY_SECONDS = 300L

        /** The entry of [body]: the first 16 bytes of its SHA-256, in lowercase hex. */
        fun entryOf(body: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(body).copyOf(16).toHexString()
    }
}
