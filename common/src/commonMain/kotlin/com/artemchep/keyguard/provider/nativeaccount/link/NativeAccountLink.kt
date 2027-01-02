package com.artemchep.keyguard.provider.nativeaccount.link

import app.cash.sqldelight.Query
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.closeQuietly
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.service.connectivity.ConnectivityService
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.util.ReconnectBackoff
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.give.ROOMS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.give.RoomCandidates
import com.artemchep.keyguard.feature.nativeaccount.give.TURN_MILLIS
import com.artemchep.keyguard.feature.nativeaccount.give.roomTurn
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.provider.keyguard.session.PeerStreams
import com.artemchep.keyguard.provider.keyguard.session.confirmedByFirstMessage
import com.artemchep.keyguard.provider.keyguard.session.reconnectBeforeTurnExpires
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayHold
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.RelayHub
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudgets
import com.artemchep.keyguard.provider.keyguard.transport.RelayState
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeKeptPeersListener
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxLeave
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.cause
import com.artemchep.keyguard.provider.nativeaccount.sync.nativePeerConnection
import com.artemchep.keyguard.provider.nativeaccount.sync.nativeRelayError
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerConnector
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerRoom
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerStream
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Clock

private const val MILLIS_PER_SECOND = 1_000L

/**
 * The pauses and bounds of the links, each as linked devices have it unless it says otherwise;
 * the tests make them short.
 */
data class NativeLinkTimings(
    /** The longest pause between two tries of the device that starts the handshake. */
    val initiatorMaxRetryMs: Long = 15_000L,
    /** The other device listens again this soon after a try that failed. */
    val responderRetryMs: Long = 1_000L,
    /**
     * A newer stream of a peer must bring its first message within this long before it may
     * replace a running session: Noise KKhfs confirms the initiator only by that message.
     */
    val replacementFirstMessageMs: Long = 10_000L,
    /** How long a one-shot sync waits without evidence of an active transfer. */
    val exchangeDeadlineMs: Long = 45_000L,
    /** Allow another full frame at 16 kbit/s with room for jitter after the last progress. */
    val exchangeIdleMs: Long = 20_000L,
    /** Hard bound across all peers, mailbox work and extensions, even with continuous traffic. */
    val exchangeLimitMs: Long = 120_000L,
    /** How long a sync of one account waits for a peer to show up in its room. */
    val presenceGraceMs: Long = 3_000L,
    /**
     * How often the link fetches what other devices left this one in the mailbox, after the
     * round that runs once its connection to the relay has a ticket (the app's choice).
     */
    val mailboxPollMs: Long = 900_000L,
    /**
     * The share of [mailboxPollMs] each poll moves by, either way, at random (the app's
     * choice): the devices of a relay don't poll in step.
     */
    val mailboxPollJitter: Double = 0.2,
    /**
     * The longest a round waits, at random, after a connection that dropped is back (the app's
     * choice): the devices of a relay that restarted don't all list at once. A first
     * connection, and a round a sync asked for, wait for nothing.
     */
    val mailboxReconnectJitterMs: Long = 60_000L,
    /** The randomness of the waits above; a test's own. */
    val random: Random = Random.Default,
    /** How long a device waits with no session before this one leaves it items (the app's choice). */
    val leaveGraceMs: Long = NativeMailboxLeave.NATIVE_LEAVE_GRACE_MS,
    /** The first pause after a leave failed (the app's choice): it doubles up to [leaveRetryMaxMs]. */
    val leaveRetryMs: Long = NativeMailboxLeave.NATIVE_LEAVE_RETRY_MS,
    /** The longest pause after leaves that failed (the app's choice). */
    val leaveRetryMaxMs: Long = NativeMailboxLeave.NATIVE_LEAVE_RETRY_MAX_MS,
    /**
     * How long the link stays out of the relay's reach before a screen says so (the app's choice):
     * long enough for a network that changes, or a relay that restarts.
     */
    val outOfReachMs: Long = 30_000L,
    /** How often a peer that used up its own share today is looked at again, for the day to change. */
    val spentPollMs: Long = 60_000L,
    /** How a room waits between tries and polls, in milliseconds: the coroutine's delay; a test's own. */
    val pause: suspend (Long) -> Unit = { delay(it) },
)

/**
 * The link of one native account: a relay connection of its own, a room for each peer the
 * module names, a stream to each peer that is there, and the session driver on each stream,
 * again after every loss, until [run] is cancelled. The rules are the module's: which peers
 * get a room and in what order, what a room is called, who starts a handshake, what is sent
 * and taken. The link decides only when to try and when to stop.
 *
 * - **The peers** are read again whenever the state of the account changes: a device that is
 *   added gets a room; one that is no longer kept loses it at once, from inside the
 *   transaction that took its removal, and is not dialled again.
 * - **No more rooms than the relay lets one connection join** ([RelayHub.MAX_ROOMS_PER_SOCKET],
 *   or fewer if the relay says so). Past that limit the peers take rooms by turns, as the module
 *   says (`give.roomTurn`): the link remembers, in memory, since when it keeps each room, since
 *   when each has no session open, and when each peer that waits last had one, asks the rule
 *   whenever it reads its plan, and reads its plan again at the time the rule names, when a
 *   room's job ends by itself, and, past the limit, when a session ends. A room that gives way
 *   stops as the room of a peer no longer planned does. The peers that wait are reached by
 *   mailbox. The times are the link's clock ([clock]), read where the plan is applied: a wall
 *   clock set back makes the turns come later, and nothing else.
 * - **Each room** waits for the peer, connects, and hands the stream to [NativeSessions.run].
 *   The device the module names starts; the other side takes a newer stream of the peer in
 *   place of the running session. A session that goes through TURN moves to a new stream
 *   before its credentials run out. Pauses between tries are those of linked devices, and
 *   nothing is tried while there is no network.
 * - **The mailbox.** Where the account has another device, which may leave this one items or be
 *   left items by it, the link also holds its relay connection with no room
 *   ([KeyguardRelayConnector.hold]). Once the connection has a ticket and the relay offers queue
 *   slots, it runs a round of [NativeMailboxFetch], then one every
 *   [NativeLinkTimings.mailboxPollMs], and one again after each reconnect; one round at a time,
 *   cancelled with the link. Beside them, on the same connection, [NativeMailboxLeave] leaves
 *   what is due for the devices that are not online. Both wait for the relay's budget, which
 *   every link of the app spends together ([RelayQueueBudgets]). A relay without queue slots
 *   gets no round and is left nothing, and no word of it.
 */
