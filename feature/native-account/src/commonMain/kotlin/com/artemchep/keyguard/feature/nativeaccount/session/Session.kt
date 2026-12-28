@file:Suppress("ReturnCount") // Each message, and each limit of the session, ends what is done with it.

package com.artemchep.keyguard.feature.nativeaccount.session

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.FORMAT_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameJoiner
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.Parts
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionRead
import com.artemchep.keyguard.feature.nativeaccount.codec.TRANSPORT_VERSIONS
import com.artemchep.keyguard.feature.nativeaccount.codec.inFormats
import com.artemchep.keyguard.feature.nativeaccount.give.BUNDLE_PARTS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.SESSION_SUITE
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProfiles

// A session after its handshake, as a state machine with no I/O: the app keeps one for each
// stream, hands it what arrived, what changed and the time, and does what it says.

/** The most parts of an Ends message a session joins (the app's choice: 64 MiB of ends). */
const val ENDS_PARTS_LIMIT: Int = 64

/** The most objects of a peer's bundles a session lets the device refuse before it ends (the app's choice). */
const val REFUSED_LIMIT: Int = 256

/** The most blob asks of a peer a session keeps unanswered (the app's choice). */
const val BLOB_ASKS_LIMIT: Int = 16

/**
 * The most asks a session keeps outstanding (the app's choice): what this device asked the peer
 * for and still lacks. A peer whose entries name more than this makes the session end.
 */
const val ASKS_LIMIT: Int = 65_536

/** A session ends after this long without a message from the peer, in the units of the time handed in. */
const val IDLE_LIMIT_MILLIS: Long = 5 * 60 * 1000L

/**
 * A session is not settled while an ask of its own that is still open was sent less than this
 * long ago (the app's choice): the answer may be on its way. A peer that does not hold what is
 * asked sends nothing, so it settles once this passed.
 */
const val ASK_GRACE_MILLIS: Long = 2_000L

/** Why a session ended. The code goes in a Bye, for the log. */
enum class CloseWhy {
    /** The peer said Bye. */
    PeerBye,

    /**
     * No version in common: no transport version, or no format the peer
     * reads that this build writes. Two builds that cannot speak; it is no fault of the peer,
     * and counts against nobody.
     */
    NoTransport,

    /** The peer is no longer an active device by this device's state. */
    Removed,

    /**
     * A message of a known type whose bytes are not its layout, or a part of ends or of a bundle
     * that does not join the parts before it: a person's count or digest that differs.
     */
    Malformed,

    /** The frames break the framing: another stream's, a fifth message under way, a message too large. */
    Framing,

    /** The peer broke a limit of the session: too many parts or asks. */
    Limit,

    /** Blob data nobody asked for. */
    Unasked,

    /** The peer keeps sending what the device refuses. */
    Refused,

    /** Nothing from the peer for too long. */
    Idle,

    /** The session gave way to a waiting peer. */
    Turn,

    /** A message out of turn: anything before Hello, or a second Hello. */
    Protocol,
    ;

    /** The code that goes in a Bye: its place in this list, which is fixed. */
    val code: ULong get() = ordinal.toULong()
}

/**
 * What the account says to a session, made under the lock by `give` for this peer.
 *
 * @property peerActive the peer is an active device by this device's state (`give.PeerView`).
 * @property ends this device's ends toward the peer (`give.endsToward`).
 * @property digest their digest (`codec.Ends.digest`).
 */
data class SessionView(
    val peerActive: Boolean,
    val ends: Ends,
    val digest: PublicBytes,
)

/** What a session tells the app to do, in order. */
sealed interface SessionOut {
    /** Send [frames], the frames of [message], on the stream. */
    class Send(
        val message: SessionMessage,
        val frames: List<ByteArray>,
    ) : SessionOut {
        override fun toString(): String = "Send(${message::class.simpleName})"
    }

    /**
     * A bundle arrived whole: read its objects, judge them under the lock (`give.takeStatements`
     * and `give.takeBundle`, with this peer as the giver and [asked] the headers the device asked
     * it for), and call [Session.judged] with the state after it and the count refused.
     */
    data class Judge(
        val bundle: Bundle,
        val asked: Set<Ask>,
    ) : SessionOut

