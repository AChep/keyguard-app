package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.BlobIntake
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.BLOB_ASKS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.session.Session
import com.artemchep.keyguard.feature.nativeaccount.session.SessionOut
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobFetch
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobFetchReason
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// Blobs between the devices of a session, after its statements, entries and payloads.

/**
 * The bytes of the blob in one Blob data message (the app's choice): with its fields, the
 * message pads to 57,344 bytes, two frames.
 */
internal const val BLOB_DATA_BYTES: Int = 57_216

/** The bytes a device asks for in one Blob ask (the app's choice). */
internal const val BLOB_RANGE_BYTES: Long = 1024L * 1024L

/**
 * The asks of one fetch under way at once (the app's choice): the next range is asked before
 * the one before it ends, so that the giver is never idle in between.
 */
internal const val BLOB_RANGES_UNDER_WAY: Int = 2

/** How long an open waits, by default, without a byte of its blob arriving. */
const val NATIVE_BLOB_STALL_MILLIS: Long = 30_000L

/**
 * How long a fetch waits, by default, without a byte of its blob arriving, before it lets the
 * blob go for another session (the app's choice).
 */
const val NATIVE_FETCH_STALL_MILLIS: Long = 30_000L

/**
 * How many times the bound an open set for its blob ([NativeBlobFetches.demand]), a third of
 * the open's own, a fetch of the blob waits without a byte (the app's choice). A byte comes
 * only with a whole Blob data message, 57,344 bytes as padded: at 32 kbit/s that takes 14.3 s,
 * past the 10 s of the default open. Twice that bound waits it out; looked at every half of
 * the bound, a silent peer is still let go 5 to 10 s before the open gives up.
 */
internal const val BLOB_OPEN_STALL_TIMES: Long = 2

/**
 * The frames of blob answers, data and "none", that may wait for the stream (the app's
 * choice): a peer that brings more there, by asking and not reading, ends the session.
 */
internal const val BLOB_ANSWER_FRAMES_LIMIT: Long = 64

/** How long a peer is not asked for a blob again after it did not give it, at first and at most (the app's choice). */
internal val BLOB_BACK_OFF_FIRST: Duration = 1.minutes
internal val BLOB_BACK_OFF_LAST: Duration = 1.hours

/**
 * How far a fetch of a blob got.
 *
 * @property received the bytes of the blob that are here.
 * @property size the blob's size as stored.
 * @property held the blob is kept: its id checked.
 */
data class NativeBlobProgress(
    val received: Long,
    val size: Long,
    val held: Boolean,
)

/**
 * What the sessions of the vault share about blobs: those someone waits to open, how far each
 * fetch got, and when each peer may be asked for each blob again. Kept in memory, beside the
 * sessions: a reconnect keeps it, a restart forgets it.
 */
@Suppress("TooManyFunctions") // The demands, the back-offs, the free starts and the progress, each asked and told.
internal class NativeBlobFetches(private val clock: Clock) {
    /** Each waiter supplies its stall bound and whether the download counts toward intake. */
    data class Demand(
        val stallMillis: Long,
        val automatic: Boolean,
    )

    private val demands = MutableStateFlow<Map<Pair<String, Id>, List<Demand>>>(emptyMap())

    /** Changes each time someone starts or stops waiting to open a blob: a session looks at its fetch then. */
    val demandChanges: StateFlow<Map<Pair<String, Id>, List<Demand>>> get() = demands

    /**
     * The free start of each peer and blob: when it was used. A blob whose earlier part does not
     * check is fetched again from zero from a peer once; the free start comes back only once a
     * back-off of that peer for that blob, made after it was used, ended.
     */
    private val freeStarts = MutableStateFlow<Map<Triple<String, Id, Id>, Instant>>(emptyMap())

    private class BackOff(
        val until: Instant,
        val wait: Duration,
    )

    /** The peers that did not give a blob, by account, blob and peer: when each may be asked again. */
    private val backOffs = MutableStateFlow<Map<Triple<String, Id, Id>, BackOff>>(emptyMap())

    val progress = MutableStateFlow<Map<Pair<String, Id>, NativeBlobProgress>>(emptyMap())