@Suppress("LargeClass", "LongParameterList", "TooManyFunctions") // One link: its parts, and each step of a room.
class NativeAccountLink internal constructor(
    /** The local id of the account. */
    val accountId: String,
    private val db: VaultDatabaseManager,
    private val primitives: Primitives,
    private val sessions: NativeSessions,
    private val network: NativeLinkNetwork,
    private val transportFactory: KeyguardTransportFactory,
    private val cryptoGenerator: CryptoGenerator,
    private val cipherEncryptor: CipherEncryptor,
    private val connectivityService: ConnectivityService,
    private val clock: Clock,
    private val timings: NativeLinkTimings,
    private val mailbox: NativeMailboxFetch,
    private val leave: NativeMailboxLeave,
    /** The budget of each relay's queue requests, shared by every link: the leave and the rounds wait for it. */
    private val budgets: RelayQueueBudgets,
) {
    companion object {
        private const val TAG = "NativeLink"

        /** How often a sync checks for eligible peers and sessions that are not up yet. */
        private const val SETTLE_POLL_MS = 100L
    }

    /** What the link knows of one peer's room. */
    data class PeerRoom(
        /** The room's relay connection is in the room. */
        val joined: Boolean,
        /** The peer is in the room. */
        val present: Boolean,
        /** Why the room's last relay connection failed ([nativeRelayError]). */
        val error: RelayError? = null,
    )

    /** The relay connection the link holds with no room, and why the last one failed ([nativeRelayError]). */
    data class RelayStatus(
        val state: RelayHoldState,
        val error: RelayError?,
    )

    private val lock = SynchronizedObject()

    /**
     * Takes a newer stream of a peer in place of its session. With no closing signal: a room
     * stops only as its job is cancelled, which stops a take too, and a peer hands nothing over
     * before this device's Hello, which a stream not taken never got.
     */
    private val peerStreams = PeerStreams<Accepted>(
        close = { it.stream.close() },
        retryPause = { timings.pause(timings.responderRetryMs) },
    )

    /** A peer's room and the job that keeps it. */
    private class Serving(
        val peer: NativeLinkPeer,
        val job: Job,
        val since: Long,
        /** Since when no session is open in the room, in milliseconds of [clock]; null while one is. Under [lock]. */
        var quietSince: Long? = since,
    )

    /** Under [lock]. */
    private val serving = mutableMapOf<Id, Serving>()

    /** Grows with every removal taken: a plan read before one is read again. Under [lock]. */
    private var removals = 0L

    /** When the last room of each planned peer that waits ended, in milliseconds of [clock]. Under [lock]. */
    private val lastRoom = mutableMapOf<Id, Long>()

    /**
     * The peers whose room ended by itself, its session saying that no session follows, and when,
     * in milliseconds of [clock]: none gets a room again before the state of the account changes,
     * or, past the limit of rooms, before its hour of turns passed ([TURN_MILLIS]), or the link
     * starts anew. Under [lock].
     */
    private val stopped = mutableMapOf<Id, Long>()

    /** A time the rule of turns named to read the plan again at: a new one each time it names one. */
    private class Look(val at: Long)

    /** When to read the plan again for turns; null where nothing changes with time alone. */
    private val lookAt = MutableStateFlow<Look?>(null)

    /** A turn is due, a room job ended, or a session ended while crowded. None clears [stopped]. */
    private val wakes = MutableStateFlow(0L)

    /** The last plan named more candidates than places: the rule of turns looks at the sessions. Under [lock]. */
    private var crowded = false

    /**
     * Whether the applied plan has peers. Null until the first plan has been applied, and where a
     * run [broke] after a plan with none, until the next.
     */
    private val hasPeers = MutableStateFlow<Boolean?>(null)

    /** Whether the applied plan has a room; kept while a plan changes, and between two runs. */
    private val hasRooms = MutableStateFlow(false)

    /** Whether a run ended with an exception and no relay connection opened since. */
    private val broken = MutableStateFlow(false)

    private val roomsSink = MutableStateFlow<Map<Id, PeerRoom>>(emptyMap())

    /**
     * The peers whose last session ended with no version in common: a build
     * this one cannot speak with. An exchange does not wait for them ([awaitSettled]); only a
     * session whose Hellos agreed on a transport version takes a peer out again.
     */
    private val noTransport = MutableStateFlow<Map<Id, Id>>(emptyMap())

    /** Remote device to the local registration that observed the failed negotiation. */
    internal val incompatible: StateFlow<Map<Id, Id>> = noTransport.asStateFlow()

    /** Terminal size refusals on the currently held mailbox connection, if any. */
    internal val mailboxBlocks get() = leave.sizeBlocks(accountId)

    /** The rooms that run now, by peer, each time they change. */
    val rooms: StateFlow<Map<Id, PeerRoom>> = roomsSink.asStateFlow()

    /** The peers counted as of a build this one cannot speak with ([noTransport]). For a test. */
    internal val noTransportPeers: Set<Id> get() = noTransport.value.keys

    /** The most rooms of this link at once. */
    private val roomLimit = MutableStateFlow(minOf(ROOMS_LIMIT, RelayHub.MAX_ROOMS_PER_SOCKET))

    /** The peers whose rooms run now. */
    val peers: Set<Id> get() = synchronized(lock) { serving.keys.toSet() }

    /** Since when the room of [peer] runs, in milliseconds of the link's clock; null where none does. For a test. */
    internal fun roomSince(peer: Id): Long? = synchronized(lock) { serving[peer]?.since }

    private val mail = LinkMail()

    private val roundsSink = MutableStateFlow(0)

    /** The rounds of fetching this link ran to their end. */
    val rounds: StateFlow<Int> = roundsSink.asStateFlow()

    private val lastRoundSink = MutableStateFlow<NativeMailboxStatus?>(null)

    private val newItemsSink = MutableStateFlow(0L)

    /** Items that changed the account, including those committed by a round still under way. */
    internal val newItems: Long get() = newItemsSink.value

    /**
     * The last round of fetching that ended, also one that failed; null before one did. One value:
     * a screen never sees when a round ended with what the one before it came to.
     */
    val lastRound: StateFlow<NativeMailboxStatus?> = lastRoundSink.asStateFlow()

    private val relaySink = MutableStateFlow<RelayStatus?>(null)

    /**
     * The relay connection the link holds with no room, for a screen, and why the last one failed,
     * kept while the next one connects, for [outOfReach] alone: null while it holds none, as where
     * no other device may leave this one items, or where its connector can hold no connection. One
     * value: nobody sees a connection that opened with the error of the one before it.
     */
    val relay: StateFlow<RelayStatus?> = relaySink.asStateFlow()

    /**
     * Why the link does not reach the relay, by the last error it knows; null while it does, and
     * while it wants nothing of it. A dial, another error, a changed plan and a new [run] leave no
     * gap in an outage.
     */
    internal val outOfReach: Flow<SyncFailureCause?> =
        combine(hasPeers, hasRooms, broken, relay, rooms) { hasPeers, hasRooms, broken, relay, rooms ->
            val wanted = broken || hasRooms || relay != null
            val reached = relay?.state is RelayHoldState.Open || rooms.values.any { it.joined }
            // With nobody to sync with, nothing is out of reach.
            if (hasPeers == false || !wanted || reached) return@combine null
            val error = relay?.error ?: rooms.values.firstNotNullOfOrNull { it.error }
            // With no error yet, the connection takes too long to open.
            error?.cause ?: if (broken) SyncFailureCause.SYNC else SyncFailureCause.RELAY_NETWORK
        }.distinctUntilChanged()

    /** This device's X25519 secret and relay, from the first plan; kept for the link's life. */
    @Volatile
    private var own: Pair<ByteArray, RelayEndpoint>? = null

    /** Opens the relay connections of the run under way. */
    @Volatile
    private var relayConnector: KeyguardRelayConnector? = null

    /** Dials the relay now, where the link waits to dial it again, see [KeyguardRelayConnector.wake]. */
    internal fun wakeRelay() {
        val (_, endpoint) = own ?: return
        relayConnector?.wake(endpoint)
    }

    /** [run] ended with an exception: the link does not reach the relay, whatever the reason. */
    internal fun broke() {
        // A device may pair before a run gets to a plan again: the link does not know that it is alone.
        hasPeers.compareAndSet(expect = false, update = null)
        broken.value = true
    }

    /**
     * Runs the link until cancelled: opens its connection, keeps the rooms of the module's
     * peers, and closes every socket on the way out, once it wrote what the rooms queued, such
     * as the tail of a sync.
     *
     * @param unlocked ends as the vault locks. The end of the link waits in it for its sockets,
     * so a lock cuts that wait short. A deletion of the account cuts it short too, and stops the
     * rooms; the mailbox goes as the deletion commits.
     */
    suspend fun run(unlocked: CoroutineScope): Nothing {
        mail.watchSettings(db, accountId) { runConnection(unlocked) }
        awaitCancellation()
    }

    private suspend fun runConnection(unlocked: CoroutineScope) {
        val connection = network.open(accountId, unlocked.coroutineContext.job)
        relayConnector = connection.relayConnector
        val removeListener = sessions.addKeptListener(
            object : NativeKeptPeersListener {
                // The rooms stop, and the sockets that write a tail close at once; the deletion
                // waits for no job of the link. The mailbox hold and its writes go on until the
                // deletion commits: then the mailbox goes ([LinkMail]).
                override fun accountRemoved(accountId: String): Job? {
                    if (accountId == this@NativeAccountLink.accountId) {
                        keepOnly(emptySet())
                        connection.relayConnector.cutDrains()
                    }
                    return null
                }

                override fun kept(
                    accountId: String,
                    kept: Set<Id>,
                    active: Set<Id>,
                ): Job? {
                    if (accountId == this@NativeAccountLink.accountId) keepOnly(kept)
                    // It drops rooms: no job of its own writes to a peer.
                    return null
                }
            },
        )
        try {
            val connector = NativePeerConnector(
                relayConnector = connection.relayConnector,
                iceServers = connection.iceServers,
                transportFactory = transportFactory,
                cryptoGenerator = cryptoGenerator,
                cipherEncryptor = cipherEncryptor,
            )
            coroutineScope {
                launch {
                    mail.run { mailbox ->
                        lastRoundSink.value = null
                        mailbox.endpoint?.let { mailbox.fetchMail(connection, it) }
                    }
                }
                launch { lookAgain() }
                merge(
                    // A change of the state gives a room again to a peer whose room ended by itself.
                    sessions.stateChanges(accountId).map { synchronized(lock) { stopped.clear() } },
                    roomLimit.map { },
                    wakes.drop(1).map { },
                )
                    .conflate()
                    .collect { refresh(this, connector) }
            }
            awaitCancellation()
        } finally {
            synchronized(lock) {
                serving.values.forEach { it.peer.wipe() }
                serving.clear()
                lastRoom.clear()
                stopped.clear()
            }
            own?.first?.fill(0)
            own = null
            relayConnector = null
            try {
                withContext(NonCancellable) { connection.closeDrained(unlocked) }
            } finally {
                // Told until the sockets closed: a deletion while they drain cuts them.
                removeListener()
            }
        }
    }

    /** Reads the plan under the lock, and starts and stops rooms to match it. */
    private suspend fun refresh(
        scope: CoroutineScope,
        connector: NativePeerConnector,
    ) {
        while (true) {
            val seen = synchronized(lock) { removals }
            // The time the candidates are ordered by; the rule of turns reads its own below.
            val now = clock.now()
            val inputs = db.mutate(TAG) {
                it.transactionWithResult { readLinkInputs(it, accountId, primitives, now, sessions.snapshots) }
            }.bind()
            // The secrets are made here, after the lock, and given to the rooms or wiped.
            val plan = inputs?.plan(primitives)
            var applied = false
            try {
                applied = synchronized(lock) {
                    // A removal taken while the plan was read: the plan may name its device.
                    if (seen != removals) return@synchronized false
                    // Read now, not before the wait for the vault's lock: a room's hour starts with it.
                    apply(scope, connector, plan, clock.now().toEpochMilliseconds())
                    true
                }
            } finally {
                if (!applied) plan?.wipe()
            }
            if (!applied) continue
            return
        }
    }

    /**
     * Under [lock]: matches the running rooms to [plan] at [now], those the rule of turns keeps
     * of its peers, and names when to look again; or stops them all where there is no plan.
     */
    private fun apply(
        scope: CoroutineScope,
        connector: NativePeerConnector,
        plan: NativeLinkPlan?,
        now: Long,
    ) {
        if (plan == null) {
            mail.plan(null)
            hasPeers.value = false
            hasRooms.value = false
            serving.values.forEach { stop(it, now) }
            serving.clear()
            lastRoom.clear()
            lookAt.value = null
            return
        }
        val (key, endpoint) = own ?: (plan.privateKey.copyOf() to plan.endpoint).also { own = it }
        // A refresh decodes a new endpoint object. The mailbox shares the rooms' stable endpoint.
        mail.plan(endpoint.takeIf { plan.hasMail })
        plan.privateKey.fill(0)
        hasPeers.value = plan.peers.isNotEmpty()
        // A room whose job is over is not kept: its peer said no session follows.
        val running = serving.filterValues { !it.job.isCompleted }
        val kept = running.mapValues { it.value.since }
        val quiet = running.mapNotNull { (id, room) -> room.quietSince?.let { id to it } }.toMap()
        val limit = roomLimit.value
        crowded = plan.candidates.devices.size > limit
        val turn = roomTurn(notStopped(plan, now), limit, kept, lastRoom.toMap(), now, quiet)
        val wantedIds = turn.rooms.toSet()
        serving.entries.removeAll { (id, running) ->
            val gone = id !in wantedIds || running.job.isCompleted
            if (gone) stop(running, now)
            gone
        }
        plan.peers.forEach { peer ->
            if (peer.device !in wantedIds || peer.device in serving) {
                peer.wipe()
                return@forEach
            }
            val job = scope.launch { servePeer(connector, endpoint, key, peer) }
            serving[peer.device] = Serving(peer, job, since = now)
            lastRoom -= peer.device
        }
        hasRooms.value = serving.isNotEmpty()
        lastRoom.keys.retainAll(plan.candidates.devices.toSet())
        val turnAgain = if (crowded) stopped.values.mapNotNull(::afterTurn).minOrNull() else null
        lookAt.value = listOfNotNull(turn.lookAt, turnAgain).minOrNull()?.let(::Look)
    }

    /**
     * Under [lock]: the candidates of [plan] but the peers whose room ended by itself ([stopped]),
     * which wait for a change of the state; past the limit, by turns, also for their hour.
     */
    private fun notStopped(
        plan: NativeLinkPlan,
        now: Long,
    ): RoomCandidates {
        if (crowded) stopped.values.removeAll { at -> afterTurn(at)?.let { it <= now } == true }
        stopped.keys.retainAll(plan.candidates.devices.toSet())
        return plan.candidates.filter { it !in stopped }
    }

    /** [time] and [TURN_MILLIS]; null where that is past the last moment a `Long` names. */
    private fun afterTurn(time: Long): Long? = if (time > Long.MAX_VALUE - TURN_MILLIS) null else time + TURN_MILLIS

    /** Under [lock]: stops the room of [running]; where [now] is given, its peer waits since then. */
    private fun stop(
        running: Serving,
        now: Long?,
    ) {
        running.job.cancel()
        ended(running, now)
    }

    /** Under [lock]: the room of [running] is over; where [now] is given, its peer waits since then. */
    private fun ended(
        running: Serving,
        now: Long?,
    ) {
        running.peer.wipe()
        roomsSink.update { it - running.peer.device }
        if (now != null) lastRoom[running.peer.device] = now
    }

    /**
     * The job of [peer]'s room ends: where it is the current one, the room is over now, and the
     * plan is applied again. Not once another room of its device runs.
     */
    private fun jobEnded(peer: NativeLinkPeer) {
        synchronized(lock) {
            val running = serving[peer.device]?.takeIf { it.peer === peer } ?: return
            serving -= peer.device
            ended(running, clock.now().toEpochMilliseconds())
        }
        wakes.update { it + 1 }
    }

    /**
     * Records that a session is open in [peer]'s room ([open]), or that none is since now; past
     * the limit, the end of one has the plan applied again. Not once another room of its device runs.
     */
    private fun setSession(
        peer: NativeLinkPeer,
        open: Boolean,
    ) {
        val wake = synchronized(lock) {
            val running = serving[peer.device]?.takeIf { it.peer === peer } ?: return
            running.quietSince = if (open) null else clock.now().toEpochMilliseconds()
            !open && crowded
        }
        if (wake) wakes.update { it + 1 }
    }

    /** Reads the plan again each time the rule of turns named comes, by the link's clock and pauses. */
    private suspend fun lookAgain(): Nothing {
        lookAt.collectLatest { look ->
            if (look == null) return@collectLatest
            while (true) {
                val left = look.at - clock.now().toEpochMilliseconds()
                if (left <= 0) break
                timings.pause(left)
            }
            wakes.update { it + 1 }
        }
        awaitCancellation()
    }

    /**
     * Inside the transaction that took a removal: the room of every peer not in [kept] goes at
     * once, and a plan read before it is read again.
     */
    private fun keepOnly(kept: Set<Id>) {
        synchronized(lock) {
            removals += 1
            serving.entries.removeAll { (id, running) ->
                val gone = id !in kept
                if (gone) stop(running, now = null)
                gone
            }
        }
    }

    // ------------------------------------------------------------------------ one peer

    /** Keeps the room of [peer] until cancelled, or until its session says never again. */
    private suspend fun servePeer(
        connector: NativePeerConnector,
        endpoint: RelayEndpoint,
        key: ByteArray,
        peer: NativeLinkPeer,
    ) {
        val backoff = ReconnectBackoff(maxDelayMs = timings.initiatorMaxRetryMs)
        try {
            while (true) {
                // The relay is out of reach without a network.
                connectivityService.awaitAvailable()
                val spec = connector.session(
                    endpoint = endpoint,
                    roomName = peer.roomName,
                    signalingKey = peer.signalKey,
                    name = peer.name,
                    localPrivateKey = key,
                    peerPublicKey = peer.peerKey,
                    prologue = peer.prologue,
                    proofs = peer.proofs,
                    prepare = {
                        peer.sessionPolicy(db, accountId) { wakes.update { it + 1 } }
                    },
                    initiator = peer.initiator,
                )
                val stop = runCatchingUnlessCancelled {
                    connector.join(spec) { room -> inRoom(room, peer, backoff) }
                }.getOrDefault(false)
                if (stop) {
                    stoppedByItself(peer)
                    return
                }
                timings.pause(backoff.nextDelayMs())
            }
        } finally {
            // Ended by itself, its session said no session follows: recorded at once.
            jobEnded(peer)
        }
    }

    /** The room of [peer] ends by itself: no room of its device starts again before [stopped] lets it. */
    private fun stoppedByItself(peer: NativeLinkPeer) {
        synchronized(lock) {
            if (serving[peer.device]?.peer !== peer) return
            stopped[peer.device] = clock.now().toEpochMilliseconds()
        }
    }

    /** Apply the relay limit and the room status together, only for the current room. */
    private fun setRoom(
        peer: NativeLinkPeer,
        state: RelayState,
        present: Boolean,
    ) {
        synchronized(lock) {
            if (serving[peer.device]?.peer !== peer) return
            if (state is RelayState.Joined) {
                val limit = state.limits.roomsPerConnection.coerceAtLeast(1)
                roomLimit.value = minOf(ROOMS_LIMIT, RelayHub.MAX_ROOMS_PER_SOCKET, limit)
                broken.value = false
            }
            roomsSink.update { rooms ->
                val error = nativeRelayError(rooms[peer.device]?.error, state)
                rooms + (peer.device to PeerRoom(joined = state is RelayState.Joined, present = present, error = error))
            }
        }
    }

    /** Runs in the joined [room] of [peer]: watches it, and dials. `true` to stop for good. */
    private suspend fun inRoom(
        room: NativePeerRoom,
        peer: NativeLinkPeer,
        backoff: ReconnectBackoff,
    ): Boolean = coroutineScope {
        val watcher = launch {
            combine(room.relay.state, room.peerPresence) { state, present ->
                setRoom(peer, state, present)
            }.collect()
        }
        try {
            dial(room, peer, backoff)
        } finally {
            watcher.cancel()
        }
    }

    /** A stream that went through the handshake, and where it came from. */
    private class Accepted(
        val stream: ByteStream,
        val source: NativePeerStream,
    )

    /** How a session in a room ended. */
    private class Outcome(
        val end: NativeSessionEnd,
        val reconnect: Boolean = false,
    )

    /**
     * Connects to [peer] whenever it is in the [room]; `true` once no session may follow. A peer
     * that used up its own share today ([NativeSessions.isSpent]) is neither dialled nor listened
     * for before the day changes: not first, not after a session of any end.
     */
    @Suppress("LoopWithTooManyJumpStatements") // A failed try, or a session that ends dialling.
    private suspend fun dial(
        room: NativePeerRoom,
        peer: NativeLinkPeer,
        backoff: ReconnectBackoff,
    ): Boolean {
        val pause = { if (peer.initiator) backoff.nextDelayMs() else timings.responderRetryMs }
        while (true) {
            awaitNotSpent(peer)
            val accepted = connect(room)
            if (accepted == null) {
                timings.pause(pause())
                continue
            }
            val outcome = session(room, peer, accepted)
            // Set by this end alone; taken out only by a session that agreed ([sessionOn]).
            if (outcome.end == NativeSessionEnd.Closed(CloseWhy.NoTransport)) {
                noTransport.update { it + (peer.device to peer.local) }
            }
            if (outcome.end.endsDialling) return true
            awaitNotSpent(peer)
            if (outcome.end.wentWell) backoff.reset()
            // A statement stopped what was made before it: a session of the state now, at once.
            if (!outcome.reconnect && outcome.end != NativeSessionEnd.Restated) timings.pause(pause())
        }
    }

    /** Waits while [peer] used up its own share today: it is not dialled again before the day changes. */
    private suspend fun awaitNotSpent(peer: NativeLinkPeer) {
        while (sessions.isSpent(accountId, peer.device)) timings.pause(timings.spentPollMs)
    }

    /** One try: waits for the peer, connects, and runs the handshake. Null where it failed. */
    private suspend fun connect(room: NativePeerRoom): Accepted? = runCatchingUnlessCancelled { room.connect() }
        .getOrNull()
        ?.let { Accepted(it, it) }

    /**
     * Runs the session over [accepted] until it ends. Meanwhile the side that does not start
     * takes a newer stream of the peer, which replaces it: the next session runs on that one.
     * Returns how the last one ended.
     */
    private suspend fun session(
        room: NativePeerRoom,
        peer: NativeLinkPeer,
        accepted: Accepted,
    ): Outcome = peerStreams.run(
        first = accepted,
        session = { sessionOn(peer, it) },
        takeNewer = if (peer.initiator) null else ({ acceptOnce(room) }),
    )

    /**
     * Runs one session over [accepted] until it ends, recorded as open meanwhile, see
     * [setSession]. A stream through TURN is moved to a new one before its credentials run out:
     * it is closed, and the next one connects at once, in the same room.
     */
    private suspend fun sessionOn(
        peer: NativeLinkPeer,
        accepted: Accepted,
    ): Outcome = coroutineScope {
        setSession(peer, open = true)
        var reconnect = false
        val refresher = launch {
            reconnectBeforeTurnExpires(
                kind = accepted.source.kind,
                iceServers = accepted.source.iceServers,
                // This stream's own path: another one to the peer, such as one that is to
                // replace it, settles on its own.
                overTurn = accepted.source.path.map { it == TransportPath.RELAY },
            ) {
                reconnect = true
                // A failure to close must not end the room, which comes back only after a
                // backoff: the Noise session under the stream is let go all the same.
                closeQuietly { accepted.stream.close() }
            }
        }
        try {
            val connection = nativePeerConnection(accepted.source.kind, accepted.source.path)
            val end = sessions.run(accountId, peer.device, accepted.stream, connection) {
                noTransport.update { it - peer.device }
            }
            Outcome(end, reconnect = reconnect)
        } finally {
            refresher.cancel()
            setSession(peer, open = false)
        }
    }

    /**
     * Waits until the peer opens another stream to this device and returns it once its first
     * message arrived, which is read again: `null` where it did not in time, a failure where the
     * connection or its first read failed.
     */
    private suspend fun acceptOnce(room: NativePeerRoom): Accepted? {
        val stream = room.connect()
        return confirmedByFirstMessage(stream, timings.replacementFirstMessageMs)?.let { Accepted(it, stream) }
    }

    // ------------------------------------------------------------------------ the mailbox

    /**
     * Once a plan names a device that may leave this one items: holds the relay connection with
     * no room, and runs the rounds of fetching on each connection that has a ticket.
     */
    private suspend fun Mailbox.fetchMail(
        connection: NativeLinkConnection,
        endpoint: RelayEndpoint,
    ): Nothing {
        val hold = connection.relayConnector.hold(endpoint)
        // Paced by the relay's budget, which every link of the app spends together.
        val queue = budgets.paced(endpoint, connection.relayQueues.get(endpoint))
        try {
            coroutineScope {
                // What this device leaves others, on the same connection; with none, its rows still age.
                launch { leave.run(accountId, hold.state, queue) }
                started.complete(Unit)
                // A connector that can hold no connection: no round, ever.
                if (hold.state === KeyguardRelayHold.UNAVAILABLE.state) {
                    firstRound.compareAndSet(null, FirstRound(null))
                    answerRounds(null)
                }
                // As a screen sees it.
                launch {
                    hold.state.collect { state ->
                        relaySink.update { RelayStatus(state, error = nativeRelayError(it?.error, state)) }
                        if (state is RelayHoldState.Open) broken.value = false
                    }
                }
                launch { hold.run() }
                // A new connection, a new ticket: the round on the old one is cancelled.
                var dropped = false
                hold.state.collectLatest { state ->
                    val afterDrop = dropped && state is RelayHoldState.Open
                    when (state) {
                        is RelayHoldState.Disconnected -> dropped = dropped || state.error != null
                        is RelayHoldState.Open -> dropped = false
                        RelayHoldState.Connecting -> Unit
                    }
                    roundsOn(hold.state, state, queue, afterDrop)
                }
            }
        } finally {
            relaySink.value = null
        }
        awaitCancellation()
    }

    /**
     * Leaves what is due to be left now, without the grace, turn after turn, in the loop of this
     * link ([NativeMailboxLeave.leaveDue]); `true` at once where the last plan names no other
     * device. `false` where something due was not left. The caller bounds it.
     */
    suspend fun leaveDue(): Boolean = mail.withMailbox(true) {
        started.await()
        leave.leaveDue(accountId)
    }

    /**
     * Runs a round on the connection in [state], the last of [states], and then one every poll,
     * counted from when the round before began, where it can; the first after a random wait where
     * the connection is back [afterDrop]. A round the relay ended with a time to try again in runs
     * again then, or at the poll if that is sooner. Once the next round is due, at the poll or as
     * a sync asks for one, the round under way reads no more of the givers that are not active
     * ([NativeMailboxFetch.round]'s `nextDue`): the next reads the active givers on time.
     */
    private suspend fun Mailbox.roundsOn(
        states: StateFlow<RelayHoldState>,
        state: RelayHoldState,
        queue: RelayMailboxQueue,
        afterDrop: Boolean = false,
    ) {
        val open = state as? RelayHoldState.Open
        val ticket = open?.ticket
        val limits = open?.limits?.mailboxQueue
        if (ticket == null || limits == null) {
            // A relay without queue slots, or one out of reach: the sync waits for no round.
            val failed = (state as? RelayHoldState.Disconnected)?.error != null
            if (open != null || failed) {
                firstRound.compareAndSet(null, FirstRound(null))
                // On this connection as it is: a relay without queue slots runs no round, a
                // connection that failed ran none.
                if (!failed) answerRounds(null)
                // A sync wakes the relay, then asks: the dial on its way answers it, not the one before.
                answerRounds(NativeFetchRound(end = NativeFetchEnd.Failed)) {
                    states.first { it is RelayHoldState.Disconnected }
                }
            }
            return
        }
        if (afterDrop) waitAfterDrop(timings)
        while (true) {
            // The rounds asked for before this one starts: it answers them.
            val asks = roundAsks.getAndUpdate { emptyList() }
            coroutineScope {
                // The next round is due a poll after this one begins, or once a sync asks for one.
                val nextDue = MutableStateFlow(false)
                val minimum = sessions.committedMinimum(accountId)
                val advanced = launch {
                    sessions.awaitMinimumAbove(accountId, minimum)
                    nextDue.value = true
                }
                val poll = launch {
                    withTimeoutOrNull(timings.pollMs()) { roundAsks.first { it.isNotEmpty() } }
                    nextDue.value = true
                }
                val round = roundOn(queue, ticket, limits, asks, nextDue)
                val said = timings.saidMs(round)
                if (said == null) nextDue.first { it } else withTimeoutOrNull(said) { nextDue.first { it } }
                poll.cancel()
                advanced.cancel()
            }
        }
    }

    /**
     * One round on [queue] under [ticket], by the relay's [limits], which answers [asks]; it
     * reads no more of the givers that are not active once [nextDue] holds. What it came to,
     * null where it failed.
     */
    private suspend fun Mailbox.roundOn(
        queue: RelayMailboxQueue,
        ticket: String,
        limits: RelayMailboxQueueLimits,
        asks: List<CompletableDeferred<NativeFetchRound?>>,
        nextDue: StateFlow<Boolean>,
    ): NativeFetchRound? {
        var ran = false
        val round = try {
            // Nothing of a failure is logged: it may name a slot.
            runCatchingUnlessCancelled {
                mailbox.round(accountId, queue, ticket, limits, nextDue) {
                    // A later delete can still stall or fail after the item committed.
                    newItemsSink.update { it + 1 }
                }
            }.getOrNull().also { ran = true }
        } finally {
            // Cancelled with its connection: the round on the next one answers them.
            if (!ran) roundAsks.update { asks.filter { ask -> ask.isActive } + it }
        }
        if (round?.end == NativeFetchEnd.NoAccount || mail.current !== this) {
            firstRound.compareAndSet(null, FirstRound(null))
            asks.forEach { it.complete(null) }
            return null
        }
        lastRoundSink.value = NativeMailboxStatus(round, at = clock.now())
        roundsSink.update { it + 1 }
        firstRound.compareAndSet(null, FirstRound(round))
        if (round != null) leave.roundEnded(accountId)
        asks.forEach { it.complete(round ?: NativeFetchRound(end = NativeFetchEnd.Failed)) }
        return round
    }

    /**
     * Asks for a round of fetching of its own, on the connection as it is, and returns what it
     * came to once it ended: the round under way, if one is, does not answer it. Null at once
     * where the last plan names no device that may leave this one items; null too where the relay
     * keeps no queue slots, or the connector can hold no connection. A round that could not run,
     * its connection failed or it threw, ends as [NativeFetchEnd.Failed]. The caller bounds it.
     */
    suspend fun awaitRound(): NativeFetchRound? = mail.withMailbox(null) {
        ask()
    }

    /**
     * Suspends until the first round of fetching of this link has ended, and returns what it
     * came to. Null at once where the last plan names no device that may leave this one items;
     * null too once it is clear no round runs: the relay offers no queue slots, its connection
     * failed, the connector can hold no connection, or the round failed. The caller bounds it.
     */
    suspend fun awaitFirstRound(): NativeFetchRound? = mail.withMailbox(null) {
        firstRound.filterNotNull().first().round
    }

    // ------------------------------------------------------------------------ a sync of one account

    /**
     * Suspends until the link has exchanged with every eligible peer, and returns `true`;
     * `false` where there was nobody to exchange with. It returns `false` at once where the
     * account keeps no room; else once a room reached the relay, it waits
     * [NativeLinkTimings.presenceGraceMs] for an eligible peer, and then until a session runs
     * with each of them and has nothing more to give or take
     * ([NativeSessions.awaitSettled]). The caller bounds it.
     */
    @Suppress("ReturnCount") // No peers, no peer there, a peer gone, or settled.
    suspend fun awaitSettled(): Boolean {
        val joined = combine(hasPeers.filterNotNull(), roomsSink) { peers, rooms ->
            when {
                !peers -> false
                rooms.values.any { it.joined } -> true
                else -> null
            }
        }.filterNotNull().first()
        if (!joined) return false
        withTimeoutOrNull(timings.presenceGraceMs) {
            // A new day can make a peer eligible without a room change.
            while (eligiblePeers().isEmpty()) delay(SETTLE_POLL_MS)
        }
        while (true) {
            val present = eligiblePeers()
            if (present.isEmpty()) return false
            if (present.all { sessions.isOpen(accountId, it) }) {
                val settled = coroutineScope {
                    present.map { async { sessions.awaitSettled(accountId, it) } }.awaitAll()
                }
                // What one session took may have unsettled another meanwhile: all of them at once.
                val still = present.all { sessions.isSettled(accountId, it) }
                if (settled.all { it } && still && eligiblePeers() == present) return true
            } else {
                delay(SETTLE_POLL_MS)
            }
        }
    }

    internal val hasMailbox: Boolean get() = mail.current?.endpoint != null

    internal fun transferIdleMs(): Long? = eligiblePeers().mapNotNull { sessions.transferIdleMs(accountId, it) }
        .minOrNull()

    internal fun needsSettlement(): Boolean = eligiblePeers().any { !sessions.isSettled(accountId, it) }

    /** A driver stays busy through its rotation decision. An empty room alone is never a success. */
    internal fun exchangeDone(newMail: Boolean): Boolean {
        val present = eligiblePeers()
        return (newMail || present.isNotEmpty()) &&
            present.all { sessions.isSettled(accountId, it) } &&
            present == eligiblePeers()
    }

    private fun eligiblePeers(): Set<Id> {
        val incompatible = noTransport.value
        return roomsSink.value.filter { (peer, room) ->
            room.present && peer !in incompatible && !sessions.isSpent(accountId, peer)
        }.keys
    }

    override fun toString(): String = "NativeAccountLink(${peers.size} rooms)"
}