    /**
     * Make what this device hands the peer under the lock (`give.handOver` with these, then
     * `give.toBundles`), and give it to [Session.send] while its basis is still the state.
     * [peerEnds] is null while the peer's ends are not known: then it answers [peerAsks] alone.
     * Read [Session.asksSent] and [Session.waiting] when planning, after judging any bundle
     * that came with these asks.
     */
    data class HandOver(
        val peerEnds: Ends?,
        val peerAsks: List<Ask>,
    ) : SessionOut

    /** The peer asks for a range of a blob: answer with [Session.sendBlob] or [Session.sendBlobNone]. */
    data class BlobAsked(
        val blob: Id,
        val transfer: PublicBytes,
        val from: ULong,
        val length: ULong,
    ) : SessionOut

    /** A piece of a blob this device asked for. Its id and its pieces are the app's to check. */
    data class BlobPiece(
        val transfer: PublicBytes,
        val from: ULong,
        val bytes: PublicBytes,
    ) : SessionOut

    /** The peer does not hold the blob of [transfer], or may not give it. */
    data class BlobUnavailable(val transfer: PublicBytes) : SessionOut

    /** Close the stream. Nothing more is sent. */
    data class Close(val why: CloseWhy) : SessionOut
}

/**
 * One session with one peer after its handshake. It holds no account and
 * no I/O: the app gives it what arrived ([receive]), what changed ([stateChanged]), what it made
 * ([send]), a blob's bytes ([sendBlob]) and the time, and does what each call answers.
 *
 * - Each side's first message is Hello: the transport versions, the format versions, the digest
 *   of its ends. The two use the highest transport version both list; with none in common, or
 *   where the peer reads none of the formats this build writes, it sends Bye and closes
 *   ([CloseWhy.NoTransport]): two builds that cannot speak, no fault of the peer's, which counts
 *   against nobody. It hands the peer no object in a format the peer's Hello does not list.
 * - An object the peer hands that this build cannot read waits: the app
 *   tells [judged] its id, and the session neither waits for it to settle nor asks for it again.
 * - Where the digests differ each sends its Ends. On the peer's Ends, or on equal digests, it
 *   asks the app for what to hand over: with equal ends that is the asks alone, since equal
 *   ends do not show that nothing is missing. Each bundle that arrives
 *   whole it hands the app to judge. After a change of the state it sends its Ends again where
 *   they changed, and asks for a hand-over again: the two go on until neither has anything the
 *   other may be given, nor anything to ask that it has not asked in this session.
 * - Blob ask, data and none: data is taken only for a transfer this device asked for, at the
 *   next offset of its range; anything else ends the session.
 * - **A removal acts at once**: once the state says the peer is not active,
 *   it closes and sends nothing more, not even Bye.
 * - A message that is not its layout, a part that does not join the parts before it, frames
 *   that break the framing, a limit broken, or a peer that keeps sending what is refused, end
 *   the session.
 *
 * Memory is bounded: at most [BUNDLE_PARTS_LIMIT] parts of a bundle and [ENDS_PARTS_LIMIT] of
 * ends are joined, the frame joiner holds at most four messages, and at most [ASKS_LIMIT] asks
 * are kept.
 */