    fun demanded(accountId: String): List<Id> = demands.value.keys.filter { it.first == accountId }.map { it.second }

    /**
     * The blobs the rule would fetch that the intake left for another day, or that no entry that
     * counts lists, to the day it said so: not fetched by the rule
     * again before the day changes, whichever way the clock moves. An open still fetches one.
     * Those of other days go as one is added.
     */
    private val leftForToday = MutableStateFlow<Map<Pair<String, Id>, Long>>(emptyMap())

    fun isLeftForToday(
        accountId: String,
        blob: Id,
    ): Boolean = leftForToday.value[accountId to blob] == intakeDay(clock.now())

    /** A rejected automatic pin can release its fetch slot immediately, even with no bytes received. */
    fun progressFor(automatic: Boolean) = if (automatic) {
        combine(progress, leftForToday) { bytes, _ -> bytes }
    } else {
        progress
    }

    // Only reserve touches these, under the vault database lock shared by all sessions.
    private var paidDay: Long? = null
    private val paid = mutableMapOf<Pair<String, Id>, Long>()

    /**
     * Reserve [size] before asking. [charge] commits the intake for the sampled day and
     * returns whether it actually debited a writer. Exempt fetches buy no retry credit.
     * Only the daily totals survive a restart.
     */
    fun reserve(
        accountId: String,
        blob: Id,
        size: Long,
        charge: (day: Long, paid: Long) -> Pair<BlobIntake, Boolean>,
    ): BlobIntake {
        val day = intakeDay(clock.now())
        if (paidDay != day) {
            paid.clear()
            paidDay = day
        }
        val key = accountId to blob
        val previous = paid[key] ?: 0L
        if (size <= previous) return BlobIntake.Fetch
        val (answer, debited) = charge(day, previous)
        if (answer != BlobIntake.Fetch) {
            leftForToday.update { all -> all.filterValues { it == day } + (key to day) }
        } else if (debited) {
            paid[key] = size
        }
        return answer
    }

    /**
     * Someone waits to open [blob]: while they do, a fetch of it lets a peer that gives no byte
     * go after [BLOB_OPEN_STALL_TIMES] times its stall bound. A new demand clears the back-offs of
     * the blob once: each open asks each peer that is up at least once, as the peer may have the
     * file now.
     */
    fun demand(
        accountId: String,
        blob: Id,
        demand: Demand,
    ) {
        forgetBackOffs(accountId, blob)
        demands.update { it + ((accountId to blob) to it[accountId to blob].orEmpty() + demand) }
    }

    /** Removes one waiter. */
    fun undemand(
        accountId: String,
        blob: Id,
        demand: Demand,
    ) = demands.update {
        val left = it[accountId to blob].orEmpty() - demand
        if (left.isNotEmpty()) it + ((accountId to blob) to left) else it - (accountId to blob)
    }

    /** Use one snapshot. A manual open takes priority over a simultaneous automatic pin. */
    fun reason(
        accountId: String,
        blob: Id,
    ): NativeBlobFetchReason {
        val waiting = demands.value[accountId to blob] ?: return NativeBlobFetchReason.Sync
        return if (waiting.any { !it.automatic }) NativeBlobFetchReason.Manual else NativeBlobFetchReason.OfflineRule
    }

    /** The shortest bound set for [blob] by those who wait to open it ([demand]); null where nobody does. */
    fun demandStall(
        accountId: String,
        blob: Id,
    ): Long? = demands.value[accountId to blob]?.minOfOrNull { it.stallMillis }

    /** The shortest [demandStall] of a blob of [accountId]; null where nobody waits to open one. */
    fun shortestDemandStall(accountId: String): Long? = demands.value
        .filterKeys { it.first == accountId }
        .values
        .flatten()
        .minOfOrNull { it.stallMillis }

    /**
     * Takes the free start of [peer] for [blob]: `true` where it has one, and then it is used;
     * `false` where it was used and no back-off of the two made after it ended since.
     */
    fun takeFreeStart(
        accountId: String,
        blob: Id,
        peer: Id,
    ): Boolean {
        val key = Triple(accountId, blob, peer)
        val now = clock.now()
        while (true) {
            val before = freeStarts.value
            val used = before[key]
            if (used != null) {
                val off = backOffs.value[key]
                val ended = off != null && off.until > used && now >= off.until
                if (!ended) return false
            }
            if (freeStarts.compareAndSet(before, before + (key to now))) return true
        }
    }