/** Take a fresh snapshot for each stream and recheck the local identity when recording proof. */
private suspend fun NativeLinkPeer.sessionPolicy(
    db: VaultDatabaseManager,
    accountId: String,
    onMissing: () -> Unit,
): NativePeerRoom.SessionPolicy {
    suspend fun <T> withPeer(block: (NativePeers) -> T): T = db.mutate("NativeSessionPolicy") { database ->
        database.transactionWithResult {
            // A room can lose its account before the session starts. Refresh the
            // plan so each retry does not keep looking up a missing account.
            val current = database.nativeAccountToken(accountId)?.device
            if (current == null) onMissing()
            check(current == local.toString())
            block(NativePeers(database, accountId))
        }
    }.bind()

    val known = withPeer { it.capabilities(local, device) }
    return NativePeerRoom.SessionPolicy(known.profiles, known.floor) { profile ->
        withPeer { it.proved(local, device, profile) }
    }
}

/** Each On owns its requests, including those waiting for a ticket. */
private class Mailbox(val endpoint: RelayEndpoint?) {
    val firstRound = MutableStateFlow<FirstRound?>(null)
    val roundAsks = MutableStateFlow<List<CompletableDeferred<NativeFetchRound?>>>(emptyList())
    val started = CompletableDeferred<Unit>()