@Suppress("TooManyFunctions") // One function for each input of the machine, and one for each message.
class Session(
    transports: List<ULong> = TRANSPORT_VERSIONS,
    private val formats: List<ULong> = listOf(FORMAT_VERSION),
    private val askGraceMillis: Long = ASK_GRACE_MILLIS,
    primitives: Primitives,
    private val naming: BundleNaming = BundleNaming.of(primitives),
) {
    // Format 1 stores only objects its reader accepted. Hello establishes that the peer reads them.
    // A build advertising another format still needs to filter each object.
    private val onlyFormatOne = formats.singleOrNull() == 1uL && FORMAT_VERSION == 1uL

    /** What a name record or a recovery box is remembered by: the hash ids are made with, over its bytes. */
    private val recordKey: (PublicBytes) -> RecordKey = { record ->
        val bytes = record.toByteArray()
        RecordKey(bytes.size, PublicBytes(primitives.hash(Labels.NAME, bytes)))
    }

    /** Of [transports], those the codec implements (the transport versions its build speaks). */
    private val transports = transports.filter { it in TRANSPORT_VERSIONS }.distinct()

    /**
     * The transport version the two sides agreed on in their Hellos: the highest both list;
     * null before the peer's Hello, or where there was none in common, or no format either.
     * Every message is read and written as this version, of which the codec has one.
     */
    var transport: ULong? = null
        private set

    private val writer = FrameWriter()
    private val joiner = FrameJoiner()

    private var view: SessionView? = null
    private var closed: CloseWhy? = null
    private var helloReceived = false
    private var peerEnds: Ends? = null
    private var lastSentEnds: Ends? = null

    private var endsJoined: Ends? = null
    private var endsParts = 0
    private var bundleJoined: Bundle? = null
    private var bundleParts = 0

    /** Open asks in first-send order. Repeating an ask does not restart its grace. */
    private val askedAt = LinkedHashMap<Ask, Long>()

    /** Every ask this device sent the peer in this session, answered or not. */
    private val everAsked = HashSet<Ask>()

    /** The latest time handed in. */
    private var now = 0L
    private var refused = 0
    private var lastHeard = 0L

    /** The bundles handed to the app to judge and not yet [judged]. */
    private var judging = 0

    /** A hand-over was requested or the last slice said more would follow. */
    private var handOverPending = false

    /** Whether the peer showed something we lacked at the last [send]. */
    private var peerShowsMore = true

    /** The format versions the peer reads, as its Hello lists them; null before it. */
    var peerFormats: List<ULong>? = null
        private set

    var peerProfiles: List<Int>? = null
        private set

    /** The objects the peer handed in this session that waited on this device ([judged]). */
    private val waited = HashSet<Id>()

    /**
     * The names, icons and recovery boxes that went either way in this session, by a digest of
     * their bytes ([RecordKey]), not their bytes: one the peer handed does not go back to it, and
     * one this device sent goes once. A record that waits on this device costs its giver nothing,
     * so its bytes are not kept past the bundle that brought it; [recordsRemembered] counts them.
     */
    private val namesSent = HashSet<RecordKey>()
    private val iconsSent = HashSet<RecordKey>()
    private val boxesSent = HashSet<RecordKey>()

    private val myTransfers = HashMap<PublicBytes, Transfer>()
    private val theirTransfers = HashSet<PublicBytes>()

    /** How this session ended; null while it is open. */
    val closedWhy: CloseWhy? get() = closed

    /** The asks this device sent the peer in this session and still lacks: each is sent once. */
    val asksSent: Set<Ask> get() = askedAt.keys

    /** Every ask this device sent the peer in this session, answered or not. */
    val asksEverSent: Set<Ask> get() = everAsked

    /**
     * How many asks it did not send before a [send] with [lacking] may carry: [ASKS_LIMIT] less
     * those sent before that are still lacked, which stay open. One with more ends the session.
     */
    fun askRoom(lacking: Collection<Ask>): Int {
        val still = lacking as? Set<Ask> ?: lacking.toHashSet()
        return ASKS_LIMIT - asksSent.count { it in still }
    }

    /** The objects that [judged] reported as waiting, for the next hand-over plan. */
    val waiting: Set<Id> get() = waited.toSet()

    /**
     * `true` where an object of [format] goes to the peer: its Hello lists that format, or it has
     * not come yet ([send] filters by the formats the peer reads). What [send] leaves out of a
     * hand-over went nowhere: the app records as handed only what does go.
     */
    fun peerReads(format: ULong): Boolean = peerFormats?.let { format in it } ?: true

    /** How many name, icon and recovery records the session remembers: the app counts them in its bound. */
    val recordsRemembered: Int get() = namesSent.size + iconsSent.size + boxesSent.size

    /** The earliest unexpired deadline among open asks, or null if none are within grace. */
    val graceEndsAt: Long?
        get() {
            // [now] never goes backwards, so the first unexpired ask also expires first.
            for (sent in askedAt.values) {
                val end = sent + askGraceMillis
                if (end > now) return end
            }
            return null
        }

    /**
     * `true` while, as far as this side can tell, neither side has anything more for the other;
     * read after each call. All of these hold:
     *
     * - the session is open, the peer's Hello came and its ends are known;
     * - no part of a bundle or of the peer's ends waits for the rest, and the frame joiner
     *   holds no part of a message, nor a whole one that waits behind an earlier one;
     * - every bundle handed to the app to judge was [judged];
     * - every hand-over asked of the app was answered by a [send] after it, and the last
     *   [send] did not say that more of its hand-over follows;
     * - and the two sides' ends are equal; or the last [send] was made against the peer's ends
     *   as they are now and this device's state as it is now, and the peer's ends named
     *   nothing this device does not hold (`peerShowsMore`): it handed the peer all it lacks,
     *   and the peer has nothing for it.
     *
     * - and no ask of its own that is still open was sent less than [ASK_GRACE_MILLIS] before
     *   the latest time handed in: its answer may be on its way.
     *
     * The giver hears no answer to its last bundle: a peer whose ends then equal the giver's
     * sends nothing more. So in the last case the peer may still be
     * judging what was sent. An open ask counts only within its grace: a peer that does not
     * hold what is asked sends nothing.
     */
    val settled: Boolean
        get() {
            val peer = peerEnds
            val mine = view?.ends
            return closed == null && helloReceived && peer != null && mine != null &&
                bundleJoined == null && endsJoined == null && !joiner.isHolding && judging == 0 &&
                !handOverPending && graceEndsAt == null && (peer == mine || !peerShowsMore)
        }

    /** Opens the session with [view] at [now]: Hello. */
    fun open(
        view: SessionView,
        now: Long,
    ): List<SessionOut> {
        lastHeard = now
        this.now = maxOf(this.now, now)
        this.view = view
        if (!view.peerActive) return close(CloseWhy.Removed, bye = false)
        val profiles = SessionProfiles.Current.allowed.takeUnless { it.singleOrNull() == SESSION_SUITE }
        return listOf(send(SessionMessage.Hello(transports, formats, view.digest, profiles)))
    }

    /** A frame arrived at [now]. */
    fun receiveFrame(
        frame: ByteArray,
        now: Long,
    ): List<SessionOut> {
        if (closed != null) return emptyList()
        lastHeard = now
        this.now = maxOf(this.now, now)
        return when (val joined = joiner.accept(frame)) {
            Joined.More -> emptyList()

            is Joined.Refused -> close(CloseWhy.Framing, bye = true)

            is Joined.Message -> joined.messages.flatMap { message ->
                if (closed != null) return@flatMap emptyList()
                when (val read = SessionMessages.read(message, naming)) {
                    is SessionRead.Ok -> receive(read.message)
                    is SessionRead.Skipped -> emptyList()
                    is SessionRead.Refused -> close(CloseWhy.Malformed, bye = true)
                }
            }
        }
    }

    /** A message arrived, already joined from its frames and read. */
    fun receive(message: SessionMessage): List<SessionOut> {
        if (closed != null) return emptyList()
        if (!helloReceived && message !is SessionMessage.Hello) return close(CloseWhy.Protocol, bye = true)
        return when (message) {
            is SessionMessage.Hello -> hello(message)
            is SessionMessage.EndsPart -> ends(message)
            is SessionMessage.BundlePart -> bundle(message)
            is SessionMessage.BlobAsk -> blobAsk(message)
            is SessionMessage.BlobData -> blobData(message)
            is SessionMessage.BlobNone -> blobNone(message)
            is SessionMessage.Bye -> close(CloseWhy.PeerBye, bye = false)
        }
    }

    /**
     * The account's state changed (something taken or written, or a removal taken): [view] is
     * the state now. A peer that is no longer active closes the session before anything more is
     * sent. Otherwise this device's Ends go again where they changed, and a hand-over is asked
     * for where the peer's ends are known.
     */
    fun stateChanged(view: SessionView): List<SessionOut> {
        if (closed != null) return emptyList()
        this.view = view
        if (!view.peerActive) return close(CloseWhy.Removed, bye = false)
        if (!helloReceived) return emptyList()
        val out = mutableListOf<SessionOut>()
        val inSync = peerEnds == view.ends
        if (view.ends != lastSentEnds && !inSync) out += sendEnds(view.ends)
        // Asked for even where the ends are equal: they do not show that nothing is missing.
        peerEnds?.let { out += handOver(it, emptyList()) }
        return out
    }

    /**
     * What the app made of a [SessionOut.HandOver]: its bundles, sent in parts, and [lacking],
     * every ask the device would make of the peer now (`give.HandOver.lacking`). Of the asks
     * sent before, the session keeps only those still lacked: what was answered, or is lacked
     * no more, it forgets. Asks beyond [ASKS_LIMIT] outstanding end the session: the app sends
     * no more than [askRoom] leaves. Nothing is
     * sent to a peer that is not active by the last state the session was told.
     * [peerShowsMore] is `give.HandOver.peerShowsMore`: the peer's ends name something this
     * device does not hold, so that the peer may still give it something ([settled]).
     *
     * A hand-over may be sent in slices: [more] says that more of it follows, in a later
     * [send]. The session is not [settled] until a [send] says no more follows, which the app
     * gives only for a hand-over made against the peer's ends as they are then.
     *
     * [now] is the time it is sent at, by which the grace of the asks it sends runs
     * ([settled]); the latest time handed in by default.
     */
    fun send(
        bundles: List<Bundle>,
        lacking: Collection<Ask>,
        peerShowsMore: Boolean = true,
        more: Boolean = false,
        now: Long = this.now,
        owners: Map<PublicBytes, ULong> = emptyMap(),
    ): List<SessionOut> {
        if (closed != null) return emptyList()
        this.now = maxOf(this.now, now)
        askedAt.keys.retainAll(lacking.toHashSet())
        if (view?.peerActive != true) return close(CloseWhy.Removed, bye = false)
        // Made from the state and the peer's ends as they are now: it answers every hand-over
        // asked for before it (the app makes each from the state it reads then).
        handOverPending = more
        this.peerShowsMore = peerShowsMore
        // Send only formats the peer reads, each name, icon or recovery box once per session.
        val filter = peerFormats.takeUnless { onlyFormatOne }
        val sending = bundles
            .map { offered ->
                val bundle = filter?.let { offered.inFormats(it, owners) } ?: offered
                bundle.copy(
                    names = bundle.names.filter { namesSent.add(recordKey(it)) },
                    icons = bundle.icons.filter { iconsSent.add(recordKey(it)) },
                    boxes = bundle.boxes.filter { boxesSent.add(recordKey(it)) },
                )
            }
            .filter { !it.isEmpty() }
        val asks = sending.flatMapTo(HashSet()) { it.asks }
        if (askedAt.size + asks.count { it !in askedAt } > ASKS_LIMIT) return close(CloseWhy.Limit, bye = true)
        asks.forEach { ask -> askedAt.getOrPut(ask) { this.now } }
        everAsked += asks
        return sending.flatMap { bundle -> Parts.bundle(bundle).map(::send) }
    }

    /**
     * The app judged a bundle of the peer's: [view] is the state after it, and [refused] of its
     * objects were refused. A removal is looked at first: a peer the judgment removed is closed
     * on with nothing more sent, not even Bye. Then a peer that keeps sending what is refused
     * ends the session; else it goes on as [stateChanged] does.
     *
     * [waiting] are the ids of the objects of the bundle that waited (of a later format, or with a
     * field this build does not know that is needed): not stored, not refused, counted against
     * nobody. Later hand-overs skip them. The session keeps at most [ASKS_LIMIT] of them, as it keeps
     * its asks: a peer that hands more than that, which this device can never take, ends the session
     * ([CloseWhy.Limit]), so that the session neither waits for one it forgot nor asks for it again.
     * A new session starts from the ends, and asks each once.
     */
    fun judged(
        view: SessionView,
        refused: Int,
        waiting: Set<Id> = emptySet(),
    ): List<SessionOut> {
        if (closed != null) return emptyList()
        this.view = view
        if (judging > 0) judging -= 1
        if (!view.peerActive) return close(CloseWhy.Removed, bye = false)
        // Bounded as the asks are: a peer cannot make the session keep more.
        if (waited.size + waiting.count { it !in waited } > ASKS_LIMIT) return close(CloseWhy.Limit, bye = true)
        waited += waiting
        this.refused += refused
        if (this.refused > REFUSED_LIMIT) return close(CloseWhy.Refused, bye = true)
        return stateChanged(view)
    }

    /**
     * The blob asks this device sent the peer that are still open: neither their last bytes nor a
     * "none" came. The peer keeps at most [BLOB_ASKS_LIMIT] of them, and ends the session at one
     * more: the app asks for no more while that many are open ([askBlob]).
     */
    val blobAsksOpen: Int get() = myTransfers.size

    /**
     * Asks the peer for [length] bytes from [from] of [blob], in the transfer [transfer]: 16
     * random bytes the app drew. Not while [BLOB_ASKS_LIMIT] asks are open ([blobAsksOpen]).
     */
    fun askBlob(
        blob: Id,
        transfer: PublicBytes,
        from: ULong,
        length: ULong,
    ): List<SessionOut> {
        if (closed != null) return emptyList()
        if (view?.peerActive != true) return close(CloseWhy.Removed, bye = false)
        myTransfers[transfer] = Transfer(next = from, end = from + length)
        return listOf(send(SessionMessage.BlobAsk(blob, transfer, from, length)))
    }

    /** The bytes from [from] of the blob the peer asked for in [transfer], which the app may give it. */
    fun sendBlob(
        transfer: PublicBytes,
        from: ULong,
        bytes: PublicBytes,
    ): List<SessionOut> {
        if (closed != null || transfer !in theirTransfers) return emptyList()
        if (view?.peerActive != true) return close(CloseWhy.Removed, bye = false)
        return listOf(send(SessionMessage.BlobData(transfer, from, bytes)))
    }

    /** The peer's ask [transfer] is done: all its bytes were sent. */
    fun blobSent(transfer: PublicBytes) {
        theirTransfers -= transfer
    }

    /** The device does not hold the blob of [transfer], or may not give it to the peer. */
    fun sendBlobNone(transfer: PublicBytes): List<SessionOut> {
        if (closed != null || !theirTransfers.remove(transfer)) return emptyList()
        if (view?.peerActive != true) return close(CloseWhy.Removed, bye = false)
        return listOf(send(SessionMessage.BlobNone(transfer)))
    }

    /** Advance ask grace and close a session silent for longer than [IDLE_LIMIT_MILLIS]. */
    fun tick(now: Long): List<SessionOut> {
        if (closed != null) return emptyList()
        this.now = maxOf(this.now, now)
        return if (now - lastHeard > IDLE_LIMIT_MILLIS) close(CloseWhy.Idle, bye = true) else emptyList()
    }

    /**
     * The app ends the session for [why]: a bound of its own that the peer's session broke,
     * such as the asks of the peer that wait to be tried. Bye goes to an active peer.
     */
    fun end(why: CloseWhy): List<SessionOut> = close(why, bye = true)

    // ------------------------------------------------------------------------ messages

    private fun hello(message: SessionMessage.Hello): List<SessionOut> {
        if (helloReceived) return close(CloseWhy.Protocol, bye = true)
        helloReceived = true
        val shared = message.sharedTransport(transports) ?: return close(CloseWhy.NoTransport, bye = true)
        // A peer that reads no format this build writes: nothing can pass either way. The format
        // names one end for two builds with no version in common, and it is that
        // one; nor is a transport agreed then.
        if (message.formats.none { it in formats }) return close(CloseWhy.NoTransport, bye = true)
        transport = shared
        peerFormats = message.formats
        peerProfiles = message.profiles
        val view = checkNotNull(view) { "A session is opened before a message arrives." }
        return if (message.digest == view.digest) {
            peerEnds = view.ends
            lastSentEnds = view.ends
            // Equal ends hand nothing over, but what this device lacks it asks for all the same.
            listOf(handOver(view.ends, emptyList()))
        } else {
            sendEnds(view.ends)
        }
    }

    private fun ends(message: SessionMessage.EndsPart): List<SessionOut> {
        endsParts += 1
        if (endsParts > ENDS_PARTS_LIMIT) return close(CloseWhy.Limit, bye = true)
        val before = endsJoined
        if (before != null && !before.joinsWith(message.ends)) return close(CloseWhy.Malformed, bye = true)
        val joined = before?.plus(message.ends) ?: message.ends
        if (message.more) {
            endsJoined = joined
            return emptyList()
        }
        endsJoined = null
        endsParts = 0
        peerEnds = joined
        return listOf(handOver(joined, emptyList()))
    }

    private fun bundle(message: SessionMessage.BundlePart): List<SessionOut> {
        bundleParts += 1
        if (bundleParts > BUNDLE_PARTS_LIMIT) return close(CloseWhy.Limit, bye = true)
        val before = bundleJoined
        if (before != null && !before.joinsWith(message.bundle)) return close(CloseWhy.Malformed, bye = true)
        val joined = before?.plus(message.bundle) ?: message.bundle
        if (message.more) {
            bundleJoined = joined
            return emptyList()
        }
        bundleJoined = null
        bundleParts = 0
        if (!joined.ends.isEmpty) peerEnds = joined.ends
        // Never echo a name, shared icon or recovery box.
        joined.names.forEach { namesSent += recordKey(it) }
        joined.icons.forEach { iconsSent += recordKey(it) }
        joined.boxes.forEach { boxesSent += recordKey(it) }
        judging += 1
        val out = mutableListOf<SessionOut>(SessionOut.Judge(joined, asksSent.toSet()))
        if (joined.asks.isNotEmpty()) out += handOver(peerEnds, joined.asks)
        return out
    }

    private fun blobAsk(message: SessionMessage.BlobAsk): List<SessionOut> {
        if (theirTransfers.size >= BLOB_ASKS_LIMIT || message.transfer in theirTransfers) {
            return close(CloseWhy.Limit, bye = true)
        }
        theirTransfers += message.transfer
        return listOf(SessionOut.BlobAsked(message.blob, message.transfer, message.from, message.length))
    }

    private fun blobData(message: SessionMessage.BlobData): List<SessionOut> {
        val transfer = myTransfers[message.transfer] ?: return close(CloseWhy.Unasked, bye = true)
        val size = message.bytes.size.toULong()
        if (message.from != transfer.next || size == 0uL || transfer.end - transfer.next < size) {
            return close(CloseWhy.Unasked, bye = true)
        }
        transfer.next += size
        if (transfer.next == transfer.end) myTransfers -= message.transfer
        return listOf(SessionOut.BlobPiece(message.transfer, message.from, message.bytes))
    }

    private fun blobNone(message: SessionMessage.BlobNone): List<SessionOut> {
        myTransfers.remove(message.transfer) ?: return close(CloseWhy.Unasked, bye = true)
        return listOf(SessionOut.BlobUnavailable(message.transfer))
    }

    // ------------------------------------------------------------------------ sending

    /** A hand-over asked of the app: the session is not settled until one is sent after it. */
    private fun handOver(
        peerEnds: Ends?,
        peerAsks: List<Ask>,
    ): SessionOut.HandOver {
        handOverPending = true
        return SessionOut.HandOver(peerEnds, peerAsks)
    }

    private fun sendEnds(ends: Ends): List<SessionOut> {
        lastSentEnds = ends
        return Parts.ends(ends).map(::send)
    }

    private fun send(message: SessionMessage): SessionOut.Send =
        SessionOut.Send(message, writer.frames(SessionMessages.write(message, naming)))

    private fun close(
        why: CloseWhy,
        bye: Boolean,
    ): List<SessionOut> {
        if (closed != null) return emptyList()
        val out = if (bye && view?.peerActive == true) listOf(send(SessionMessage.Bye(why.code))) else emptyList()
        closed = why
        endsJoined = null
        bundleJoined = null
        return out + SessionOut.Close(why)
    }

    private class Transfer(
        var next: ULong,
        val end: ULong,
    )
}

/**
 * A name, icon or recovery box as a session remembers it: its length and a digest of its
 * bytes, not the bytes. It keeps a record from going back to the peer that handed it, or going
 * twice, so two records must not share one: the digest is `H("name", bytes)` of the module's
 * primitives, the hash a name record's id is made with; a box has no id, and
 * the boxes are a set of their own.
 */
private data class RecordKey(
    val size: Int,
    val digest: PublicBytes,
)

private fun Bundle.isEmpty(): Boolean =
    entries.isEmpty() && statements.isEmpty() && payloads.isEmpty() && asks.isEmpty() && names.isEmpty() &&
        icons.isEmpty() && boxes.isEmpty()