    /** `true` while [peer] is not to be asked for [blob]: see [backOff]. */
    fun isBackedOff(
        accountId: String,
        blob: Id,
        peer: Id,
    ): Boolean = backOffs.value[Triple(accountId, blob, peer)]?.let { clock.now() < it.until } == true

    /**
     * [peer] did not give [blob]: it answered "none", it stalled, or its bytes did not give the
     * blob's id. It is asked for it again after [BLOB_BACK_OFF_FIRST], and after twice as long
     * each time again, up to [BLOB_BACK_OFF_LAST]: it may get the file from a third device.
     */
    fun backOff(
        accountId: String,
        blob: Id,
        peer: Id,
    ) = backOffs.update { map ->
        val key = Triple(accountId, blob, peer)
        val wait = map[key]?.let { minOf(it.wait * 2, BLOB_BACK_OFF_LAST) } ?: BLOB_BACK_OFF_FIRST
        map + (key to BackOff(clock.now() + wait, wait))
    }

    /** No peer is waited on for [blob]. */
    private fun forgetBackOffs(
        accountId: String,
        blob: Id,
    ) = backOffs.update { map -> map.filterKeys { it.first != accountId || it.second != blob } }

    fun report(
        accountId: String,
        blob: Id,
        progress: NativeBlobProgress,
    ) = this.progress.update { it + ((accountId to blob) to progress) }

    /** Forgets how far the fetch of [blob] got, where nobody waits for it. */
    fun forget(
        accountId: String,
        blob: Id,
    ) {
        if ((accountId to blob) in demands.value) return
        progress.update { it - (accountId to blob) }
    }

    /** [blob] is kept: what was recorded of its fetch goes. */
    fun kept(
        accountId: String,
        blob: Id,
    ) {
        forgetBackOffs(accountId, blob)
        freeStarts.update { map -> map.filterKeys { it.first != accountId || it.second != blob } }
        forget(accountId, blob)
    }
}

/**
 * The blobs of one session: what the peer asks for and may be handed, and
 * what this device fetches from it. Driven by the session's driver alone, in its loop: it holds
 * no transaction while it reads or writes a file, and never a whole blob in memory.
 *
 * - **Handing.** An ask is answered with the blob's bytes only where the peer may be given a
 *   payload that lists it, the blob is held here and the range is inside it; else with "none".
 *   Consecutive ranges stay in order, one Blob data message each time the driver
 *   lets it ([handNext]). Each message is read outside the lock, and given to the stream under
 *   it only where the peer may still be handed the blob ([handable]): else the rest of its range
 *   is "none". A range that does not follow the last one is read from where it starts.
 * - **Fetching.** After statements, entries and payloads ([fetchNext] with `byRule` once the
 *   module's session is settled), or at once for a blob someone waits to open, it asks for one
 *   wanted blob at a time, [BLOB_RANGES_UNDER_WAY] ranges of [BLOB_RANGE_BYTES] at most under
 *   way, from where an earlier fetch stopped. Each piece is written as it comes; the blob is
 *   kept only once all of it came and its id checks. Bytes of an ask that is not the first
 *   under way end the session. Each ask, the first, the next range and a retry alike, goes only
 *   where the peer may be handed the blob by the state as it is when it is given ([asking]);
 *   else the fetch stops there and goes on with another peer, or waits.
 * - **A peer that does not give a blob** is not asked for it again for a while
 *   ([NativeBlobFetches.backOff]): after "none", after [stallMillis] with no byte ([checkStall];
 *   two thirds of the open's bound while someone waits to open it), and after bytes whose id does
 *   not check where all of them came from it. A blob whose id does not check where part of it
 *   came earlier is fetched again from zero from that peer once, and where the held payloads
 *   list it with several sizes each is tried before anyone is blamed.
 */