    suspend fun ask(): NativeFetchRound? {
        val ask = CompletableDeferred<NativeFetchRound?>()
        roundAsks.update { it + ask }
        return try {
            ask.await()
        } finally {
            ask.cancel()
            roundAsks.update { it - ask }
        }
    }

    /** Answers each round asked for, until cancelled, with [round], once [settled]: none runs on this connection. */
    suspend fun answerRounds(
        round: NativeFetchRound?,
        settled: suspend () -> Unit = {},
    ): Nothing {
        roundAsks.collect { asks ->
            if (asks.isEmpty()) return@collect
            settled()
            // One asked for since waits for what comes after.
            roundAsks.update { it - asks }
            asks.forEach { it.complete(round) }
        }
        awaitCancellation()
    }

    /**
     * Waits up to [NativeLinkTimings.mailboxReconnectJitterMs], at random, before the first
     * round on a connection that is back; a round a sync asks for meanwhile runs at once.
     */
    suspend fun waitAfterDrop(timings: NativeLinkTimings) {
        val most = timings.mailboxReconnectJitterMs
        if (most <= 0L) return
        withTimeoutOrNull(timings.random.nextLong(most + 1)) { roundAsks.first { it.isNotEmpty() } }
    }
}

private class FirstRound(val round: NativeFetchRound?)

