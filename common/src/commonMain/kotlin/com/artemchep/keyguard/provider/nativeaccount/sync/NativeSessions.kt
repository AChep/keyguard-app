package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.closeQuietly
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.FRAME_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionTypes
import com.artemchep.keyguard.feature.nativeaccount.codec.TRANSPORT_VERSIONS
import com.artemchep.keyguard.feature.nativeaccount.give.BlobIntake
import com.artemchep.keyguard.feature.nativeaccount.give.Intake
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeCharge
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.give.PeerView
import com.artemchep.keyguard.feature.nativeaccount.give.answersAgainst
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.ASKS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.session.ASK_GRACE_MILLIS
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.session.Session
import com.artemchep.keyguard.feature.nativeaccount.session.SessionOut
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobWant
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The planned rows a slice of a hand-over holds at most (the app's choice): what making it
 * holds the lock for on the giver, and taking its bundle on the receiver, grows with it.
 */
const val NATIVE_SLICE_ROWS: Int = 128

// Padded message buckets. After the single-frame start, target cumulative
// costs of 108, 164 and 228 KiB for 30, 45 and 60 s visits at 32 kbit/s.
private val OPENING_BYTES = listOf(28, 80, 56, 64).map { it * 1024 }

/** Give a peer one chance to supply its new tip before sending old history back. */
private const val PEER_REPAIR_GRACE_MILLIS = 250L

// Allow for peers still sending a 16 KiB edit after a roughly 256 byte opening.
// Use the opening only as a pacing hint. A silent peer still gets ordinary repair.
private const val CHAIN_REPAIR_OPENINGS = 64L
private const val CHAIN_REPAIR_LIMIT_MILLIS = 12_000L

private fun SessionMessage.carriesAccountData(): Boolean {
    if (this !is SessionMessage.BundlePart) return false
    return bundle.entries.isNotEmpty() || bundle.payloads.isNotEmpty() || bundle.statements.isNotEmpty()
}

/** A slice or a Blob data message starts only while fewer than this many frames wait for the stream. */
internal const val WRITER_MARK_FRAMES: Long = 8

/** Finish writing the current file message before queuing another. An open may switch files. */
internal const val BLOB_WRITER_MARK_FRAMES: Long = 1

/**
 * The reader of a session stops reading its stream while this many frames wait for the driver,
 * and goes on below it (the app's choice): what a peer sends faster than the driver judges it
 * waits in the stream, not in memory.
 */
internal const val READER_MARK_FRAMES: Long = 256

/**
 * The headers the rows of one slice bring at most (the app's choice): a slice takes no more
 * rows once its rows bring this many, so that what one slice reads under the lock is bounded.
 */
const val NATIVE_SLICE_HEADERS: Int = 256

/** The asks of the peer one slice tries at most (the app's choice): the rest wait for the next. */
const val NATIVE_SLICE_ASKS: Int = 256

/**
 * The asks of the peer a session keeps that a slice tried and could not answer (the app's
 * choice), those that wait for a planned row among them: the oldest go. After each change of the
 * account's state each is tried once more, at most [NATIVE_SLICE_ASKS] in a slice; with no
 * change, they ask for no slice.
 */
const val NATIVE_KEPT_ASKS: Int = 1_024

/**
 * Sessions with a peer that end with asks left out for want of room (the app's choice) go
 * through a stable backlog once in this interval. New asks can extend the sweep.
 */
const val NATIVE_ASK_SWEEP_MILLIS: Long = 60 * 60 * 1000L

/**
 * The ids a session records of what went to its peer and came from it (`give.PeerHas`), and of
 * the asks it ever sent, at most (the app's choice): past it the session ends
 * ([NativeSessionEnd.Spent]), and a new one starts from the ends. An honest account larger than
 * this reaches it in its first sync.
 */
const val NATIVE_SESSION_IDS_LIMIT: Int = 262_144

/** Told after something of an account changed: a save, a `purge`, an arrival, a removal. */
fun interface NativeAccountChanged {
    /**
     * Something of [accountId] changed: each of its sessions shows its peer what the device
     * holds now. A lost call loses nothing: a session compares ends again when it next runs.
     */
    fun changed(accountId: String)

    companion object {
        /** Tells nobody. */
        val None = NativeAccountChanged { }
    }
}

/**
 * The sessions of the peers of an account, see [NativeSessions.peerSessions].
 *
 * @property running the peers a session runs with.
 * @property endedAt when the last session that met each peer ended; only those that ended since
 * the app started.
 */
data class NativePeerSessions(
    val running: Set<Id>,
    val endedAt: Map<Id, Instant>,
)

/** How a session ended. */
sealed interface NativeSessionEnd {
    /** The module's session closed, for [why]; [CloseWhy.Removed] also where a removal closed it. */
    data class Closed(val why: CloseWhy) : NativeSessionEnd

    /** The stream ended, or failed to take a write. */
    data object StreamEnded : NativeSessionEnd

    /** A newer stream to the same peer replaced it. */
    data object Replaced : NativeSessionEnd

    /** The account is gone, or another build made it. */
    data object NoAccount : NativeSessionEnd

    /**
     * The session recorded as many ids of its peer as it may ([NATIVE_SESSION_IDS_LIMIT]), or
     * settled with no room for more asks of its own and more left to ask, and ended, with a Bye
     * of [CloseWhy.Limit]: nobody is to blame, and a new session starts from the ends as after
     * a stream that ended.
     */
    data object Spent : NativeSessionEnd

    /**
     * A statement of a shareable account was taken while frames this session had given its
     * writer were not written yet: they are dropped, since what was
     * made before the statement may no longer be the peer's. Nobody is to blame, and the link
     * opens a session with the peer again at once, made from the state as it is.
     */
    data object Restated : NativeSessionEnd

    /**
     * This device may keep no room with the peer any more (`give.roomCandidates`), while the
     * peer is still active by its state: another reader's device came between the two in a
     * collection's ring, or a grant they shared was revoked. Not a removal: the link does not
     * dial the peer while it is not kept, and does once it is again. A peer past the limit of
     * rooms is still kept: the link gives it a room in turn.
     */
    data object NotKept : NativeSessionEnd

    /**
     * The peer's own share is used up today by what it sent that this device refused: the
     * session ends, and the peer is neither dialled nor served again before the day changes
     * (remembered while the app runs). What the device held already, and a copy, count for
     * nobody and end nothing.
     */
    data object SenderSpent : NativeSessionEnd
}

/**
 * What the transaction that stored a statement says of this device. [me] is its own
 * `deviceAdd` if enrolled. Both session writers and mailbox writers must stop pending
 * sends if peer access could have changed or the build is now [belowMinimum].
 */
internal class NativeStatementTaken(
    val me: Id?,
    accountType: AccountType,
    val belowMinimum: Boolean = false,
    raised: Boolean = false,
) {
    val invalidatesPendingSends = accountType.requiresSendRevalidation || belowMinimum || raised
}

/**
 * Told inside the transaction that took a removal, before it returns: the peers [accountId]
 * may still keep a room with (`give.roomCandidates`), and the devices active by its state now;
 * a room is kept with at most 16 of them at once, by turns. A link drops the room of every peer
 * not kept then.
 */
fun interface NativeKeptPeersListener {
    /** Vault deletion is separate from a peer removal. Mailbox writes do not participate. */
    fun accountRemoved(accountId: String): Job? = null

    /**
     * Returns the job it cancelled because of the removal, which may still write to a removed
     * peer: whoever took the removal waits for it to be over before it returns; null where none.
     * It must not suspend, nor wait for anything.
     */
    fun kept(
        accountId: String,
        kept: Set<Id>,
        active: Set<Id>,
    ): Job?

    /**
     * [kept], told the people active by the account's state now too: what the sessions call. A
     * listener that is told of a person, not of a device, reads [people]; by default it is [kept].
     */
    fun keptWithPeople(
        accountId: String,
        kept: Set<Id>,
        active: Set<Id>,
        people: Set<Id>,
    ): Job? = kept(accountId, kept, active)

    /**
     * Told inside the transaction that stored a statement of the shareable account [accountId],
     * after [keptWithPeople]: what was made before it may no longer be its receiver's, whoever
     * that is. Returns the job it cancelled for that, which may still write; null where none. It
     * must not suspend, nor wait for anything.
     */
    fun statementTaken(accountId: String): Job? = null

    /**
     * Told inside the transaction that stored a statement of [accountId], where this build is
     * below the account's minimum version by the state then: it neither
     * writes nor serves, so a writer under way that carries what the account holds is cancelled.
     * Returns that job, for whoever took the statement to wait for; null where none. It must not
     * suspend, nor wait for anything.
     */
    fun belowMinimum(accountId: String): Job? = null
}

/**
 * What lets a transaction take a statement: given only by [NativeSessions.takingRemovals], which
 * waits, once the transaction returned, for every writer that
 * [statementsTaken] cancelled. So no frame reaches a removed peer's stream once the operation
 * that took the removal returned; and in a shareable account, nothing made before a statement
 * reaches any stream once the operation that took the statement returned.
 *
 * That is where the rule ends: at the stream, and at the relay's request. What the transport
 * had accepted before still goes out: on the relay up to 32 frames that wait in the
 * connection's queue, over WebRTC what the channel's buffer holds, and an add to a queue slot
 * whose bytes were handed on. Each was given while the state allowed it.
 */
class NativeRemovals internal constructor(private val sessions: NativeSessions) {
    /** The writers cancelled so far: of sessions, and of what listens ([NativeKeptPeersListener]). */
    private val cancelled = MutableStateFlow<List<Job>>(emptyList())

    /**
     * Records [job] as one to wait for, the moment it is cancelled: a listener that throws after
     * it, or anything else that ends the transaction, leaves no cancelled writer unwaited for.
     */
    private fun cancelling(job: Job) {
        // Several callbacks can report one writer. Each overlapping removal still waits for it.
        cancelled.update { jobs -> if (jobs.any { it === job }) jobs else jobs + job }
    }

    /**
     * Inside the transaction that stored a statement of [store]'s account, at [now]: the sessions
     * as the state now says. A session whose peer is not an active
     * device by it, or where this device is not one, is closed as removed, and its writer
     * cancelled. In a shareable account every session that has given its writer frames not
     * written yet is closed too, with its writer cancelled ([NativeSessionEnd.Restated]), and
     * every add to the relay's queue under way for the account is cancelled, whoever it is for
     * ([NativeKeptPeersListener.statementTaken]). A session with an active peer this device keeps
     * no room with ends as [NativeSessionEnd.NotKept], its writer cancelled, in any account. It
     * does not suspend; the caller got this from [NativeSessions.takingRemovals], which waits for
     * each writer after the transaction.
     */
    internal fun statementsTaken(
        database: Database,
        store: NativeAccountStore,
        now: Instant,
        before: ULong? = null,
    ) {
        val minimum = store.minimumVersion()
        val raised = before != null && minimum > before
        if (raised) {
            // The hook keeps the id, not the store, until the outermost taking transaction commits.
            val accountId = store.accountId
            database.transaction {
                // A nested hook runs only after the outermost taking transaction commits.
                afterCommit { sessions.minimumRaised(accountId, minimum) }
            }
        }
        val taken = NativeStatementTaken(
            raised = raised,
            me = store.device,
            accountType = store.account.type,
            belowMinimum = store.isBelowMinimum(),
        )
        sessions.closeRemoved(
            accountId = store.accountId,
            kept = keptPeers(database, store, now),
            active = activeDevices(store),
            people = activePeople(store),
            taken = taken,
            cancelling = ::cancelling,
        )
    }

    /** Suspends until every writer [statementsTaken] cancelled is over. */
    internal suspend fun awaitCancelled() {
        cancelled.value.forEach { it.join() }
    }
}

/** What a test watches of the sessions. Nothing by default. */
interface NativeSyncObserver {
    /** An arrival of [accountId] was committed. */
    suspend fun arrived(accountId: String) = Unit

    /** A bundle from [peer] was read, before it is judged. */
    suspend fun bundleRead(
        accountId: String,
        peer: Id,
        bundle: NativeReadBundle,
    ) = Unit

    /** A new [plan] for [peer], reported after its first slice leaves the lock. */
    suspend fun planned(
        accountId: String,
        peer: Id,
        plan: NativeHandOverPlan,
    ) = Unit

    /** The driver is about to acquire the lock to make and queue a slice for [peer]. */
    suspend fun beforeSend(
        accountId: String,
        peer: Id,
    ) = Unit

    /**
     * The turn of the next slice of a hand-over to [peer] came, and the driver takes it once
     * this returns: until then it handles nothing, and the writer goes on.
     */
    suspend fun beforeSliceTurn(
        accountId: String,
        peer: Id,
    ) = Unit

    /** A full session is about to check its sweep under the account lock. */
    suspend fun beforeRotation(
        accountId: String,
        peer: Id,
    ) = Unit

    /**
     * The driver of the session with [peer] handles a change of the account's state: it makes
     * its view once this returns. Changes posted until it does are handled by that one view.
     */
    suspend fun beforeStateChanged(
        accountId: String,
        peer: Id,
    ) = Unit

    /**
     * Under the lock, [message] of a session with [peer] was given to its stream's writer while
     * the account's state is [current]; the session made it from the state [madeFrom]. Told of
     * what a driver gives the writer as it is told a view, checks a frame made before, or gives a
     * slice or a Blob ask. It must not suspend, nor wait for anything.
     */
    fun given(
        accountId: String,
        peer: Id,
        message: SessionMessage,
        madeFrom: Long,
        current: Long,
    ) = Unit

    /** A piece of [blob] from [peer] was written: [received] of its [size] bytes are here. */
    suspend fun blobPiece(
        accountId: String,
        peer: Id,
        blob: Id,
        received: Long,
        size: Long,
    ) = Unit

    companion object {
        val None = object : NativeSyncObserver {}
    }
}

/**
 * The running sessions of the vault's native accounts, and the driver of each.
 *
 * [run] drives the module's `session.Session` over one [ByteStream] that is already a Noise
 * stream to a known device of the account: it reads messages, feeds the state machine its
 * frames, and does what it says: sends frames, has a bundle judged by [NativeArrivals] under
 * the lock, makes a hand-over by [NativeHanding] under the lock and gives it to the stream only
 * while the state's number it was made from is still the account's, hands and fetches blobs by
 * [NativeSessionBlobs] where it has a [blobs] store (else it answers every blob ask with "none"
 * and asks for none), and ticks it with the time. It holds no transaction while it waits for
 * its peer, nor while it reads or writes a blob's file.
 *
 * - **One session for a peer.** A newer stream to the same device replaces a running session.
 * - **"The state changed"** ([changed]) reaches every session of the account: each shows its
 *   peer what the device holds now.
 * - **A removal acts at once.** The transaction that takes a removal closes, before it returns,
 *   the sessions with every device this device may no longer keep a room with
 *   (`give.roomCandidates`), and cancels their writers: nothing more is given to their streams,
 *   also of what was made before. It runs inside [takingRemovals], which returns only once each writer it cancelled
 *   is over, so that no frame reaches such a stream after the operation returned.
 * - **A blob's bytes give way.** The driver gives the stream one Blob data message at a time,
 *   and only while fewer than [WRITER_MARK_FRAMES] frames wait to be written; each is a
 *   turn of its loop, after the events that came before it. So statements, entries and a
 *   hand-over made meanwhile wait behind a few frames of a blob, never behind the blob. A peer
 *   that asks and does not read, so that more than [BLOB_ANSWER_FRAMES_LIMIT] frames of blob
 *   answers wait for the stream, ends the session.
 * - **A fetch that gets no byte** for [fetchStallMillis] lets its blob go for another session.
 * - **Settled** ([awaitSettled]) also waits for the blobs a session hands or fetches.
 * - **A hand-over goes in slices** of at most [NATIVE_SLICE_ROWS] planned rows: planned under the lock,
 *   then each slice made and queued in one lock hold while the plan is current. The next
 *   slice is made only once fewer than
 *   [WRITER_MARK_FRAMES] frames wait for the stream. A plan of another state is made again. While
 *   a plan has slices left, only a changed repair comparison also replaces it. Other asks are
 *   answered in the next slices, at most [NATIVE_SLICE_ASKS] in each, and once the plan is done
 *   one more is made for the peer's last ends. A slice brings at most [NATIVE_SLICE_HEADERS]
 *   headers with its rows. What the session saw go to the peer, or come from it, is recorded
 *   fact by fact (`give.PeerHas`) once its frames are given to the stream, or when it is read
 *   from the peer's bundle; past [idsLimit] ids, with the asks it ever sent, the session ends
 *   ([NativeSessionEnd.Spent]).
 * - **What a slice gave is left in the mailbox no more** once the stream wrote it: its rows of
 *   `nativeOutbox` go, under the lock, once every frame given so far was written. A session that
 *   ends before keeps them, and a plan made meanwhile drops none of them.
 * - **An ask of the peer that could not be answered is kept,** at most [keptLimit], the oldest
 *   going, and tried once more after each change of the account's state, in as many slices as
 *   that takes; more than [asksLimit] asks that wait to be tried end the session. An ask a
 *   planned row of a later slice answers waits for that row with the plan, once however often it
 *   comes, and counts with those: once the row went it is answered, and where the plan is
 *   dropped or made again it is tried again, among the kept where it was a kept ask. A kept ask
 *   that waits for a row stays among the kept: where it goes as the oldest, it waits no more.
 * - **Its own asks go a page at a time** (`give.planHandOver`): the next plan's from after the
 *   last one sent the peer, while the app runs; the first after a start from a random place. A
 *   session that settles with no room for more asks and more left to ask ends
 *   ([NativeSessionEnd.Spent]) so that the next asks for the rest. The sweep compares
 *   asks sent with the current backlog. A growing backlog can add rotations before
 *   [NATIVE_ASK_SWEEP_MILLIS] elapses.
 * - **The reader gives way.** It stops reading the stream while [READER_MARK_FRAMES] frames wait
 *   for the driver.
 * - **Settled** waits for each change posted to be handled, and, for [askGraceMillis] after it
 *   was sent, for the answer to an ask of this device's that is still open.
 */
@Suppress("LongParameterList", "TooManyFunctions") // What the sessions are made of, and each thing they are told.
class NativeSessions(
    private val db: VaultDatabaseManager,
    private val crypto: NativeAccountCrypto,
    private val clock: Clock,
    private val tickMillis: Long = TICK_MILLIS,
    private val observer: NativeSyncObserver = NativeSyncObserver.None,
    private val blobs: NativeBlobStore? = null,
    private val fetchStallMillis: Long = NATIVE_FETCH_STALL_MILLIS,
    /** A fixed row limit for tests that exercise a specific (including multipart) hand-over. */
    sliceRows: Int? = null,
    private val askGraceMillis: Long = ASK_GRACE_MILLIS,
    private val idsLimit: Int = NATIVE_SESSION_IDS_LIMIT,
    /** The asks of the peer a session keeps that wait to be tried or for a planned row, at most; a test lowers it. */
    private val asksLimit: Int = ASKS_LIMIT,
    /** The asks of the peer a session keeps that a slice could not answer, at most; a test lowers it. */
    private val keptLimit: Int = NATIVE_KEPT_ASKS,
    /** Where a session's first page of asks starts after a start of the app ([NativeHanding.plan]); a test fixes it. */
    private val random: Random = Random.Default,
    /** What each person may make this device take in, and ask of it, in a day. */
    private val intakeLimits: IntakeLimits = IntakeLimits(),
    /**
     * The transport versions a session's Hello lists: the build's own. Of
     * them, the module speaks only those it implements; a test lists others to play another build.
     */
    private val transports: List<ULong> = TRANSPORT_VERSIONS,
    /**
     * The format versions a session's Hello lists as read: the build's own;
     * a peer is handed no object in a format it does not list. A test lists others to play
     * another build.
     */
    private val formats: List<ULong> = AccountFormats.Current.readable,
    /** Monotonic time for the session and its file transfers. Tests can drive both with the stream. */
    private val timeSource: TimeSource = TimeSource.Monotonic,
    /**
     * The vault's statement snapshots, which the stores the sessions read the statements with
     * share ([NativeHanding.storeOf]); null where each store loads them.
     */
    internal val snapshots: NativeStatementSnapshots? = null,
) : NativeAccountChanged {
    companion object {
        private const val TAG = "NativeSession"

        /** How often a session is ticked with the time. */
        const val TICK_MILLIS = 30_000L

        /** How long the frames already given to a session that closed get to reach its stream. */
        private const val FLUSH_MILLIS = 5_000L

        /** The part of the open's bound it sets for a fetch of its blob ([NativeBlobFetches.demand]). */
        private const val OPEN_STALL_PARTS = 3L
    }

    private val rowLimit = sliceRows ?: NATIVE_SLICE_ROWS
    private val openingTargets = if (sliceRows == null) OPENING_BYTES else emptyList()
    private val primitives = Primitives(crypto)

    /** The time a session's machine is handed: it runs on, whatever the clock of the wall does. */
    private val startedAt = timeSource.markNow()

    val arrivals = NativeArrivals(primitives, limits = intakeLimits, snapshots = snapshots)

    /**
     * Outbound statement asks share one wait per peer and id across sessions and the mailbox.
     */
    val statementAsks = NativeStatementAsks()

    /**
     * Answer the mailbox's distinct [statements] in order, inside the transaction that queues
     * their rows. A waiting row already covers the ask. Each new row spends the asker's share
     * where one applies, even when a previous answer went today.
     */
    internal fun answerStatements(
        database: Database,
        store: NativeAccountStore,
        asker: Id,
        statements: List<Id>,
        waiting: Set<Id>,
        now: Instant,
    ): List<Id> {
        val asked = statements.filterNot { it in waiting }
        if (asked.isEmpty() || !store.account.type.countsIntake) return asked
        return counted(database, store, asker, asked, intakeDay(now))
    }

    /**
     * Of [asked], in their order, those [asker]'s person's answers of [day] hold, counted and
     * written to `nativeIntake`, inside the caller's transaction ([answerStatements]): none where
     * its share is used up already, and no statement's bytes read then.
     */
    private fun counted(
        database: Database,
        store: NativeAccountStore,
        asker: Id,
        asked: List<Id>,
        day: Long,
    ): List<Id> {
        val table = NativeIntakeStore(database, store.accountId)
        val intake = Intake(store, asker, used = table.used(day), limits = intakeLimits)
        val person = answersAgainst(store.statements(), asker)
        if (person != null && intake.left(person, IntakeKind.Answers) <= 0) return emptyList()
        val out = ArrayList<Id>()
        for (id in asked) {
            val bytes = store.statementBytes(id)?.size?.toLong() ?: 0L
            // One that does not fit is not answered, nor any after it.
            if (bytes > 0 && !intake.answer(asker, bytes)) break
            out += id
        }
        table.add(day, intake.charges)
        return out
    }

    /**
     * The peers whose own share a session found used up, by account, to the day it was: not served
     * before the day changes, whichever way the clock moves ([NativeSessionEnd.SenderSpent]). Kept
     * while the app runs; those of other days go as one is added.
     */
    private val spentSenders = MutableStateFlow<Map<Pair<String, Id>, SenderPause>>(emptyMap())

    internal data class SenderPause(
        val local: Id?,
        val day: Long,
    )

    internal fun senderPauses(accountId: String): Flow<Map<Id, SenderPause>> = spentSenders
        .map { all -> all.filterKeys { it.first == accountId }.mapKeys { it.key.second } }
        .distinctUntilChanged()

    /** `true` while [peer] of [accountId] used up its own share today ([NativeSessionEnd.SenderSpent]). */
    fun isSpent(
        accountId: String,
        peer: Id,
    ): Boolean = spentSenders.value[accountId to peer]?.day == intakeDay(clock.now())

    val handing = NativeHanding(primitives, snapshots)

    private val running = MutableStateFlow<Map<Pair<String, Id>, Running>>(emptyMap())

    /**
     * When the last session with each peer that met ended, by account and peer, while the app
     * runs: [NativePeers.recordMet] stores when one started, for the rooms. For a screen only.
     */
    private val endedAt = MutableStateFlow<Map<Pair<String, Id>, Instant>>(emptyMap())

    /**
     * The last ask for a header or a payload a session sent each peer, by account and peer, while
     * the app runs, one for each: the next plan's asks start after it (`give.planHandOver`), so
     * that where a session keeps fewer open than the device lacks, the next session asks for the
     * rest first, not the same ones again.
     */
    private val askedTo = MutableStateFlow<Map<Pair<String, Id>, Ask>>(emptyMap())

    /**
     * The sweep of asks toward each peer that sessions which ended with asks left out for want of
     * room go through, by account and peer, while the app runs ([mayEndFull]).
     */
    private val sweeps = MutableStateFlow<Map<Pair<String, Id>, AskSweep>>(emptyMap())

    internal fun hasSweep(
        accountId: String,
        peer: Id,
    ): Boolean = (accountId to peer) in sweeps.value

    /** A sweep of asks toward a peer: when it started, and how many asks its sessions sent. */
    private class AskSweep(
        val startedAt: Long,
        val sent: Long,
    )

    /**
     * Whether the session of [accountId] with [peer], which sent [sent] asks for headers and
     * payloads of the [lacking] the device asks the peer for, may end at [now] to leave room for
     * the rest; it counts them where it may. Not once the sessions that ended so since the sweep
     * started sent as many as are lacked: a whole sweep went, and the next starts
     * [NATIVE_ASK_SWEEP_MILLIS] after it.
     */
    private fun mayEndFull(
        accountId: String,
        peer: Id,
        sent: Int,
        lacking: Int,
        now: Long,
    ): Boolean {
        val key = accountId to peer
        var may = false
        sweeps.update { map ->
            val sweep = map[key]?.takeIf { now - it.startedAt < NATIVE_ASK_SWEEP_MILLIS }
            may = sweep == null || sweep.sent < lacking
            if (may) map + (key to AskSweep(sweep?.startedAt ?: now, (sweep?.sent ?: 0L) + sent)) else map
        }
        return may
    }

    /**
     * Every session whose run has not returned, also one a newer stream replaced or one that
     * flushes its last frames: a removal cancels the writer of each with a removed peer.
     */
    private val live = MutableStateFlow<Set<Running>>(emptySet())

    private val fetches = NativeBlobFetches(clock)

    /** How many times the state of each account changed, by its local id. */
    private val versions = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val minimums = MutableStateFlow<Map<String, ULong>>(emptyMap())

    internal fun committedMinimum(accountId: String): ULong = minimums.value[accountId] ?: 1uL

    internal suspend fun awaitMinimumAbove(
        accountId: String,
        before: ULong,
    ) {
        minimums.first { (it[accountId] ?: 1uL) > before }
    }

    internal fun minimumRaised(
        accountId: String,
        minimum: ULong,
    ) {
        statementAsks.advance(accountId, minimum)
        minimums.update { it + (accountId to maxOf(minimum, it[accountId] ?: 1uL)) }
        live.value.filter { it.accountId == accountId }.forEach { it.retryAt(minimum) }
    }

    private val keptListeners = MutableStateFlow<List<NativeKeptPeersListener>>(emptyList())

    /**
     * A number that grows each time the state of [accountId] changes ([changed]): a link reads
     * the peers it keeps a room with again. Conflated: what counts is the last one.
     */
    fun stateChanges(accountId: String): Flow<Long> = versions
        .map { it[accountId] ?: 0L }
        .distinctUntilChanged()

    /** Adds [listener], told by [closeRemoved]; the returned function removes it. */
    fun addKeptListener(listener: NativeKeptPeersListener): () -> Unit {
        keptListeners.update { it + listener }
        return { keptListeners.update { list -> list.filter { it !== listener } } }
    }

    /**
     * Called in the deletion transaction. The caller joins the cancelled jobs after releasing the
     * lock. The account's statement snapshot goes at once; a rollback of the deletion only costs
     * the next reader a load.
     */
    internal fun accountRemoved(accountId: String): List<Job> {
        snapshots?.drop(accountId)
        return keptListeners.value.mapNotNull { it.accountRemoved(accountId) }
    }

    /** Only sessions which met the peer record an end time. */
    internal fun lastEnded(
        accountId: String,
        peer: Id,
    ): Flow<Instant?> {
        val key = accountId to peer
        return endedAt.map { it[key] }.distinctUntilChanged()
    }

    /** The peers of [accountId] a session runs with, each time that changes: a session started or ended. */
    fun runningPeers(accountId: String): Flow<Set<Id>> = running
        .map { map -> map.keys.filter { it.first == accountId }.mapTo(HashSet()) { it.second } }
        .distinctUntilChanged()

    /**
     * Only a device detail observes a path. The Running instance identifies the session, even
     * when one stream replaces another without a gap. Drop its path as soon as it starts closing.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun connection(
        accountId: String,
        peer: Id,
    ): Flow<NativePeerConnection?> {
        val key = accountId to peer
        return running.map { it[key] }.distinctUntilChanged().flatMapLatest { session ->
            if (session == null) return@flatMapLatest flowOf(null)
            combine(session.met, session.closed, session.ended, session.flushing) { met, closed, ended, flushing ->
                met && closed == null && !ended && !flushing
            }.distinctUntilChanged().flatMapLatest { active ->
                if (active) session.connection else flowOf(null)
            }.map { path ->
                path.takeIf { running.value[key] === session && !session.isOver && !session.flushing.value }
            }
        }.buffer(0).distinctUntilChanged()
    }

    /**
     * The peers of [accountId] a session runs with, and when the last session that met each one
     * ended, each time either changes. One value, read in the order opposite to the one they are
     * written in: a session that ended is never seen gone without when it ended.
     */
    fun peerSessions(accountId: String): Flow<NativePeerSessions> = combine(running, endedAt) { _, _ ->
        // [running] first: a session's end is recorded before it stops counting as running.
        val peers = running(accountId)
        val ended = endedAt.value.filterKeys { it.first == accountId }.mapKeys { it.key.second }
        NativePeerSessions(running = peers, endedAt = ended)
    }.distinctUntilChanged()

    /** The peers of [accountId] a session runs with now. */
    fun running(accountId: String): Set<Id> = running.value.keys
        .filter { it.first == accountId }
        .mapTo(HashSet()) { it.second }

    /** `true` while the session of [accountId] with [peer] ended by itself and flushes its last frames. */
    internal fun isFlushing(
        accountId: String,
        peer: Id,
    ): Boolean = running.value[accountId to peer]?.flushing?.value == true

    /** `true` while a session of [accountId] with [peer] runs and nothing closed it. */
    fun isOpen(
        accountId: String,
        peer: Id,
    ): Boolean = running.value[accountId to peer]?.closed?.value == null &&
        running.value.containsKey(accountId to peer)

    override fun changed(accountId: String) = changed(accountId, except = null)

    /** [changed], but for the session [except], which was told already. */
    private fun changed(
        accountId: String,
        except: Running?,
    ) {
        versions.update { it + (accountId to (it[accountId] ?: 0L) + 1L) }
        val change = Event.StateChanged(NativeChangedChains(accountId))
        running.value
            .filterKeys { it.first == accountId }
            .values
            .filter { it !== except }
            .forEach { it.post(change) }
    }

    /**
     * Runs [block], an operation whose transaction may take a removal through the
     * [NativeRemovals] it is given, and returns only once every writer that removal cancelled is
     * over: a write that was past its last point of suspension ends,
     * and nothing goes after. It waits after [block], never inside its transaction nor under the
     * lock, and not bounded by a time: a bound would give the guarantee up.
     */
    suspend fun <T> takingRemovals(block: suspend (NativeRemovals) -> T): T {
        val removals = NativeRemovals(this)
        try {
            return block(removals)
        } finally {
            withContext(NonCancellable) { removals.awaitCancelled() }
        }
    }

    /**
     * Called by [NativeRemovals] inside the transaction that took a statement; it does not
     * suspend. Each session of [accountId], also one that was replaced or flushes:
     *
     * - one whose peer is not in [active], or where this device ([NativeStatementTaken.me])
     *   is not, is closed as removed, and its writer cancelled; in a shareable account one that
     *   has given its writer frames not written yet is closed and its writer cancelled, as
     *   [NativeSessionEnd.Restated], or [NativeSessionEnd.NotKept] where its peer is not in
     *   [kept]; one whose active peer is not in [kept] ends as [NativeSessionEnd.NotKept], its
     *   writer cancelled, in every kind of account.
     *
     * Every listener is told [kept], [active] and [people]; in a shareable account also that a
     * statement was taken. Each writer it cancels, and each job a listener cancelled, is handed
     * to [cancelling] the moment it is, for the caller to wait for after that transaction: what
     * throws after it, a listener too, does not lose it.
     */
    @Suppress(
        "LongParameterList",
        "CyclomaticComplexMethod",
    ) // What the state says now, where each cancelled job goes; each end of a session.
    internal fun closeRemoved(
        accountId: String,
        kept: Set<Id>,
        active: Set<Id>,
        people: Set<Id>,
        taken: NativeStatementTaken,
        cancelling: (Job) -> Unit,
    ) {
        // Where its asks stopped is kept for active peers alone.
        val retired = { key: Pair<String, Id> -> key.first == accountId && key.second !in active }
        askedTo.update { map -> map.filterKeys { !retired(it) } }
        sweeps.update { map -> map.filterKeys { !retired(it) } }
        live.value
            .filter { it.accountId == accountId }
            .forEach { running ->
                val removed = running.peer !in active || taken.me == null || taken.me !in active
                val isKept = running.peer in kept
                val end = when {
                    removed -> NativeSessionEnd.Closed(CloseWhy.Removed)

                    // Frames made before the statement wait: they go nowhere now. Below the
                    // minimum this build hands nothing, in a private account too.
                    taken.invalidatesPendingSends && running.backlog > 0 ->
                        if (isKept) NativeSessionEnd.Restated else NativeSessionEnd.NotKept

                    // Out of the rooms: its writer is cancelled and waited for, in every kind of account.
                    !isKept -> NativeSessionEnd.NotKept

                    else -> null
                }
                if (end != null) running.closeNow(end, cancelWriter = true)?.let(cancelling)
            }
        keptListeners.value.forEach { listener ->
            listener.keptWithPeople(accountId, kept, active, people)?.let(cancelling)
            if (taken.invalidatesPendingSends) listener.statementTaken(accountId)?.let(cancelling)
            if (taken.belowMinimum) listener.belowMinimum(accountId)?.let(cancelling)
        }
    }

    /** How many sessions of each account were started, for a test: a session again and again shows here. */
    private val startedSink = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** How many sessions of [accountId] were started since these sessions were made. */
    internal fun started(accountId: String): Long = startedSink.value[accountId] ?: 0L

    /** Tells every session of [accountId] that the blobs it may fetch changed. */
    internal fun wakeBlobs(accountId: String) {
        running.value
            .filterKeys { it.first == accountId }
            .values
            .forEach { it.post(Event.BlobWanted) }
    }

    /**
     * Fetches the blob [blob] of [accountId] for an open, where it is not here: it is wanted
     * from now on, and every session of the account that is up, or comes up, gives opens
     * priority over automatic fetches. Returns `true` once it is held, its id checked, and
     * `false` if unlisted, without a store or stalled for [stallMillis]. While queued, bytes of
     * earlier opens restart the timer. [onProgress] reports only [blob]. An [automatic]
     * offline request also stops as soon as the daily intake allowance is exhausted.
     */
    suspend fun fetchOnDemand(
        accountId: String,
        blob: Id,
        stallMillis: Long,
        automatic: Boolean = false,
        onProgress: (received: Long, size: Long) -> Unit,
    ): Boolean {
        val store = blobs ?: return false
        return store.withHold(accountId, blob) {
            if (automatic && fetches.isLeftForToday(accountId, blob)) {
                return@withHold store.isHeld(accountId, blob)
            }
            when (store.wantOnDemand(accountId, blob)) {
                NativeBlobWant.Held -> true

                NativeBlobWant.NotListed -> false

                NativeBlobWant.Wanted -> store.recoverWhole(accountId, blob) ||
                    awaitBlob(store, accountId, blob, stallMillis, automatic, onProgress)
            }
        }
    }

    private suspend fun awaitBlob(
        store: NativeBlobStore,
        accountId: String,
        blob: Id,
        stallMillis: Long,
        automatic: Boolean,
        onProgress: (Long, Long) -> Unit,
    ): Boolean {
        val key = accountId to blob
        // A fetch lets a silent peer go after two thirds of the open's bound, looked at every
        // sixth: another is asked inside it.
        val fetchStall = maxOf(1L, stallMillis / OPEN_STALL_PARTS)
        val demand = NativeBlobFetches.Demand(fetchStall, automatic)
        fetches.demand(accountId, blob, demand)
        try {
            val ahead = fetches.demanded(accountId).takeWhile { it != blob }.map { accountId to it }
            var seen = fetches.progress.value
            wakeBlobs(accountId)
            while (!automatic || !fetches.isLeftForToday(accountId, blob)) {
                val last = seen[key]
                if (last?.held == true) return true
                last?.let { onProgress(it.received, it.size) }
                seen = withTimeoutOrNull(stallMillis) {
                    bytesAfter(key, ahead, seen, automatic, onProgress)
                } ?: break
            }
            return store.isHeld(accountId, blob)
        } finally {
            fetches.undemand(accountId, blob, demand)
            fetches.forget(accountId, blob)
            wakeBlobs(accountId)
        }
    }

    /**
     * Before a session takes this file, a previous open may occupy the only peer. Count
     * bytes of the opens already ahead of us while queued, but never report them as ours.
     * Once our own fetch starts, only its bytes or completion can end this wait.
     */
    private suspend fun bytesAfter(
        key: Pair<String, Id>,
        ahead: List<Pair<String, Id>>,
        seen: Map<Pair<String, Id>, NativeBlobProgress>,
        automatic: Boolean,
        onProgress: (received: Long, size: Long) -> Unit,
    ): Map<Pair<String, Id>, NativeBlobProgress> {
        var last = seen[key]
        return fetches.progressFor(automatic).first { progress ->
            if (automatic && fetches.isLeftForToday(key.first, key.second)) return@first true
            val next = progress[key]
            val previous = last
            val advanced = next != null && previous != null && next.received > previous.received
            val queued = next == null && ahead.any { earlier ->
                (progress[earlier]?.received ?: 0L) > (seen[earlier]?.received ?: 0L)
            }
            val moved = next?.held == true || advanced || queued
            if (!moved && next != null && next != last) onProgress(next.received, next.size)
            last = next
            moved
        }
    }

    /** The frames of the session of [accountId] with [peer] that wait for its stream now, and the most that waited. */
    internal fun backlog(
        accountId: String,
        peer: Id,
    ): Pair<Long, Long>? = running.value[accountId to peer]?.let { it.backlog to it.mostWaiting.value }

    /**
     * The frames the reader of the session of [accountId] with [peer] queued for its driver now,
     * the most that waited at once, and whether the reader waits for the driver.
     */
    internal fun readQueue(
        accountId: String,
        peer: Id,
    ): Triple<Long, Long, Boolean>? = running.value[accountId to peer]
        ?.let { Triple(it.queued.value, it.mostQueued.value, it.readerWaits.value) }

    /**
     * The most asks of its peer the session of [accountId] with [peer] kept at once, those that
     * wait for a row among them.
     */
    internal fun mostKept(
        accountId: String,
        peer: Id,
    ): Int? = running.value[accountId to peer]?.mostKept?.value

    /**
     * `true` while the driver of the session of [accountId] with [peer] handles nothing, no frame
     * and no event that counts waits for it, and every frame given to the stream was written.
     */
    internal fun isIdle(
        accountId: String,
        peer: Id,
    ): Boolean = running.value[accountId to peer]?.isIdle == true

    /** Time since this unfinished session last moved account data. A write says nothing about delivery. */
    internal fun transferIdleMs(
        accountId: String,
        peer: Id,
    ): Long? {
        val me = running.value[accountId to peer] ?: return null
        return if (me.isOver || me.isSettled) null else me.lastTransfer.value?.elapsedNow()?.inWholeMilliseconds
    }

    /** `true` while the session of [accountId] with [peer] is as [awaitSettled] waits for. */
    fun isSettled(
        accountId: String,
        peer: Id,
    ): Boolean {
        val me = running.value[accountId to peer] ?: return false
        return !me.isOver && me.isSettled
    }

    /**
     * Suspends until the session of [accountId] with [peer] has nothing more to give or take,
     * as far as this side can tell: the module's session says it is settled
     * (`session.Session.settled`), the driver handles nothing, and every frame given to the
     * stream was written. Returns `true` then; `false` at once where no such session runs, and
     * as soon as it ends. The caller bounds it: a peer may never settle.
     *
     * The giver never hears that a peer took the last of what it gave: a peer whose ends then
     * equal the giver's sends nothing more. So where this device handed
     * the peer all it lacked and the peer showed nothing more, it is settled once that is
     * written, while the peer may still be judging it.
     */
    suspend fun awaitSettled(
        accountId: String,
        peer: Id,
    ): Boolean {
        val me = running.value[accountId to peer] ?: return false
        val idle = combine(me.busy, me.queued, me.posted, me.given, me.written) { busy, queued, posted, given, done ->
            !busy && queued == 0L && posted == 0L && given == done
        }
        val done = combine(me.settled, idle, me.ended) { settled, idle, ended ->
            ended || (settled && idle)
        }.first { it }
        return done && !me.isOver
    }

    /**
     * Runs a session of [accountId] with [peer], a device of it, over [stream], until the stream
     * ends or fails to take a write, the module closes it, a removal closes it, or the caller is
     * cancelled. Closes the stream at the end. [agreed] is called once the two Hellos agreed on a transport version.
     */
    suspend fun run(
        accountId: String,
        peer: Id,
        stream: ByteStream,
        agreed: () -> Unit = {},
    ): NativeSessionEnd = run(accountId, peer, stream, flowOf(NativePeerConnection(null)), agreed)

    internal suspend fun run(
        accountId: String,
        peer: Id,
        stream: ByteStream,
        connection: Flow<NativePeerConnection>,
        agreed: () -> Unit = {},
    ): NativeSessionEnd {
        val me = Running(Channel(Channel.UNLIMITED), accountId, peer, connection, agreed)
        startedSink.update { it + (accountId to (it[accountId] ?: 0L) + 1L) }
        live.update { it + me }
        try {
            return runLive(me, stream)
        } finally {
            // Its writer is over: the scope of the run waited for it.
            live.update { it - me }
        }
    }

    private suspend fun runLive(
        me: Running,
        stream: ByteStream,
    ): NativeSessionEnd = coroutineScope {
        val accountId = me.accountId
        val peer = me.peer
        val key = accountId to peer
        running.getAndUpdate { it + (key to me) }[key]?.closeNow(NativeSessionEnd.Replaced, cancelWriter = true)
        val outgoing = Channel<Outgoing>(Channel.UNLIMITED)
        val driver = Driver(accountId, peer, me, outgoing, this)
        val jobs = mutableListOf<Job>()
        try {
            jobs += launch { read(me, stream) }
            val writer = launch {
                for (frame in outgoing) {
                    val written = runCatchingUnlessCancelled { me.writeUnlessClosed(stream, frame.bytes) }
                        .getOrElse {
                            // The stream is gone, such as one closed for a new connection before
                            // its TURN credentials expire, or by the peer: it ends, as at the end
                            // of a read, and not the room it runs in.
                            closeQuietly { stream.close() }
                            false
                        }
                    if (!written) break
                    if (frame.accountData) me.lastTransfer.value = timeSource.markNow()
                    if (frame.blob) me.blobWritten.update { it + 1 }
                    me.written.update { it + 1 }
                    me.wakeTurn()
                    me.wakeWhereWritten()
                }
            }
            // Set before the writer's first look at [Running.closed]: a removal that came
            // before it is seen there, one after it cancels the writer.
            me.writer.value = writer
            jobs += launchTimers(me)
            val end = try {
                driver.drive()
            } finally {
                driver.stopTimers()
                driver.closeBlobs()
            }
            outgoing.close()
            // Closed from outside, nothing more is written: the writer is not waited for. A
            // removal taken while it flushes cancels it, as it does a running one.
            if (me.closed.value == null) {
                me.flushing.value = true
                withContext(NonCancellable) {
                    withTimeoutOrNull(FLUSH_MILLIS) { writer.join() }
                }
            }
            writer.cancel()
            end
        } finally {
            me.ended.value = true
            // Before it stops counting as running: [peerSessions] never shows it gone with only its start.
            if (me.met.value) endedAt.update { it + (key to clock.now()) }
            running.update { if (it[key] === me) it - key else it }
            outgoing.close()
            jobs.forEach { it.cancel() }
            // A failure to close must not replace how the session ended, nor end its room.
            closeQuietly { stream.close() }
        }
    }

    /**
     * Reads [stream] for the session [me] and queues each frame for its driver, until the stream
     * ends or the session closes. It gives way to the driver: it reads no more while
     * [READER_MARK_FRAMES] frames wait for it, and wakes once fewer do, or once the session
     * closed. The two cannot block each other: the driver never waits for the writer (it hands
     * the writer frames through a channel without a bound, and leaves a slice or a blob's turn
     * for later where the stream does not drain), so it goes on handling what waits whatever the
     * peer reads.
     */
    private suspend fun read(
        me: Running,
        stream: ByteStream,
    ) {
        while (awaitReaderRoom(me)) {
            val message = stream.read() ?: break
            // Work under way from now on, until the driver has handled it.
            me.queued.update { it + 1 }
            me.mostQueued.update { most -> maxOf(most, me.queued.value) }
            me.events.send(Event.Frame(message))
        }
        me.events.send(Event.StreamEnded)
    }

    /** Waits while [READER_MARK_FRAMES] frames wait for the driver of [me]; `false` once the session closed. */
    private suspend fun awaitReaderRoom(me: Running): Boolean {
        if (me.queued.value >= READER_MARK_FRAMES) {
            me.readerWaits.value = true
            combine(me.queued, me.closed) { queued, closed -> queued < READER_MARK_FRAMES || closed != null }
                .first { it }
            me.readerWaits.value = false
        }
        return me.closed.value == null
    }

    /** The ticks of a session with the time, and the looks at the fetch it has under way. */
    private fun CoroutineScope.launchTimers(me: Running): List<Job> = listOfNotNull(
        if (tickMillis > 0) launchEvery(tickMillis, me, Event.Tick) else null,
        if (blobs != null && fetchStallMillis > 0) launchFetchChecks(me) else null,
    )

    /**
     * Looks at the fetch under way twice in its bound, or in the shorter bound an open set
     * ([NativeBlobFetches.demand]) where one waits; again at once when someone starts or stops waiting.
     */
    private fun CoroutineScope.launchFetchChecks(me: Running): Job = launch {
        while (true) {
            val bound = fetches.shortestDemandStall(me.accountId)?.let { minOf(it, fetchStallMillis) }
                ?: fetchStallMillis
            val seen = fetches.demandChanges.value
            withTimeoutOrNull(maxOf(1L, bound / 2)) { fetches.demandChanges.first { it != seen } }
            me.events.send(Event.FetchCheck)
        }
    }

    private fun CoroutineScope.launchEvery(
        millis: Long,
        me: Running,
        event: Event,
    ): Job = launch {
        while (true) {
            delay(millis)
            me.events.send(event)
        }
    }

    private suspend fun <T> locked(block: (Database) -> T): T = db.mutate(TAG) { database -> block(database) }.bind()

    private sealed interface Event {
        class Frame(val bytes: ByteArray) : Event

        /** Counted as work under way from its post ([Running.post]) until it was handled. */
        class StateChanged(val chains: NativeChangedChains) : Event

        data object Tick : Event

        data object StreamEnded : Event

        /** Something outside closed the session: see [Running.closed]. */
        data object Wake : Event

        /** One turn for a slice or Blob data message. The driver chooses when it takes the turn. */
        data object WriterReady : Event

        /** A look at the fetch under way: does a byte still come? */
        data object FetchCheck : Event

        /** The blobs this device wants changed: an open waits for one, or a fetch stopped. */
        data object BlobWanted : Event

        /** Recheck the deadlines for open asks and deferred chain walks. */
        data object GraceEnds : Event

        /**
         * Every frame given to the stream was written: the rows of what the slices gave go
         * ([Running.handedWaiting]). Counted as work under way from its post until it was handled.
         */
        data object Written : Event

        /** It can change what a session has to do: work under way from its post until it was handled. */
        val isCounted: Boolean get() = this is StateChanged || this == BlobWanted || this == Written
    }

    /** A frame for the stream's writer: [blob] where it answers a blob ask, data or "none". */
    private class Outgoing(
        val bytes: ByteArray,
        val blob: Boolean,
        val accountData: Boolean,
    )

    private class Running(
        val events: Channel<Event>,
        val accountId: String,
        val peer: Id,
        val connection: Flow<NativePeerConnection>,
        /** Called once the session's Hellos agreed on a transport version. */
        val agreed: () -> Unit = {},
    ) {
        /** Set once from outside: a removal or a newer stream. Read before anything is given to the stream. */
        val closed = MutableStateFlow<NativeSessionEnd?>(null)

        /** The job that writes to the stream, once it runs: a removal cancels it. */
        val writer = MutableStateFlow<Job?>(null)

        /** The driver returned by itself and the writer is given [FLUSH_MILLIS] to write what waits. */
        val flushing = MutableStateFlow(false)

        /** The run returned. */
        val ended = MutableStateFlow(false)

        /** The session's Hellos agreed on a transport version: the peer was met. */
        val met = MutableStateFlow(false)
        val waitingFor = MutableStateFlow<ULong?>(null)

        fun retryAt(minimum: ULong) {
            if ((waitingFor.value ?: return) <= minimum) closeNow(NativeSessionEnd.Restated)
        }

        /** What the module's session said of itself after the last event: see [awaitSettled]. */
        val settled = MutableStateFlow(false)

        /** The driver handles an event now. */
        val busy = MutableStateFlow(false)

        /** The frames the reader queued that the driver has not finished handling. */
        val queued = MutableStateFlow(0L)

        /** The most frames that waited for the driver at once. */
        val mostQueued = MutableStateFlow(0L)

        /** The reader reads nothing now: [READER_MARK_FRAMES] frames wait for the driver. */
        val readerWaits = MutableStateFlow(false)

        /** The most asks of the peer the driver kept at once, those that wait for a row among them. */
        val mostKept = MutableStateFlow(0)

        /** The events posted from outside that can change what it has to do, not handled yet ([post]). */
        val posted = MutableStateFlow(0L)

        /**
         * The change of the state posted last whose event the driver has not taken yet: one at
         * most. A change posted while one waits takes its place and posts no event of its own;
         * the driver makes one view for both, of the state as it is when it takes it.
         */
        val pendingChange = MutableStateFlow<Event.StateChanged?>(null)

        /**
         * Posts [event]: one that can change what it has to do counts as work under way until it
         * was handled. A change of the state while one waits is handled with it ([pendingChange]).
         */
        fun post(event: Event) {
            if (event is Event.StateChanged && pendingChange.getAndUpdate { event } != null) return
            val counted = event.isCounted
            if (counted) posted.update { it + 1 }
            if (events.trySend(event).isFailure) {
                if (counted) posted.update { it - 1 }
                if (event is Event.StateChanged) pendingChange.value = null
            }
        }

        // A hint for the one-shot link wait only. Never settles a session or acknowledges an object.
        val lastTransfer = MutableStateFlow<TimeMark?>(null)

        /** The frames given to the stream's writer, and those it wrote. */
        val given = MutableStateFlow(0L)
        val written = MutableStateFlow(0L)

        /** The frames given to the stream's writer that it has not written yet. */
        val backlog: Long get() = given.value - written.value

        /** Of those, the frames that answer a blob ask: given, and written. */
        val blobGiven = MutableStateFlow(0L)
        val blobWritten = MutableStateFlow(0L)

        /** The driver and writer race to post a single turn once the stream has room. */
        private val writerWaiting = MutableStateFlow(0L)

        /**
         * Slices gave the writer frames whose rows go once all given was written: it posts
         * [Event.Written] when it is.
         */
        val handedWaiting = MutableStateFlow(false)

        /** The most frames that waited for the stream at once. */
        val mostWaiting = MutableStateFlow(0L)

        val isOver: Boolean get() = ended.value || closed.value != null
        val isSettled: Boolean get() = settled.value && isIdle

        /** Arm first, then check in case the writer drained before it saw the flag. */
        fun requestTurn(mark: Long) {
            writerWaiting.value = mark
            wakeTurn()
        }

        fun wakeTurn() {
            val mark = writerWaiting.value
            if (mark > 0 && backlog < mark && writerWaiting.compareAndSet(mark, 0L)) {
                events.trySend(Event.WriterReady)
            }
        }

        /** Posts [Event.Written] once every frame given was written, where slices wait for it. */
        fun wakeWhereWritten() {
            if (backlog == 0L && handedWaiting.compareAndSet(true, false)) post(Event.Written)
        }

        /**
         * The driver handles nothing, no frame and no event that counts waits for it, and every
         * frame given to the stream was written.
         */
        val isIdle: Boolean
            get() = !busy.value && queued.value == 0L && posted.value == 0L && given.value == written.value

        /**
         * Writes [frame] to [stream] once it can take it, unless something closed the session:
         * then nothing, and `false`. A removal, or a newer stream, closes the session at once:
         * what it had not given the stream stays. Checked again directly before the write, with
         * nothing that suspends in between, also where it came while the link drained.
         */
        suspend fun writeUnlessClosed(
            stream: ByteStream,
            frame: ByteArray,
        ): Boolean {
            if (closed.value != null) return false
            stream.awaitWritable()
            val open = closed.value == null
            if (open) stream.write(frame)
            return open
        }

        /**
         * Closes the session for [end], unless something closed it before. With [cancelWriter],
         * for a removal or a newer stream, it also cancels the writer, after [closed] is set: a
         * write that waits for the link, or for its encryption, ends there and gives the stream
         * nothing. Returns the writer it cancelled, for the caller to wait for; it does not
         * suspend, and may be called inside a transaction.
         */
        fun closeNow(
            end: NativeSessionEnd,
            cancelWriter: Boolean = false,
        ): Job? {
            if (closed.compareAndSet(null, end)) events.trySend(Event.Wake)
            if (!cancelWriter) return null
            return writer.value?.also { it.cancel() }
        }
    }

    /** One transaction's result, used only until the enclosing lock is released. */
    private class PreparedSlice(
        val plan: NativeHandOverPlan,
        val slice: NativeHandOverMade,
        val fresh: List<Ask>,
        val kept: List<Ask>,
        val charges: List<IntakeCharge>,
    )

    /** One session's state machine, and what is done with what it says. */
    // One function for each thing the module's session says, the blobs', and the intake's.
    @Suppress("TooManyFunctions", "LargeClass")
    private inner class Driver(
        private val accountId: String,
        private val peer: Id,
        private val me: Running,
        private val outgoing: Channel<Outgoing>,
        /** Where its timer runs: the session's own scope. */
        private val scope: CoroutineScope,
    ) {
        private val session = Session(transports, formats, askGraceMillis, primitives)
        private var end: NativeSessionEnd? = null

        private val receivedChains = NativeChangedChains(accountId)
        private var lastListing: Pair<Id, Id>? = null
        private var lastAskedListing: Pair<Id, Id>? = null
        private val blobStatements = NativeAccountStore.BlobStatements(accountId)
        private val transfers = blobs?.let { store ->
            NativeSessionBlobs(
                accountId = accountId,
                peer = peer,
                session = session,
                store = store,
                fetches = fetches,
                crypto = crypto,
                observer = observer,
                handable = ::whileHandable,
                stopped = { wakeBlobs(accountId) },
                stallMillis = fetchStallMillis,
                mayAsk = ::askable,
                rangeHandable = ::whileRangeHandable,
                byRule = ::byRule,
                asking = ::asking,
                timeSource = timeSource,
            )
        }

        private fun now(): Long = startedAt.elapsedNow().inWholeMilliseconds

        @Suppress("ReturnCount") // Each way a session ends.
        suspend fun drive(): NativeSessionEnd {
            // A peer that used up its own share today is not served again before the day changes.
            if (isSpent(accountId, peer)) return NativeSessionEnd.SenderSpent
            val opened = locked { database ->
                val at = database.transactionWithResult<NativeSessionViewAt?> {
                    handing.viewAt(database, accountId, peer, clock.now(), transaction = this)
                } ?: return@locked null
                told(at) { session.open(at.view, now()) }
            } ?: return NativeSessionEnd.NoAccount
            handle(opened)
            me.settled.value = session.settled
            // Ended at its open: removed, or not kept. Nothing waits for the peer's first frame.
            end?.let { return it }
            for (event in me.events) {
                me.closed.value?.let { return it }
                end?.let { return it }
                if (!readyFor(event)) continue
                if (!turn(event)) return NativeSessionEnd.StreamEnded
                me.closed.value?.let { return it }
                end?.let { return it }
            }
            return end ?: NativeSessionEnd.StreamEnded
        }

        /** Handles [event] as work under way, and what follows from it; `false` where the stream ended. */
        private suspend fun turn(event: Event): Boolean {
            me.busy.value = true
            me.settled.value = false
            try {
                if (event == Event.StreamEnded) return false
                processEvent(event)
                scheduleGrace()
                if (session.settled && transfers?.isIdle != false) {
                    endWhereFull()
                    me.settled.value = end == null && !me.isOver
                }
                return true
            } finally {
                me.busy.value = false
            }
        }

        private suspend fun processEvent(event: Event) {
            try {
                handleEvent(event)
                fetchNext()
                scheduleTurn()
            } finally {
                if (event is Event.Frame) me.queued.update { it - 1 }
                if (event.isCounted) me.posted.update { it - 1 }
            }
        }

        private suspend fun handleEvent(event: Event) {
            when (event) {
                is Event.Frame -> receiveFrame(event.bytes)

                is Event.StateChanged -> stateChanged(event.chains)

                Event.Tick -> handle(session.tick(now()))

                Event.StreamEnded, Event.Wake -> Unit

                Event.WriterReady -> handNext()

                Event.BlobWanted -> transfers?.wantsAgain()

                Event.FetchCheck -> transfers?.let { handle(it.checkStall()) }

                Event.GraceEnds -> {
                    graceAt = null
                    val at = now()
                    if (peerRepairDeadline?.let { it <= at } == true) wanted = true
                    handle(session.tick(at))
                }

                Event.Written -> written()
            }
        }

        /** When the timer of [scheduleGrace] fires; null where none runs. */
        private var graceAt: Long? = null

        private var graceTimer: Job? = null

        // Driver only. A new plan while the tip is still unknown never moves the deadline.
        private var peerRepairDeadline: Long? = null
        private val openedAt = now()
        private var chainGraceMillis = PEER_REPAIR_GRACE_MILLIS

        /**
         * Use the same wake for the earliest ask or deferred repair. A requested plan is already queued.
         */
        private fun scheduleGrace() {
            val retry = peerRepairDeadline?.takeUnless { wanted }
            val ask = session.graceEndsAt
            val at = if (retry == null) ask ?: return else minOf(retry, ask ?: retry)
            if (graceAt?.let { it <= at } == true) return
            graceTimer?.cancel()
            graceAt = at
            graceTimer = scope.launch {
                delay(maxOf(0L, at - now()))
                me.events.trySend(Event.GraceEnds)
            }
        }

        /** Stops the timer of [scheduleGrace]: the session ended. */
        fun stopTimers() {
            graceTimer?.cancel()
        }

        /** A file requested by the user starts at once. Automatic fetches wait for settlement. */
        private suspend fun fetchNext() {
            val transfers = transfers ?: return
            if (end == null && me.closed.value == null) handle(transfers.fetchNext(byRule = session.settled))
        }

        /** Driver only. Stays set while waiting for the writer and while the event is queued. */
        private var turnPending = false
        private var blobWentLast = false

        private fun scheduleTurn() {
            if (turnPending || end != null || me.isOver) return
            if (hasHandWork() || transfers?.hasHanding == true) {
                turnPending = true
                me.requestTurn(writerMark())
            }
        }

        private fun writerMark(): Long = if (hasHandWork()) WRITER_MARK_FRAMES else BLOB_WRITER_MARK_FRAMES

        /** Earlier events may have filled the writer again. Only this driver adds frames. */
        private suspend fun readyFor(event: Event): Boolean {
            if (event != Event.WriterReady) return true
            val ready = me.backlog < writerMark()
            if (ready) {
                turnPending = false
                if (sliceNext()) observer.beforeSliceTurn(accountId, peer)
            } else {
                me.requestTurn(writerMark())
            }
            return ready
        }

        /** When both have work, alternate one slice with one Blob data message. */
        private fun sliceNext(): Boolean = hasHandWork() && (blobWentLast || transfers?.hasHanding != true)

        private suspend fun handNext() {
            if (sliceNext()) {
                handSlice()
            } else if (transfers?.hasHanding == true) {
                handle(transfers.handNext())
                blobWentLast = true
            }
        }

        /**
         * Runs [block] under the lock with the size of [blob] where it is held here and [peer]
         * may be given a payload that lists it, else null; gives the frames of what it answers
         * to the stream there, as blob answers, and returns the rest. So a blob's bytes reach
         * the stream only while the state allows them.
         */
        private suspend fun whileHandable(
            blob: Id,
            block: (Long?) -> List<SessionOut>,
        ): List<SessionOut> = locked { database ->
            val size = database.transactionWithResult {
                handableSize(database, blob, handing.storeOf(database, accountId, this))
            }
            val outs = block(size)
            outs.filterIsInstance<SessionOut.Send>().forEach { give(it.frames, blob = true) }
            outs.filter { it !is SessionOut.Send }
        }

        /** The blob's size where it is held here and [peer] may be given a payload that lists it. */
        @Suppress("ReturnCount") // Missing account, missing file, or current sharing decision.
        private fun handableSize(
            database: Database,
            blob: Id,
            store: NativeAccountStore?,
        ): Long? {
            if (store == null) return null
            val row = database.nativeBlobQueries.getByBlobId(accountId, blob.toByteArray()).executeAsOneOrNull()
                ?.takeIf { it.state == NativeBlobState.HELD }
                ?: return null
            blobStatements.load(store)
            val view = PeerView(store.giverState(), peer)
            if (!view.serves) return null
            val hint = lastListing?.takeIf { it.first == blob }?.second
            val entry = store.firstListing(blob, hint, view::mayHand) ?: return null
            lastListing = blob to entry
            return row.size
        }

        /**
         * Of [blobs], those this device may ask [peer] for: in a shareable account, those it would
         * hand the peer by its state now, a payload it holds that lists the blob being of a header
         * the peer may be handed; in a private account, all of them.
         */
        private suspend fun askable(blobs: List<Id>): Set<Id> {
            if (!accountType.requiresSendRevalidation) return blobs.toSet()
            return locked { database -> askableNow(database, blobs)?.second.orEmpty() }
        }

        /** Read the revision and the currently eligible listings together under the vault lock. */
        private fun askableNow(
            database: Database,
            blobs: List<Id>,
        ): Pair<Long, Set<Id>>? = database.transactionWithResult {
            val store = handing.storeOf(database, accountId, this) ?: return@transactionWithResult null
            val number = blobStatements.load(store)
            val view = PeerView(store.giverState(), peer)
            number to blobs.filterTo(HashSet()) { blob ->
                val hint = lastAskedListing?.takeIf { it.first == blob }?.second
                val entry = store.firstListing(blob, hint, view::mayHand)
                if (entry != null && blobs.size == 1) lastAskedListing = blob to entry
                entry != null
            }
        }

        /**
         * Makes the Blob asks of [blob] by [make] where this device may ask [peer] for it
         * ([askable]): in a shareable account under the lock, by the state as it is then, and the
         * frames [make] made are given to the stream in that same hold, so that no ask reaches
         * the stream that the state no longer lets go; null, and
         * [make] not run, where it may not. In a private account at once: every
         * active device is handed everything there.
         */
        private suspend fun asking(
            blob: Id,
            make: () -> List<SessionOut>,
        ): List<SessionOut>? {
            if (!accountType.requiresSendRevalidation) return make()
            return locked { database ->
                val (number, allowed) = askableNow(database, listOf(blob)) ?: return@locked null
                if (blob !in allowed) return@locked null
                val outs = make()
                outs.filterIsInstance<SessionOut.Send>().forEach { send ->
                    give(send.frames)
                    gave(send, number, number)
                }
                outs.filter { it !is SessionOut.Send }
            }
        }

        /** The session ended: what it fetched stops where it is, and its files close. */
        suspend fun closeBlobs() {
            transfers?.close()
        }

        /**
         * A frame of the peer's. Until its Hello came, in a shareable account, under the lock: the
         * session is told the state as it is first where it moved, so that what it answers the
         * Hello, its Ends, is made from that state and given to the stream in that hold, as its own
         * Hello was. Every later frame is read outside the lock: what
         * the session answers there is a Bye ([giveChecked]), or asks the driver to act.
         */
        private suspend fun receiveFrame(bytes: ByteArray) {
            receiveFrameOf(bytes)
            // A large note can take longer than the entire initial wait before it can commit.
            // Only count full-sized bundle frames after the framing checks and negotiation.
            val fullBundleFrame = bytes.size == FRAME_LIMIT && bytes[0].toInt() == SessionTypes.BUNDLE
            if (fullBundleFrame && session.transport != null && session.closedWhy == null) {
                me.lastTransfer.value = timeSource.markNow()
            }
            recordMet()
        }

        /** The peer was met: recorded once, when the two agreed on a transport version in their Hellos. */
        private var met = false

        /**
         * Records that the peer was met ([NativePeers.recordMet]), which the rooms are picked by,
         * once the session agreed on a transport version: a peer of a build this one cannot speak
         * with is not met, and keeps no room by it.
         */
        private suspend fun recordMet() {
            if (met || session.transport == null) return
            met = true
            me.met.value = true
            me.agreed()
            locked { database ->
                database.transaction {
                    val peers = NativePeers(database, accountId)
                    val now = clock.now()
                    peers.recordMet(peer, now)
                    val local = handing.storeOf(database, accountId)?.device ?: return@transaction
                    peers.recordHello(local, peer, checkNotNull(session.peerFormats), session.peerProfiles, now)
                }
            }
        }

        private suspend fun receiveFrameOf(bytes: ByteArray) {
            if (!accountType.requiresSendRevalidation || session.transport != null || session.closedWhy != null) {
                handle(session.receiveFrame(bytes, now()))
                return
            }
            val outs = locked { database ->
                val before = told
                val at = database.transactionWithResult<NativeSessionViewAt?> {
                    when (handing.stateNumber(database, accountId)) {
                        null -> null
                        before?.stateNumber -> before
                        else -> handing.viewAt(database, accountId, peer, clock.now(), transaction = this)
                    }
                } ?: return@locked null
                told(at) {
                    val again = if (at !== before) session.stateChanged(at.view) else emptyList()
                    again + session.receiveFrame(bytes, now())
                }
            }
            if (outs == null) {
                end = NativeSessionEnd.NoAccount
                return
            }
            handle(outs)
        }

        private suspend fun stateChanged(chains: NativeChangedChains) {
            observer.beforeStateChanged(accountId, peer)
            // Flags read after this turn: they cover the changes it takes below too.
            transfers?.wantsAgain()
            keptAsksAgain()
            val outs = locked { database ->
                // Under the lock, the latest change posted. Each change is posted once it was
                // committed, so the view made now holds every change merged into this one; one
                // posted from here on comes as an event of its own.
                val latest = me.pendingChange.getAndUpdate { null }?.chains ?: chains
                val at = database.transactionWithResult<NativeSessionViewAt?> {
                    handing.viewAt(database, accountId, peer, clock.now(), latest, transaction = this)
                } ?: return@locked null
                told(at) { session.stateChanged(at.view) }
            }
            if (outs == null) {
                end = NativeSessionEnd.NoAccount
                return
            }
            handle(outs)
        }

        // ---------------------------------------------------------------- what the session is told

        /** [drive] installs the first view before handling any frames or blob requests. */
        private val accountType: AccountType get() = checkNotNull(told).accountType

        /** The view the session was last told, and the state's number it was made from. */
        private var told: NativeSessionViewAt? = null

        // The planner revalidates this agreement against the local view under the lock.
        private var peerMatchedLocalEnds = false

        /**
         * Under the lock, with [at] made in it: the session is told [at] by [call], and the frames
         * it answers are given to the stream there, made from the state as it is. Where this device
         * keeps no room with the peer, which is still active, the session ends as
         * [NativeSessionEnd.NotKept] and nothing is sent. Returns the rest of what the session
         * said.
         */
        private fun told(
            at: NativeSessionViewAt,
            call: () -> List<SessionOut>,
        ): List<SessionOut> {
            peerMatchedLocalEnds = false
            told = at
            if (at.view.peerActive && !at.kept) {
                end = NativeSessionEnd.NotKept
                return emptyList()
            }
            val outs = call()
            outs.filterIsInstance<SessionOut.Send>().forEach { send ->
                give(send.frames)
                gave(send, at.stateNumber, at.stateNumber)
            }
            return outs.filter { it !is SessionOut.Send }
        }

        /** Tells the observer that [send] was given, made from [madeFrom] while the state is [current]. */
        private fun gave(
            send: SessionOut.Send,
            madeFrom: Long,
            current: Long,
        ) {
            if (me.closed.value == null) observer.given(accountId, peer, send.message, madeFrom, current)
        }

        /**
         * Gives [sends], which the session made outside the lock from the view it was last told,
         * to the stream. In a shareable account under the lock, and only
         * while the state's number that view was made from is still the account's. Where it moved
         * on, a Bye, and a "none" to a blob ask, are made again: the module makes each from the
         * view alone, where the peer is active, and their bytes are a code or the peer's own
         * transfer; so the view is made again from the state as it is, in that hold, and they go
         * where it would make them, and the session ends as [NativeSessionEnd.NotKept] where this
         * device keeps no room with the peer. Every other frame cannot be made again here: it is
         * dropped, and the session ends as [NativeSessionEnd.Restated], so that a session made from
         * the state as it is follows. In a private account at once: everything goes to
         * every active device there.
         */
        private suspend fun giveChecked(
            sends: List<SessionOut.Send>,
            blob: Boolean = false,
        ) {
            val frames = sends.flatMap { it.frames }
            val before = told
            if (before == null || !before.accountType.requiresSendRevalidation) {
                give(frames, blob)
                return
            }
            locked { database ->
                val number = database.transactionWithResult { handing.stateNumber(database, accountId) }
                if (number == before.stateNumber) {
                    give(frames, blob)
                    sends.forEach { gave(it, number, number) }
                    return@locked
                }
                val remade = sends.all { it.message is SessionMessage.Bye || it.message is SessionMessage.BlobNone }
                val at = if (number != null && remade) {
                    database.transactionWithResult<NativeSessionViewAt?> {
                        handing.viewAt(database, accountId, peer, clock.now(), transaction = this)
                    }
                } else {
                    null
                }
                end = when {
                    number == null -> NativeSessionEnd.NoAccount

                    at == null -> NativeSessionEnd.Restated

                    // Not active: the module makes neither, and a removal closed the session.
                    !at.view.peerActive -> return@locked

                    !at.kept -> NativeSessionEnd.NotKept

                    else -> {
                        give(frames, blob)
                        sends.forEach { gave(it, at.stateNumber, at.stateNumber) }
                        return@locked
                    }
                }
            }
        }

        private suspend fun handle(outs: List<SessionOut>) {
            var index = 0
            while (index < outs.size) {
                if (end != null || me.closed.value != null) return
                val out = outs[index]
                if (out is SessionOut.Send) {
                    // The frames the session made at once, given together.
                    val sends = outs.subList(index, outs.size).takeWhile { it is SessionOut.Send }
                    giveChecked(sends.filterIsInstance<SessionOut.Send>())
                    index += sends.size
                    continue
                }
                index += 1
                handleOne(out)
            }
        }

        /** Does what [out], which is not a frame to send, says. */
        private suspend fun handleOne(out: SessionOut) {
            when (out) {
                is SessionOut.Send -> giveChecked(listOf(out))
                is SessionOut.Judge -> judge(out)
                is SessionOut.HandOver -> wantHandOver(out)
                is SessionOut.BlobAsked -> blobAsked(out)
                is SessionOut.BlobPiece -> transfers?.let { handle(it.piece(out)) }
                is SessionOut.BlobUnavailable -> transfers?.let { handle(it.unavailable(out)) }
                is SessionOut.Close -> end = NativeSessionEnd.Closed(out.why)
            }
        }

        private suspend fun blobAsked(out: SessionOut.BlobAsked) {
            val transfers = transfers
            if (transfers == null) {
                val outs = session.sendBlobNone(out.transfer)
                giveChecked(outs.filterIsInstance<SessionOut.Send>(), blob = true)
                handle(outs.filter { it !is SessionOut.Send })
                return
            }
            handle(transfers.asked(out))
        }

        /**
         * Gives [frames] to the stream's writer, unless something closed the session. Where they
         * answer a blob ask ([blob]) and more than [BLOB_ANSWER_FRAMES_LIMIT] of those wait for
         * the stream, the peer asks and does not read: the session is closed, and what waits is
         * not written.
         */
        private fun give(
            frames: List<ByteArray>,
            blob: Boolean = false,
            accountData: Boolean = false,
        ) {
            if (me.closed.value != null) return
            frames.forEach { frame ->
                if (outgoing.trySend(Outgoing(frame, blob, accountData)).isSuccess) {
                    me.given.update { it + 1 }
                    if (blob) me.blobGiven.update { it + 1 }
                }
            }
            me.mostWaiting.update { maxOf(it, me.backlog) }
            if (blob && me.blobGiven.value - me.blobWritten.value > BLOB_ANSWER_FRAMES_LIMIT) {
                me.closeNow(NativeSessionEnd.Closed(CloseWhy.Limit))
            }
        }

        /**
         * Has the bundle taken under the lock, and tells the session with the state after it
         * (`Session.judged`), which looks at a removal first. The account's other sessions
         * are told the state changed; this one was. What the transaction committed is told
         * whether or not this session was cancelled meanwhile, once the lock is let go and every
         * writer it cancelled is over: a statement it took can drop its own room, and a link
         * cancels the room's job, this session among it, inside that transaction.
         */
        private suspend fun judge(out: SessionOut.Judge) {
            val read = arrivals.read(out.bundle)
            // What the peer hands, it has: none of it goes back in this session.
            read.handedTo(peerHas, session.asksEverSent)
            // A statement this build cannot read is asked for of nobody: asking brings the same bytes.
            statementAsks.unreadable(accountId, read.waitingStatements)
            observer.bundleRead(accountId, peer, read)
            // What the transaction committed, once it did; and whether that was told.
            var committed: NativeArrivalAnswer.Taken? = null
            var announced = false
            // Where it takes a removal, it goes on only once each writer it cancelled is over:
            // this session's own too, which is another coroutine. The session is told the state
            // after it under the same lock, and what it answers is given to the stream there.
            val (answer, rest) = try {
                takingRemovals { removals ->
                    val context = currentCoroutineContext()
                    locked { database ->
                        val now = clock.now()
                        val answer = arrivals.takeIn(database, accountId, peer, read, out.asked, now, removals) {
                            context.ensureActive()
                        }
                        committed = answer as? NativeArrivalAnswer.Taken
                        committed?.let { taken ->
                            statementAsks.refused(accountId, taken.refusedStatements)
                            statementAsks.defer(accountId, taken.formatWait)
                            taken.formatWait.minimum?.let { required ->
                                me.waitingFor.update { minOf(it ?: required, required) }
                                me.retryAt(committedMinimum(accountId))
                            }
                        }
                        val at = (answer as? NativeArrivalAnswer.Taken)?.let {
                            database.transactionWithResult<NativeSessionViewAt?> {
                                handing.viewAt(database, accountId, peer, now, receivedChains, it.appended, this)
                            }
                        } ?: return@locked answer to null
                        answer.payloads.forEach(peerHas::addPayload)
                        // What waited is no refusal: the session neither waits for it nor asks again.
                        answer to told(at) { session.judged(at.view, answer.refused, answer.waiting) }
                    }
                }.also { announced = true }
            } finally {
                // Cancelled or failed after it committed: told all the same, after the wait.
                if (!announced) committed?.let { withContext(NonCancellable) { announce(it) } }
            }
            when {
                answer is NativeArrivalAnswer.Taken && rest != null -> {
                    announce(answer)
                    handle(rest)
                    if (answer.senderSpent) endSenderSpent()
                    endWhereSpent()
                }

                else -> end = NativeSessionEnd.NoAccount
            }
        }

        /**
         * An arrival [taken] was committed: where it changed something, what this session fetches
         * and its kept asks are looked at again, and the account's other sessions and what
         * follows its state (a link's plan) are told; the observer hears of it.
         */
        private suspend fun announce(taken: NativeArrivalAnswer.Taken) {
            if (taken.changed) {
                me.lastTransfer.value = timeSource.markNow()
                transfers?.wantsAgain()
                keptAsksAgain()
            }
            observer.arrived(accountId)
            if (taken.changed) changed(accountId, except = me)
        }

        /**
         * The peer's own share is used up by what it sent that this device refused: the session
         * ends with a Bye of [CloseWhy.Refused], and the peer is not served again today.
         */
        private suspend fun endSenderSpent() {
            val today = intakeDay(clock.now())
            val pause = SenderPause(told?.device, today)
            spentSenders.update { spent -> spent.filterValues { it.day == today } + ((accountId to peer) to pause) }
            if (end != null || me.closed.value != null) return
            handle(session.end(CloseWhy.Refused))
            end = NativeSessionEnd.SenderSpent
        }

        /**
         * In a shareable account, [block] with an intake of what [peer] asks of this device today,
         * inside a transaction of its own under the caller's lock; what it counts is written to
         * `nativeIntake` there. Null in a private account, where nothing counts, or with no account.
         */
        private fun <T> withIntake(
            database: Database,
            day: Long = intakeDay(clock.now()),
            block: (Intake, NativeAccountStore) -> T,
        ): T? = database.transactionWithResult {
            val store = handing.storeOf(database, accountId, this) ?: return@transactionWithResult null
            blobStatements.load(store)
            val intake = readIntake(database, day, store) ?: return@transactionWithResult null
            val result = block(intake, store)
            NativeIntakeStore(database, accountId).add(day, intake.charges)
            result
        }

        /** Read once in the caller's transaction. The lock protects this balance until it is charged. */
        private fun readIntake(
            database: Database,
            day: Long,
            store: NativeAccountStore,
        ): Intake? = if (!store.account.type.countsIntake) {
            null
        } else {
            val used = NativeIntakeStore(database, accountId).used(day)
            Intake(store, peer, used = used, limits = intakeLimits)
        }

        /**
         * [whileHandable] for a range of [bytes] of [blob]: [block] is also handed what counts the
         * range against the peer's person, in the same hold of the lock, `true` where it is handed.
         */
        private suspend fun whileRangeHandable(
            blob: Id,
            bytes: Long,
            block: (Long?, () -> Boolean) -> List<SessionOut>,
        ): List<SessionOut> = locked { database ->
            val outs = database.transactionWithResult {
                val store = handing.storeOf(database, accountId, this)
                val size = handableSize(database, blob, store)
                block(size) { store != null && countRange(database, store, bytes) }
            }
            outs.filterIsInstance<SessionOut.Send>().forEach { give(it.frames, blob = true) }
            outs.filter { it !is SessionOut.Send }
        }

        /** Only a fitting, eligible range reaches this point, in the admission transaction. */
        private fun countRange(
            database: Database,
            store: NativeAccountStore,
            bytes: Long,
        ): Boolean {
            val person = answersAgainst(store.statements(), peer) ?: return true
            val day = intakeDay(clock.now())
            val table = NativeIntakeStore(database, accountId)
            val used = table.used(day, person, IntakeKind.BlobRanges)
            val intake = Intake(store, peer, used = used, limits = intakeLimits)
            val allowed = intake.blobRange(peer, bytes)
            if (allowed) table.add(day, intake.charges)
            return allowed
        }

        /** Reserve the sealed size for automatic fetches, across retries and peers. */
        private suspend fun byRule(
            blob: Id,
            size: Long,
        ): BlobIntake = locked { database ->
            fetches.reserve(accountId, blob, size) { day, paid ->
                withIntake(database, day) { intake, store ->
                    val answer = intake.blob(store, blob, size, paid)
                    answer to intake.charges.isNotEmpty()
                } ?: (BlobIntake.Fetch to false)
            }
        }

        /**
         * Ends the session where what it recorded of its peer, the asks it ever sent, what the
         * peer handed that waited, and the name records and recovery boxes it remembers hold more
         * than [idsLimit] ids: with a Bye of [CloseWhy.Limit], as [NativeSessionEnd.Spent]. A new
         * session starts from the ends.
         */
        private suspend fun endWhereSpent() {
            if (end != null || me.closed.value != null) return
            val remembered = peerHas.size.toLong() + session.asksEverSent.size + session.waiting.size +
                session.recordsRemembered
            if (remembered <= idsLimit) return
            handle(session.end(CloseWhy.Limit))
            end = NativeSessionEnd.Spent
        }

        /**
         * Ends the session where it is settled, nothing waits for the driver, and the last plan
         * given left asks out for want of room ([fullPlan]): every ask it may keep open is open,
         * each past its grace. A new session asks for the rest, from after the last one sent
         * ([askedTo]). With a Bye of [CloseWhy.Limit], as [NativeSessionEnd.Spent], while
         * [mayEndFull] says so: once a whole sweep of the asks went, the session stays.
         */
        private suspend fun endWhereFull() {
            val full = fullPlan?.takeIf {
                end == null && !me.isOver && me.queued.value == 0L && me.posted.value == 0L
            } ?: return
            val sent = session.asksEverSent.count { it.kind != AskKind.Statement }
            val lacking = full.plan.lacking.count { it.kind != AskKind.Statement }
            observer.beforeRotation(accountId, peer)
            // Retirement prunes the sweep under this lock. A retired driver must
            // never recreate it. Sending Bye below can take the same lock again.
            val rotate = locked {
                !me.isOver && running.value[accountId to peer] === me &&
                    me.queued.value == 0L && me.posted.value == 0L &&
                    mayEndFull(accountId, peer, sent, lacking, now())
            }
            if (rotate) {
                handle(session.end(CloseWhy.Limit))
                end = NativeSessionEnd.Spent
            }
        }

        // ---------------------------------------------------------------- hand-overs

        /** What this session hands the peer: its ids, by `give.PeerHas`, for as long as it runs. */
        private val peerHas = PeerHas()

        /** The plan this session works through; null where none is under way. */
        private var plan: NativeHandOverPlan? = null

        // Per connection. A replan or a bundle of asks alone does not restart or advance the ramp.
        private var rowSlices = 0

        /** The last plan given whose first slice left asks out for want of room; null where the last left none. */
        private var fullPlan: NativeHandOverPlan? = null

        /** The peer's ends, as the last ask for a hand-over gave them. */
        private var peerEnds: Ends? = null

        /** A hand-over was asked for after the plan under way was made: one more follows it. */
        private var wanted = false

        /** What the peer asked for that no slice tried yet, in the order it asked. */
        private val peerAsks = LinkedHashSet<Ask>()

        /**
         * What the peer asked for that a slice given to the stream tried and did not answer, at
         * most [keptLimit], the oldest first: the peer sends an ask once in a session. Those that
         * wait for a planned row ([aheadKept]) are among them: one bound for both.
         */
        private val keptAsks = LinkedHashSet<Ask>()

        /**
         * Of [keptAsks], those no slice tried since the account's state last changed, but those
         * that wait for a row.
         */
        private val keptToTry = LinkedHashSet<Ask>()

        /**
         * The asks a planned row of a later slice of [plan] answers, with the row's place in it
         * ([NativeHandOverPlan.sliced]), in the order of the places: each waits for its row, once.
         */
        private val aheadAsks = ArrayList<Pair<Int, Ask>>()

        /** Of [aheadAsks], each ask: one the peer asks for again waits once. */
        private val aheadOf = HashSet<Ask>()

        /** Of [aheadAsks], those that were kept asks: they stay among [keptAsks], and count with them. */
        private val aheadKept = HashSet<Ask>()

        /**
         * A hand-over is asked for: with the peer's ends as they are now, and what it asked for.
         * A plan under way goes on; its next slices answer the asks. An ask that waits for a
         * planned row waits once. More than [asksLimit] asks that wait to be tried, or that came
         * so and wait for a planned row, end the session.
         */
        private suspend fun wantHandOver(out: SessionOut.HandOver) {
            out.peerEnds?.let { shown ->
                val before = peerEnds
                if (before == null) {
                    chainGraceMillis = ((now() - openedAt) * CHAIN_REPAIR_OPENINGS)
                        .coerceIn(PEER_REPAIR_GRACE_MILLIS, CHAIN_REPAIR_LIMIT_MILLIS)
                }
                if (before != null && before !== shown) {
                    peerMatchedLocalEnds = before == told?.view?.ends && before.statements == shown.statements
                    // A shared writer may lose access and discard history. Only a private
                    // writer's agreement can also outlive the current view on this connection.
                    if (peerMatchedLocalEnds && accountType.retainsWriterHistory) rememberCommonTips(before, shown)
                }
                peerEnds = shown
            }
            out.peerAsks.forEach { ask ->
                if (ask in aheadOf) return@forEach
                keptAsks -= ask
                keptToTry -= ask
                peerAsks += ask
            }
            wanted = true
            if (peerAsks.size + aheadOf.size - aheadKept.size > asksLimit) handle(session.end(CloseWhy.Limit))
        }

        /**
         * On an open private session we can already have proof of the old tip. Store only
         * a tip the writer and this device both showed on that writer's chain. A live
         * writer retains its headers. Neither this evidence nor a stop survives reconnect.
         */
        private fun rememberCommonTips(
            before: Ends,
            shown: Ends,
        ) {
            for ((chain, tips) in before.chains) {
                if (chain.device != peer) continue
                val common = tips.singleOrNull()
                val next = shown.chains[chain]?.singleOrNull()
                if (common != null && next != null && common != next) peerHas.addStop(common)
            }
        }

        /** The account's state changed: every kept ask is tried once more, but those that wait for a row. */
        private fun keptAsksAgain() {
            keptToTry.clear()
            keptAsks.filterTo(keptToTry) { it !in aheadKept }
        }

        /**
         * Of [aheadAsks], those whose row's place is below [sliced], which go from it: each is
         * answered, or tried again by [askAgain].
         */
        private fun aheadAsksDue(sliced: Int): List<Ask> {
            val count = aheadAsks.indexOfFirst { it.first >= sliced }.let { if (it < 0) aheadAsks.size else it }
            val due = aheadAsks.subList(0, count)
            return due.map { it.second }.also { asks ->
                due.clear()
                aheadOf.removeAll(asks.toSet())
            }
        }

        /** The plan under way is dropped or made again: the asks that waited for its rows are tried again. */
        private fun aheadAsksBack() {
            val asks = aheadAsks.map { it.second }
            aheadAsks.clear()
            aheadOf.clear()
            askAgain(asks)
        }

        /**
         * [asks], which waited for a planned row that did not answer them, are tried again where
         * they came from: a kept ask once more, in its place among the kept; the rest among the
         * fresh, which they were counted with.
         */
        private fun askAgain(asks: List<Ask>) {
            asks.forEach { ask ->
                if (aheadKept.remove(ask)) {
                    keptToTry += ask
                } else {
                    peerAsks += ask
                }
            }
        }

        /**
         * The rows [due] waited for went: [back], which they did not answer, are tried again
         * ([askAgain]); the rest were answered, and are kept no more.
         */
        private fun rowsWent(
            due: List<Ask>,
            back: List<Ask>,
        ) {
            askAgain(back)
            val answered = due.toSet() - back.toSet()
            aheadKept.removeAll(answered)
            keptAsks.removeAll(answered)
        }

        /**
         * A slice is due: a plan is under way or wanted, asks wait that no slice tried, or kept
         * asks that no slice tried since the state last changed.
         */
        private fun hasHandWork(): Boolean = when {
            end != null || me.closed.value != null -> false

            session.transport == null && formats != listOf(1uL) -> false

            wanted || peerAsks.isNotEmpty() || keptToTry.isNotEmpty() -> true

            plan == null -> false

            // Allow just one unconfirmed repair slice in the writer. Written wakes
            // us on drain. A new comparison or explicit request never waits here.
            else -> plan?.plan?.repairingChains != true || givenEntries.isEmpty() || me.backlog == 0L
        }

        /** Commit the make transaction before giving any frames to the writer, in the same lock hold. */
        private suspend fun handSlice() {
            observer.beforeSend(accountId, peer)
            val previous = plan
            val rest = locked { database ->
                if (me.closed.value != null) return@locked emptyList()
                val day = intakeDay(clock.now())
                val made = database.transactionWithResult<PreparedSlice?> {
                    makeSlice(database, day, this)
                } ?: return@locked null
                // A newer stream can close this one without taking the account lock.
                if (me.closed.value != null) return@locked emptyList()
                giveSlice(database, made, day)
            }
            if (me.closed.value != null) return
            if (rest == null) {
                end = NativeSessionEnd.NoAccount
                return
            }
            val current = checkNotNull(plan)
            if (current !== previous) observer.planned(accountId, peer, current)
            // Keep a finished plan while asks wait to be tried.
            if (!current.hasMore && peerAsks.isEmpty() && keptToTry.isEmpty()) plan = null
            handle(rest)
            endWhereSpent()
        }

        /** A new header can invalidate repair without changing the statement basis or state number. */
        private fun planForTurn(
            database: Database,
            store: NativeAccountStore,
        ): NativeHandOverPlan? =
            plan?.takeUnless { wanted && it.plan.repairChanged(checkNotNull(told).view.ends, peerEnds) }
                ?.takeIf { handing.isCurrent(store, it) }
                ?: newPlan(database, store)

        /** Revalidate between turns and try fresh asks first, then those kept for a change of state. */
        private fun makeSlice(
            database: Database,
            day: Long,
            transaction: TransactionCallbacks,
        ): PreparedSlice? = handing.storeOf(database, accountId, transaction)?.let { makeSlice(database, day, it) }

        private fun makeSlice(
            database: Database,
            day: Long,
            store: NativeAccountStore,
        ): PreparedSlice? {
            val current = planForTurn(database, store) ?: return null
            if (current !== plan) aheadAsksBack()
            val budget = if (accountType.countsIntake && (peerAsks.isNotEmpty() || keptToTry.isNotEmpty())) {
                readIntake(database, day, store)
            } else {
                null
            }
            val left = budget?.let { intake ->
                answersAgainst(store.statements(), peer)?.let { intake.left(it, IntakeKind.Answers) }
            } ?: Long.MAX_VALUE
            if (left == 0L) {
                peerAsks.clear()
                // Those that wait for a planned row stay with it.
                keptAsks.retainAll(aheadKept)
                keptToTry.clear()
            }
            val fresh = peerAsks.take(NATIVE_SLICE_ASKS)
            val kept = keptToTry.take(NATIVE_SLICE_ASKS - fresh.size)
            return handing.slice(
                database,
                store,
                current,
                rowLimit,
                fresh + kept,
                peerHas,
                answersLeft = left,
                askRoom = session.askRoom(current.plan.lacking),
                paddedBytes = openingTargets.getOrNull(rowSlices),
                formats = session.peerFormats,
                // Every ask the peer sent that waits, past this slice's page too: what it asked for is not spared.
                pending = peerAsks.asSequence() + keptAsks.asSequence(),
            )?.let { slice ->
                // Compute the debit before queuing. Persist it only if the slice goes.
                if (budget != null && slice.answerBytes > 0) check(budget.answer(peer, slice.answerBytes))
                PreparedSlice(current, slice, fresh, kept, budget?.charges.orEmpty())
            }
        }

        /**
         * More of the hand-over follows the slice of [current] that tried [fresh] and [kept]: a
         * slice of the plan, one more plan, or asks left to try, [back] among them.
         */
        private fun moreFollows(
            current: NativeHandOverPlan,
            fresh: List<Ask>,
            kept: List<Ask>,
            back: List<Ask>,
        ): Boolean = current.hasMore || current.plan.deferredRepair || wanted ||
            peerAsks.size > fresh.size || keptToTry.size > kept.size ||
            back.isNotEmpty()

        /**
         * [ask] waits for the planned row at [place] to go, once; [kept] where it was a kept ask,
         * which stays among the kept, now the newest.
         */
        private fun waitAhead(
            place: Int,
            ask: Ask,
            kept: Boolean,
        ) {
            if (aheadOf.add(ask)) {
                if (kept) aheadKept += ask
                val at = aheadAsks.binarySearch { it.first.compareTo(place) }.let { if (it < 0) -it - 1 else it }
                aheadAsks.add(at, place to ask)
            }
            if (ask in aheadKept) keptAsks += ask
        }

        /** What answers [ask] went to the peer already: the header as a row, the payload, or the statement. */
        private fun recorded(ask: Ask): Boolean = when (ask.kind) {
            AskKind.Header -> peerHas.hasRow(ask.entry)
            AskKind.Payload -> peerHas.hasPayload(ask.entry)
            AskKind.Statement -> peerHas.hasStatement(ask.entry)
        }

        /**
         * A slice given to the stream tried [fresh], which no slice tried before, and [kept],
         * kept asks it tried once more since the state changed: those it answered are forgotten,
         * those a later slice's row answers wait with the plan, kept ones among the kept still,
         * and the rest are kept, at most [keptLimit], the oldest going.
         */
        private fun tried(
            fresh: List<Ask>,
            kept: List<Ask>,
            slice: NativeHandOverMade,
        ) {
            val retried = kept.toSet()
            peerAsks.removeAll(fresh.toSet())
            keptToTry.removeAll(retried)
            (fresh + kept).forEach { ask ->
                keptAsks -= ask
                val place = slice.ahead[ask]
                when {
                    ask in slice.answered -> Unit
                    place != null -> waitAhead(place, ask, kept = ask in retried)
                    else -> keptAsks += ask
                }
            }
            keepNoMore()
            me.mostKept.update { maxOf(it, keptAsks.size + aheadKept.count { ask -> ask !in keptAsks }) }
        }

        /**
         * At most [keptLimit] kept asks, those that wait for a planned row among them: the oldest
         * go, also from where they wait.
         */
        private fun keepNoMore() {
            if (keptAsks.size <= keptLimit) return
            val gone = HashSet<Ask>()
            while (keptAsks.size > keptLimit) {
                val oldest = keptAsks.first()
                keptAsks -= oldest
                keptToTry -= oldest
                if (aheadKept.remove(oldest)) gone += oldest
            }
            if (gone.isEmpty()) return
            aheadOf.removeAll(gone)
            aheadAsks.removeAll { it.second in gone }
        }

        /** Queue without waiting for the writer. Only a slice given to this peer spends its share. */
        private fun giveSlice(
            database: Database,
            made: PreparedSlice,
            day: Long,
        ): List<SessionOut> {
            val current = made.plan
            val slice = made.slice
            if (current !== plan) {
                plan = current
                wanted = false
                peerRepairDeadline = if (current.plan.deferredRepair) {
                    val grace = if (current.plan.deferredPeerChains) chainGraceMillis else PEER_REPAIR_GRACE_MILLIS
                    minOf(peerRepairDeadline ?: Long.MAX_VALUE, now() + grace)
                } else {
                    null
                }
            }
            val due = aheadAsksDue(current.sliced)
            val back = due.filterNot { recorded(it) || slice.carries(it) }
            val more = moreFollows(current, made.fresh, made.kept, back)
            blobWentLast = false
            val outs = session.send(slice.bundles, slice.lacking, slice.peerShowsMore, more, now(), slice.owners)
            outs.filterIsInstance<SessionOut.Send>().forEach { send ->
                give(send.frames, accountData = send.message.carriesAccountData())
                gave(send, slice.stateNumber, slice.stateNumber)
            }
            // The session may send only a Bye, or a replacement may have closed it.
            val rest = outs.filter { it !is SessionOut.Send }
            if (session.closedWhy != null || me.closed.value != null) return rest
            current.handed(slice, peerHas)
            if (slice.ids.entries.any { it in slice.planned }) rowSlices++
            handedGiven(slice)
            if (made.charges.isNotEmpty()) {
                database.transaction { NativeIntakeStore(database, accountId).add(day, made.charges) }
            }
            if (me.closed.value == null) {
                val at = clock.now().toEpochMilliseconds()
                statementAsks.asked(accountId, peer, slice.statementAsks, current.signers, at)
                slice.lastAsk?.let { last -> askedTo.update { it + ((accountId to peer) to last) } }
                fullPlan = current.takeIf { it.asksLeft > 0 }
                rowsWent(due, back)
                tried(made.fresh, made.kept, slice)
            }
            return rest
        }

        /** What slices gave the writer, which it may not have written: statements, and entries as rows or by id. */
        private val givenStatements = LinkedHashSet<Id>()
        private val givenEntries = LinkedHashSet<Id>()

        /** [slice] was given to the writer: its rows go once it was written. */
        private fun handedGiven(slice: NativeHandOverMade) {
            val ids = slice.ids
            if (ids.statements.isEmpty() && ids.entries.isEmpty() && ids.named.isEmpty()) return
            givenStatements += ids.statements
            givenEntries += ids.entries
            givenEntries += ids.named
            armWritten()
        }

        /** The writer posts [Event.Written] once it wrote all that was given; at once where it did already. */
        private fun armWritten() {
            me.handedWaiting.value = true
            me.wakeWhereWritten()
        }

        /**
         * Every frame given was written, as far as the writer saw: where it still is, the rows of
         * what the slices gave go, under the lock; else the writer is asked again. A session that
         * ends before that keeps them.
         */
        private suspend fun written() {
            if (givenStatements.isEmpty() && givenEntries.isEmpty()) return
            if (me.backlog != 0L) {
                armWritten()
                return
            }
            val ids = NativeOutboxIds(givenStatements.toList(), givenEntries.toList())
            givenStatements.clear()
            givenEntries.clear()
            locked { database -> database.transaction { handing.handedOn(database, accountId, peer, ids) } }
        }

        /** A plan of the state now, against the peer's last ends, inside the caller's transaction. */
        private fun newPlan(
            database: Database,
            store: NativeAccountStore,
        ): NativeHandOverPlan? {
            val plan = handing.plan(
                database,
                accountId,
                peer,
                peerEnds,
                session.asksSent,
                peerHas,
                session.waiting,
                statementAsks,
                clock.now().toEpochMilliseconds(),
                askedTo.value[accountId to peer],
                // With none sent the peer while the app runs, from a random place: a restart
                // does not ask for the same page again.
                askStart = random.nextInt(),
                previous = told,
                deferPeerRepair = peerRepairDeadline?.let { it <= now() } != true,
                peerMatchedLocalEnds = peerMatchedLocalEnds,
                startSmall = openingTargets.isNotEmpty() && rowSlices == 0,
                store = store,
            )
            // What the peer's ends show it holds is not left to it in the mailbox.
            peerEnds?.let { ends ->
                plan?.let { handing.dropShownHeld(database, store, peer, ends, it, givenStatements + givenEntries) }
            }
            return plan
        }
    }
}