@Suppress("LongParameterList", "TooManyFunctions") // What one session's blobs need, and each of its inputs.
internal class NativeSessionBlobs(
    private val accountId: String,
    private val peer: Id,
    private val session: Session,
    private val store: NativeBlobStore,
    private val fetches: NativeBlobFetches,
    private val crypto: NativeAccountCrypto,
    private val observer: NativeSyncObserver,
    /**
     * Runs the block under the vault's lock with the blob's size as stored where it is held here
     * and the peer may be handed it, else null; gives the frames of what the block answers to
     * the stream there, under the lock, and returns the rest.
     */
    private val handable: suspend (Id, (Long?) -> List<SessionOut>) -> List<SessionOut>,
    /** Told when a fetch of this session stopped: another session may go on with it. */
    private val stopped: () -> Unit,
    /**
     * Of the blobs given, those this device may ask the peer for: those it would hand the peer,
     * so that no blob's id goes to a device that may not read its item.
     */
    private val mayAsk: suspend (List<Id>) -> Set<Id>,
    /** How long a fetch waits without a byte before it lets its blob go. */
    private val stallMillis: Long,
    /**
     * As [handable], for a range of that many bytes of the blob: in the same hold of the vault's
     * lock the block is also handed what counts the range against the peer's person's share of
     * ranges, `true` where it is handed, else the blob is not given.
     */
    private val rangeHandable: suspend (Id, Long, (Long?, () -> Boolean) -> List<SessionOut>) -> List<SessionOut>,
    /** Under the lock: whether a blob the rule would fetch, of that size, is fetched now, counted. */
    private val byRule: suspend (Id, Long) -> BlobIntake,
    /**
     * Runs the block, which makes the Blob asks of the blob, where the peer may be handed that
     * blob by the account's state as it is: in a shareable account under the
     * vault's lock, deciding and giving the frames it makes to the stream in that one hold, and
     * returning the rest. Null where it may not be: the block does not run, and nothing is asked.
     */
    private val asking: suspend (Id, () -> List<SessionOut>) -> List<SessionOut>?,
    /** What a fetch's wait for a byte is measured by ([checkStall]); a test drives it. */
    private val timeSource: TimeSource,
) {
    private class Handing(
        val transfer: PublicBytes,
        val blob: Id,
        var next: Long,
        val end: Long,
    )

    /** The file a hand-over reads, kept open from one range to the next. */
    private class Cursor(
        val blob: Id,
        var position: Long,
        val source: Source,
    )

    private class Range(
        val transfer: PublicBytes,
        val end: Long,
    )

    private class Fetching(
        val fetch: NativeBlobFetch,
        val reason: NativeBlobFetchReason,
        /** The sizes the held payloads list that were tried before, and whose bytes did not check. */
        val tried: Set<Long>,
        /** When the last byte came, or the fetch started. */
        var lastByte: TimeMark,
        val ranges: ArrayDeque<Range> = ArrayDeque(),
        var next: Long = fetch.received,
    )

    private val handing = ArrayDeque<Handing>()
    private var cursor: Cursor? = null

    private var fetching: Fetching? = null
    private var checkDemand = false

    /** The blobs this device could not write, in this session. */
    private val unwritable = HashSet<Id>()

    /** The blobs the rule wants, as last read; null once something may have changed it. */
    private var wanted: List<Id>? = null

    /** The session settled once: the blobs the rule keeps are fetched from now on. */
    private var byRuleStarted = false

    /** Nothing is handed or fetched now. */
    val isIdle: Boolean get() = handing.isEmpty() && fetching == null

    /** Some of a blob is still to be handed to the peer. */
    val hasHanding: Boolean get() = handing.isNotEmpty()

    /** What the device wants may have changed: it is read again before the next fetch. */
    fun wantsAgain() {
        checkDemand = true
        wanted = null
    }

    // ---------------------------------------------------------------- handing

    /**
     * The peer asks for a range of a blob: queued where it may be handed and its person's share of
     * ranges admits it, else "none".
     */
    suspend fun asked(out: SessionOut.BlobAsked): List<SessionOut> {
        val length = out.length.coerceAtMost(Long.MAX_VALUE.toULong()).toLong()
        // In one hold of the lock: whether the blob may be handed, and the range is of it, first,
        // so that a range answered with "none" is handed nothing and counts against nobody; then
        // the count; then the range is queued. Each piece is asked again ([handNext]).
        return rangeHandable(out.blob, length) { handable, count ->
            val size = handable?.toULong()
            val fits = size != null && out.length > 0uL && out.from <= size && out.length <= size - out.from
            if (fits && count()) {
                // Keep consecutive ranges together. A new run (including a restart inside
                // an abandoned range of this same file) goes ahead of the old requests.
                val range = Handing(out.transfer, out.blob, out.from.toLong(), (out.from + out.length).toLong())
                val previous = handing.indexOfFirst { it.blob == range.blob && it.end == range.next }
                handing.add(previous + 1, range)
                emptyList()
            } else {
                session.sendBlobNone(out.transfer)
            }
        }
    }

    /**
     * Hands the peer the next Blob data message of the first ask, read from its file outside
     * the lock, and given to the stream under it where the peer may still be handed the blob.
     */
    suspend fun handNext(): List<SessionOut> {
        val head = handing.firstOrNull() ?: return emptyList()
        val count = minOf(BLOB_DATA_BYTES.toLong(), head.end - head.next).toInt()
        val bytes = try {
            val source = sourceFor(head)
            source?.let { withContext(Dispatchers.IO) { it.readByteArray(count) } }
        } catch (_: IOException) {
            null
        }
        return handable(head.blob) { size ->
            if (bytes == null || size == null || head.end > size) {
                // The file went, does not read, or the peer may not have it any more: the rest
                // of this ask is "none", and its file is let go.
                handing.removeFirst()
                closeCursor()
                session.sendBlobNone(head.transfer)
            } else {
                val outs = session.sendBlob(head.transfer, head.next.toULong(), PublicBytes(bytes))
                head.next += count
                cursor?.let { it.position += count }
                if (head.next == head.end) {
                    handing.removeFirst()
                    session.blobSent(head.transfer)
                }
                outs
            }
        }
    }

    @Suppress("ReturnCount") // The file open already, not here, or opened now.
    private suspend fun sourceFor(head: Handing): Source? {
        val open = cursor
        if (open != null && open.blob == head.blob && open.position == head.next) return open.source
        closeCursor()
        // Opened where the range starts: nothing before it is read.
        val source = store.openStored(accountId, head.blob, head.next) ?: return null
        cursor = Cursor(head.blob, head.next, source)
        return source
    }

    private fun closeCursor() {
        cursor?.let { runCatching { it.source.close() } }
        cursor = null
    }

    // ---------------------------------------------------------------- fetching

    /** A transfer exempt from intake may continue only while a manual request is waiting. */
    private fun Fetching.hasWaiter(): Boolean {
        val current = fetches.reason(accountId, fetch.id)
        return current.hasWaiter && (reason.automatic || !current.automatic)
    }

    /** A new open may interrupt a background fetch. Only the last waiter can cancel an open. */
    private suspend fun mayStartFetch(): Boolean {
        val current = fetching ?: return true
        return when {
            current.hasWaiter() -> false

            current.reason.hasWaiter || (checkDemand && !store.stillAutomatic(current.fetch)) -> {
                // The last waiter left or the device lowered its limit. If another reason
                // still applies, restart through its own network and intake checks.
                pause(current)
                true
            }

            else -> checkDemand
        }
    }

    /**
     * Starts the next fetch, allowing an open to interrupt an automatic fetch:
     * one someone waits to open first, then one the rule keeps, once a call said [byRule]. A
     * blob the peer did not give a short while ago is not asked of it. None starts while the peer
     * keeps no room for another ask ([askMore]).
     */
    @Suppress("ReturnCount") // Under way already, a fetch started, or nothing to fetch.
    suspend fun fetchNext(byRule: Boolean): List<SessionOut> {
        if (byRule) byRuleStarted = true
        if (!mayStartFetch() || session.transport == null || session.closedWhy != null) return emptyList()
        // The peer keeps no more asks open: one waits until a reply frees one ([askMore]).
        if (session.blobAsksOpen >= BLOB_ASKS_LIMIT) return emptyList()
        val demanded = fetches.demanded(accountId)
        checkDemand = false
        val rule = if (byRuleStarted && fetching == null) {
            wanted ?: store.wantedByRule(accountId).also { wanted = it }
        } else {
            emptyList()
        }
        // A successful first choice should not check the daily limit and back-off
        // for every file still waiting. The rule list is a snapshot for this turn.
        val automatic = rule.asSequence().filterNot { fetches.isLeftForToday(accountId, it) }
        val candidates = (demanded.asSequence() + automatic)
            .distinct()
            .filter { it !in unwritable && !fetches.isBackedOff(accountId, it, peer) }
        return tryCandidates(candidates.iterator(), demanded)
    }

    /** Usually the first file starts. Only probe further in batches if it cannot. */
    private suspend fun tryCandidates(
        candidates: Iterator<Id>,
        demanded: Collection<Id>,
    ): List<SessionOut> {
        val denied = mutableSetOf<Id>()
        var limit = 1
        var started: List<SessionOut>? = null
        while (started == null && candidates.hasNext()) {
            val batch = candidates.asSequence().take(limit).toList()
            val askable = mayAsk(batch)
            batch.filterNotTo(denied, askable::contains)
            for (blob in batch.filter(askable::contains)) {
                started = start(blob, tried = emptySet(), requireDemand = blob in demanded)
                if (started != null) break
            }
            limit = BLOB_ASKS_LIMIT
        }
        if (denied.isNotEmpty()) wanted = wanted?.filterNot(denied::contains)
        return started.orEmpty()
    }

    /**
     * Starts fetching [blob] at a size the held payloads list that is not in [tried]: the asks,
     * where it started. Null where it did not: it is held now, no longer wanted, another session
     * fetches it (that one says when it stops), or no such size is left.
     */
    @Suppress("ReturnCount") // Started, nothing to start, or the blob kept without a byte asked.
    private suspend fun start(
        blob: Id,
        tried: Set<Long>,
        requireDemand: Boolean,
    ): List<SessionOut>? {
        // All of it may have come before: only its id is left to check, and where it does not
        // check its file goes and it starts again from zero.
        repeat(2) {
            val reason = fetches.reason(accountId, blob)
            if (requireDemand && !reason.hasWaiter) return null
            if (reason.automatic && fetches.isLeftForToday(accountId, blob)) return null
            val fetch = store.beginFetch(accountId, blob, tried, reason)
            if (fetch == null) {
                wanted = wanted?.minus(blob)
                return null
            }
            if (fetch.received < fetch.size) {
                // Only interrupt a background fetch after claiming the requested file. Another
                // session may already own it. Cleanup must own the new handle before we suspend.
                val previous = fetching
                val started = Fetching(fetch, reason, tried, timeSource.markNow())
                fetching = started
                if (previous != null) pause(previous)
                if (reason.automatic && byRule(blob, fetch.size) != BlobIntake.Fetch) {
                    wanted = wanted?.minus(blob)
                    pause(started)
                    return null
                }
                // Waiting for the local intake lock does not count as a stalled peer.
                started.lastByte = timeSource.markNow()
                fetches.report(accountId, blob, NativeBlobProgress(fetch.received, fetch.size, held = false))
                return askMore(started)
            }
            if (!finishAndNeedsRetry(fetch)) return null
        }
        return null
    }

    /**
     * Asks for the next ranges of [fetch], up to [BLOB_RANGES_UNDER_WAY] under way: the first
     * ask, the next range and a retry alike, each decided where it is given ([asking]). Where the
     * peer may no longer be handed the blob, nothing is asked: the fetch stops here, what came
     * stays, and another session, or a later state, goes on with it.
     *
     * Nor while [BLOB_ASKS_LIMIT] asks of this session are open ([Session.blobAsksOpen]), those
     * of fetches let go among them, whose bytes may still come: the peer keeps no more, and ends
     * the session at one more. Their last bytes, or a "none", free them.
     */
    private suspend fun askMore(fetch: Fetching): List<SessionOut> {
        val full = fetch.ranges.size >= BLOB_RANGES_UNDER_WAY || session.blobAsksOpen >= BLOB_ASKS_LIMIT
        if (full || fetch.next >= fetch.fetch.size) return emptyList()
        return if (fetch.reason.hasWaiter && !fetch.hasWaiter()) {
            notAsked(fetch)
        } else {
            askRanges(fetch)
        }
    }

    private suspend fun askRanges(fetch: Fetching): List<SessionOut> = asking(fetch.fetch.id) {
        val out = mutableListOf<SessionOut>()
        while (
            fetch.ranges.size < BLOB_RANGES_UNDER_WAY && fetch.next < fetch.fetch.size &&
            session.blobAsksOpen < BLOB_ASKS_LIMIT
        ) {
            val length = minOf(BLOB_RANGE_BYTES, fetch.fetch.size - fetch.next)
            val transfer = PublicBytes(crypto.randomBytes(TRANSFER_BYTES))
            out += session.askBlob(fetch.fetch.id, transfer, fetch.next.toULong(), length.toULong())
            fetch.ranges += Range(transfer, fetch.next + length)
            fetch.next += length
        }
        out
    } ?: notAsked(fetch)

    /**
     * The open was cancelled or the peer may no longer be handed the blob. The fetch stops,
     * what came stays, and the sessions look again at what they fetch. Bytes of a range asked
     * before still come, and are dropped as a fetch's given up.
     */
    private suspend fun notAsked(current: Fetching): List<SessionOut> {
        pause(current)
        return emptyList()
    }

    /**
     * A piece of a range this device asked for: the module checked that it is of an ask of
     * this session, at the next offset of its range and inside it. Here it must also be of the
     * first range under way, at the end of what came.
     */
    @Suppress("ReturnCount") // A piece of a fetch given up, one out of order, one that ends a range, or the blob.
    suspend fun piece(out: SessionOut.BlobPiece): List<SessionOut> {
        val current = fetching ?: return emptyList()
        val head = current.ranges.firstOrNull()
        if (head == null || head.transfer != out.transfer) {
            // Bytes of an ask of a fetch given up earlier are dropped; bytes of the second
            // range before the first ended are a range that was not the one asked.
            if (current.ranges.none { it.transfer == out.transfer }) return emptyList()
            return misbehaved(current)
        }
        val fetch = current.fetch
        if (out.from.toLong() != fetch.received) return misbehaved(current)
        val written = try {
            withContext(Dispatchers.IO) { fetch.write(out.bytes.toByteArray()) }
            true
        } catch (_: IOException) {
            false
        }
        if (!written) {
            // The device cannot write it: given up for this session; what came stays.
            unwritable += fetch.id
            pause(current)
            return emptyList()
        }
        current.lastByte = timeSource.markNow()
        fetches.report(accountId, fetch.id, NativeBlobProgress(fetch.received, fetch.size, held = false))
        observer.blobPiece(accountId, peer, fetch.id, fetch.received, fetch.size)
        if (fetch.received == head.end) current.ranges.removeFirst()
        if (fetch.received < fetch.size) return askMore(current)
        fetching = null
        if (finishAndNeedsRetry(fetch)) startAgain(current)?.let { return it }
        return fetchNext(byRule = false)
    }

    /**
     * The blob of [current] came whole and its id does not check: its file went. Where part of
     * it came earlier, maybe from another peer, it is fetched again from zero from this peer
     * once, and nobody is blamed ([NativeBlobFetches.takeFreeStart]); where that start was used,
     * this peer is backed off as for a wrong id. Else another size a held payload lists is tried
     * first, and where none is left this peer is not asked for it for a while. The asks, where it
     * started again.
     */
    private suspend fun startAgain(current: Fetching): List<SessionOut>? {
        val fetch = current.fetch
        if (fetch.resumedFrom > 0 && fetches.takeFreeStart(accountId, fetch.id, peer)) {
            return start(fetch.id, current.tried, current.reason.hasWaiter)
        }
        val other = if (fetch.resumedFrom > 0) {
            null
        } else {
            start(fetch.id, current.tried + fetch.size, current.reason.hasWaiter)
        }
        if (other == null && fetch.id !in unwritable) fetches.backOff(accountId, fetch.id, peer)
        return other
    }

    /**
     * The peer does not give the blob of [out]: what came stays, and the next is asked for.
     * Where the held payloads list another size of it, that is asked for first.
     */
    @Suppress("ReturnCount") // No fetch, another fetch's ask, or this one.
    suspend fun unavailable(out: SessionOut.BlobUnavailable): List<SessionOut> {
        val current = fetching ?: return emptyList()
        if (current.ranges.none { it.transfer == out.transfer }) return emptyList()
        pause(current)
        val blob = current.fetch.id
        if (blob !in unwritable) {
            start(blob, current.tried + current.fetch.size, current.reason.hasWaiter)?.let { return it }
            if (blob !in unwritable) fetches.backOff(accountId, blob, peer)
        }
        return fetchNext(byRule = false)
    }

    /**
     * Lets the fetch under way go where no byte of it came for [stallMillis]: what came stays,
     * the peer is not asked for that blob for a while, and the other sessions may go on with it.
     */
    suspend fun checkStall(): List<SessionOut> {
        val current = fetching
            ?.takeIf { it.lastByte.elapsedNow().inWholeMilliseconds >= stallOf(it.fetch.id) }
            ?: return emptyList()
        fetches.backOff(accountId, current.fetch.id, peer)
        pause(current)
        return fetchNext(byRule = false)
    }

    /**
     * How long a fetch of [blob] waits without a byte: while someone waits to open it,
     * [BLOB_OPEN_STALL_TIMES] times the bound their open set for it. That waits out one Blob
     * data message on a slow link, and lets a second peer be asked inside the open's bound.
     */
    private fun stallOf(blob: Id): Long =
        fetches.demandStall(accountId, blob)?.let { minOf(it * BLOB_OPEN_STALL_TIMES, stallMillis) } ?: stallMillis

    /** Closing a buffered sink may fail even after a failed write. The store releases its claim either way. */
    private suspend fun pause(current: Fetching) {
        if (fetching === current) fetching = null
        try {
            store.pauseFetch(current.fetch)
        } catch (_: IOException) {
            unwritable += current.fetch.id
        } finally {
            stopped()
        }
    }

    /** Only retry other sizes for a completed fetch. A local I/O failure says nothing about the peer. */
    private suspend fun finishAndNeedsRetry(fetch: NativeBlobFetch): Boolean = try {
        val kept = store.finishFetch(fetch)
        wanted = wanted?.minus(fetch.id)
        fetches.report(
            accountId,
            fetch.id,
            NativeBlobProgress(if (kept) fetch.size else 0L, fetch.size, held = kept),
        )
        if (kept) fetches.kept(accountId, fetch.id)
        !kept
    } catch (_: IOException) {
        unwritable += fetch.id
        false
    } finally {
        stopped()
    }

    /** The peer handed bytes out of order: nothing more of it is taken, and the session ends. */
    private suspend fun misbehaved(current: Fetching): List<SessionOut> {
        pause(current)
        return listOf(SessionOut.Close(CloseWhy.Unasked))
    }

    /** The session ended: a fetch under way stops where it is, and every file is closed. */
    suspend fun close() = withContext(NonCancellable) {
        handing.clear()
        closeCursor()
        fetching?.let { pause(it) }
    }

    private companion object {
        /** A transfer's id: 16 random bytes. */
        const val TRANSFER_BYTES = 16
    }
}

/**
 * Opens what an attachment of a native account needs where its blob is not on the device
 * (a larger file is fetched on demand): it asks the sessions that are up,
 * holds the account's link meanwhile so that one comes up, and waits while bytes come.
 * While queued, progress on earlier opens also counts toward the [stallMillis] bound.
 */
class NativeBlobOnDemand(
    private val sessions: NativeSessions,
    private val links: NativeLinks? = null,
    private val stallMillis: Long = NATIVE_BLOB_STALL_MILLIS,
) {
    /**
     * Fetches the blob [blob] of [accountId] where it is not here, telling [onProgress] the bytes
     * that came and the blob's size. Returns `true` once it is held, its id checked; `false`
     * where no peer handed it in time, or no payload the device holds lists it.
     */
    suspend fun fetch(
        accountId: String,
        blob: Id,
        automatic: Boolean = false,
        onProgress: (received: Long, size: Long) -> Unit = { _, _ -> },
    ): Boolean = coroutineScope {
        val holding = links?.let { links -> launch { links.hold(accountId) } }
        try {
            sessions.fetchOnDemand(accountId, blob, stallMillis, automatic, onProgress)
        } finally {
            holding?.cancel()
        }
    }
}