/** The current mailbox of one link. The plan names a relay only if another device exists. */
private class LinkMail {
    private val lock = SynchronizedObject()
    private val mail = MutableStateFlow<Mailbox?>(null)
    private var planned = false
    private var endpoint: RelayEndpoint? = null
    private var storageOn: Boolean? = null

    val current get() = mail.value

    fun plan(relay: RelayEndpoint?) = synchronized(lock) {
        planned = true
        endpoint = relay
        update()
    }

    private fun update() {
        if (!planned || storageOn == null) return
        val relay = endpoint.takeIf { storageOn == true }
        if (current == null || current?.endpoint !== relay) mail.value = Mailbox(relay)
    }

    /** A change to either address or the token replaces the connection and its cached ICE credentials. */
    suspend fun watchSettings(
        db: VaultDatabaseManager,
        accountId: String,
        connect: suspend () -> Unit,
    ) {
        val server = MutableStateFlow<P2pNetwork?>(null)
        val account = db.get().bind().accountQueries.getByAccountId(accountId)
        // Observe each commit, including Off followed by On before a flow could collect it.
        val listener = Query.Listener {
            val token = account.executeAsOneOrNull()?.data_ as? NativeAccountToken
            synchronized(lock) {
                // Storage alone restarts the mailbox, leaving the peer sessions intact.
                if (token != null) server.value = token.relayNetwork().copy(relayStorage = true)
                storageOn = token?.relayStorage == true
                update()
            }
        }
        try {
            db.mutate("NativeLink") {
                account.addListener(listener)
                listener.queryResultsChanged()
            }.bind()
            server.collectLatest { connect() }
        } finally {
            account.removeListener(listener)
        }
    }

    suspend fun run(serve: suspend (Mailbox) -> Unit) {
        try {
            mail.filterNotNull().collectLatest(serve)
        } finally {
            synchronized(lock) {
                planned = false
                endpoint = null
                mail.value = Mailbox(null)
            }
        }
    }

    /** When this mailbox goes away, cancel even waits for a connection or a leave already in flight. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun <T> withMailbox(
        none: T,
        block: suspend Mailbox.() -> T,
    ): T {
        val current = mail.filterNotNull().first()
        if (current.endpoint == null) return none
        return mail.mapLatest { if (it === current) current.block() else none }.first()
    }
}

/**
 * No session with the peer follows one that ended this way: the account is gone, this device's
 * state says the peer is not active, or the peer is active and no longer kept, which is not
 * dialled while it is not; the plan brings it back.
 */
private val NativeSessionEnd.endsDialling: Boolean
    get() = when (this) {
        NativeSessionEnd.NoAccount, NativeSessionEnd.NotKept -> true
        is NativeSessionEnd.Closed -> why == CloseWhy.Removed
        else -> false
    }

/**
 * A session that ended this way got going: the next try starts from the shortest pause. One
 * that recorded as much of its peer as it may ([NativeSessionEnd.Spent]) blames nobody: the next
 * starts from the ends, as after a stream that ended. Nor does one that a statement stopped
 * ([NativeSessionEnd.Restated]), nor one with a peer this device keeps no room with
 * ([NativeSessionEnd.NotKept]).
 */
internal val NativeSessionEnd.wentWell: Boolean
    get() = when (this) {
        NativeSessionEnd.StreamEnded, NativeSessionEnd.Replaced, NativeSessionEnd.Spent -> true

        // A statement taken, or the rooms changed: nobody is to blame.
        NativeSessionEnd.Restated, NativeSessionEnd.NotKept -> true

        is NativeSessionEnd.Closed -> why == CloseWhy.PeerBye || why == CloseWhy.Idle || why == CloseWhy.Turn

        NativeSessionEnd.NoAccount, NativeSessionEnd.SenderSpent -> false
    }

/** A poll: [NativeLinkTimings.mailboxPollMs], moved by [NativeLinkTimings.mailboxPollJitter]. */
private fun NativeLinkTimings.pollMs(): Long {
    val poll = mailboxPollMs
    val jitter = mailboxPollJitter.coerceIn(0.0, 1.0)
    if (jitter == 0.0) return poll
    return (poll * (1.0 + random.nextDouble(-jitter, jitter))).toLong().coerceAtLeast(1L)
}

/**
 * How long after [round] the next one runs where the relay said, as it ended the round with a
 * time to try again: at least a second and at most a poll. Null where it did not.
 */
private fun NativeLinkTimings.saidMs(round: NativeFetchRound?): Long? {
    val poll = mailboxPollMs
    val said = round?.retryAfterSeconds?.takeIf { round.end == NativeFetchEnd.RetryLater } ?: return null
    // Past a poll, a poll: a large value does not overflow.
    return if (said >= poll / MILLIS_PER_SECOND) poll else (said.coerceAtLeast(1L) * MILLIS_PER_SECOND)
}
