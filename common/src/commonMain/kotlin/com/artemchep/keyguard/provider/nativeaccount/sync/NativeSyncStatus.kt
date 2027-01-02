package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.common.util.flow.debounceAfterFirst
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.RelayState
import com.artemchep.keyguard.provider.nativeaccount.link.NativeAccountLink
import com.artemchep.keyguard.provider.nativeaccount.link.NativeExchangeResult
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinks
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** What waits in the outbox for the device [device]: [count] objects, the oldest written at [oldest]. */
data class NativeOutboxWait(
    val device: Id,
    val count: Int,
    val oldest: Instant,
)

/** The fetch and, for a bounded sync, whether its mailbox work finished. */
data class NativeMailboxStatus(
    val round: NativeFetchRound?,
    val at: Instant,
    val incomplete: Boolean = false,
) {
    val end: NativeFetchEnd
        get() = when {
            round == null -> NativeFetchEnd.Failed
            round.end != NativeFetchEnd.Done -> round.end
            incomplete || round.failed > 0 -> NativeFetchEnd.Failed
            else -> NativeFetchEnd.Done
        }
}

/**
 * The sync of one native account as a screen shows it, at one moment. Nothing of it is a fact of
 * the account: it is what this device knows now.
 *
 * @property running a link runs: the app is in the foreground with the vault unlocked, or a sync
 * holds it ([NativeLinks]).
 * @property syncing a sync of the account runs now.
 * @property lastSync the last bounded attempt during this unlock, separate from the live link.
 * @property syncFailure why the last sync of the account failed; null where it did not.
 * @property relay the state of the link's relay connection; null with no link, or none held.
 * @property relayFailure why the link has not reached the relay for a while; null until then, and
 * once it does. A shorter outage shows as a link that connects.
 * @property rooms the link's rooms, by peer.
 * @property lastRound what the last round of fetching of the link came to; null before one, or where it failed.
 * @property lastRoundAt when that round ended, also one that failed; null before one did.
 * @property presence how this device reaches the other devices: connected now, and when last met.
 * @property deviceIssues why delivery to or from a particular peer needs attention.
 * @property outbox what waits to be left for each device, most first.
 * @property inbox how many objects wait on this device, by what they wait for.
 * @property overLimit the people, or devices whose person this device could not tell, whose share
 * of statements or of entries this device took in today is used up: the rest waits with them.
 */
data class NativeSyncSnapshot(
    val running: Boolean = false,
    val syncing: Boolean = false,
    val lastSync: NativeExchangeResult? = null,
    val syncFailure: BitwardenMeta.LastSyncResult.Failure? = null,
    val relay: RelayHoldState? = null,
    val relayFailure: SyncFailureCause? = null,
    val rooms: Map<Id, NativeAccountLink.PeerRoom> = emptyMap(),
    val lastRound: NativeFetchRound? = null,
    val lastRoundAt: Instant? = null,
    val presence: Map<Id, NativePeerPresence> = emptyMap(),
    val outbox: List<NativeOutboxWait> = emptyList(),
    val inbox: Map<NativeInboxReason, Int> = emptyMap(),
    val overLimit: List<Id> = emptyList(),
    val itemWaits: DItemWaits = DItemWaits.None,
    val mailboxLimited: Boolean = false,
    val deviceIssues: Map<Id, NativeDeviceIssue> = emptyMap(),
) {
    /** A later poll supersedes the mailbox details of the last bounded sync. */
    val mailbox: NativeMailboxStatus?
        get() {
            val attempt = lastSync?.mailbox
            return when {
                lastRoundAt == null -> attempt
                attempt != null && attempt.at >= lastRoundAt -> attempt
                else -> NativeMailboxStatus(lastRound, lastRoundAt)
            }
        }
}

/** Feedback for a manual sync without observing every device and queue on an item page. */
internal data class NativeWaitingSync(
    val busy: Boolean,
    val failure: SyncFailureCause? = null,
)

/** Link state and the sender pauses that persist between leases. */
private data class NativeLinkStatus(
    val running: Boolean,
    val relay: RelayHoldState? = null,
    val rooms: Map<Id, NativeAccountLink.PeerRoom> = emptyMap(),
    val lastRound: NativeFetchRound? = null,
    val lastRoundAt: Instant? = null,
    val mailboxLimited: Boolean = false,
    val deviceIssues: Map<Id, NativeDeviceIssue> = emptyMap(),
)

/** What waits in the account's tables. */
private data class NativeSyncStored(
    val outbox: List<NativeOutboxWait>,
    val inbox: Map<NativeInboxReason, Int>,
    val overLimit: List<Id>,
)

/**
 * Why the relay connection failed, as the link keeps it after a connection in [state]: the error
 * of one that ended with one, and the [previous] one while the next connects; none once one opens,
 * one ends without an error, or no connection is held.
 */
internal fun nativeRelayError(
    previous: RelayError?,
    state: RelayHoldState?,
): RelayError? = when (state) {
    is RelayHoldState.Disconnected -> state.error

    RelayHoldState.Connecting -> previous

    is RelayHoldState.Open,
    null,
    -> null
}

/** The same for the connection of a room in [state]: none once it is in the room. */
internal fun nativeRelayError(
    previous: RelayError?,
    state: RelayState,
): RelayError? = when (state) {
    is RelayState.Disconnected -> state.error
    RelayState.Connecting -> previous
    is RelayState.Joined -> null
}

/** What a relay error comes to for the sync of an account: the one mapping, for every screen. */
internal val RelayError.cause: SyncFailureCause
    get() = when (this) {
        RelayError.Incompatible -> SyncFailureCause.RELAY_INCOMPATIBLE

        RelayError.Network,
        RelayError.NotConnected,
        RelayError.Timeout,
        -> SyncFailureCause.RELAY_NETWORK

        RelayError.Unauthorized -> SyncFailureCause.RELAY_REFUSED

        is RelayError.Http -> if (status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN) {
            SyncFailureCause.RELAY_REFUSED
        } else {
            SyncFailureCause.RELAY_OTHER
        }

        RelayError.RateLimited,
        RelayError.TooManyConnections,
        RelayError.RoomFull,
        RelayError.TooManyRooms,
        -> SyncFailureCause.RELAY_BUSY

        RelayError.FrameTooBig,
        RelayError.BadFrame,
        RelayError.NotJoined,
        RelayError.UnknownType,
        RelayError.SlowConsumer,
        is RelayError.Unknown,
        -> SyncFailureCause.RELAY_OTHER
    }

private const val HTTP_UNAUTHORIZED = 401

private const val HTTP_FORBIDDEN = 403

/**
 * The sync of the native accounts of the vault as screens show it ([status]): what the link of
 * an account does, how this device reaches the others, and what waits in its tables, read under
 * the vault's lock. The last sync result lives only in memory.
 */
class NativeSyncStatus(
    private val db: VaultDatabaseManager,
    /** Without them, no link shows as running. */
    private val links: NativeLinks?,
    private val presence: NativeDevicePresence,
    internal val itemWaits: NativeItemWaits,
    /** Without it, no sync shows as running. */
    private val supervisor: SupervisorRead?,
    private val clock: Clock,
    /** The limits of a day the sessions take in by. */
    private val intakeLimits: IntakeLimits = IntakeLimits(),
    private val failures: NativeSyncFailures = NativeSyncFailures(),
) {
    private companion object {
        const val TAG = "NativeSyncStatus"

        /** How long the tables stay quiet before they are read again: a sync commits in bursts. */
        val READ_PAUSE = 300.milliseconds
    }

    // One result per local account until lock, including a sync that released the last lease.
    private val results = MutableStateFlow<Map<String, NativeExchangeResult>>(emptyMap())

    internal fun record(
        accountId: String,
        result: NativeExchangeResult,
    ) {
        results.update { it + (accountId to result) }
    }

    /** The sync of the account [accountId], by its local id, each time it changes. */
    fun status(
        accountId: String,
        presenceFlow: Flow<Map<Id, NativePeerPresence>>? = null,
        waitsFlow: Flow<DItemWaits> = itemWaits.summary(accountId),
    ): Flow<NativeSyncSnapshot> = combine(
        linkStatus(accountId),
        presenceFlow ?: presence.presence(accountId),
        combine(stored(accountId), waitsFlow, ::Pair),
        syncing(accountId),
        combine(
            results.map { it[accountId] }.distinctUntilChanged(),
            failures.runFailure(accountId),
            failures.relayFailure(accountId),
            ::Triple,
        ),
    ) { link, presence, (stored, waits), syncing, (lastSync, syncFailure, relayFailure) ->
        NativeSyncSnapshot(
            running = link.running,
            syncing = syncing,
            lastSync = lastSync,
            syncFailure = syncFailure,
            relay = link.relay,
            relayFailure = relayFailure,
            rooms = link.rooms,
            lastRound = link.lastRound,
            lastRoundAt = link.lastRoundAt,
            mailboxLimited = link.mailboxLimited,
            deviceIssues = link.deviceIssues,
            presence = presence,
            outbox = stored.outbox,
            inbox = stored.inbox,
            overLimit = stored.overLimit,
            itemWaits = waits,
        )
    }.distinctUntilChanged()

    /** What the link of [accountId] shows while one runs; a new link after a restart is read anew. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun linkStatus(accountId: String): Flow<NativeLinkStatus> {
        val links = links ?: return flowOf(NativeLinkStatus(running = false))
        return links.linkOf(accountId).flatMapLatest { link ->
            val issues = links.diagnostics.observe(accountId, link)
            if (link == null) {
                return@flatMapLatest issues.map { NativeLinkStatus(running = false, deviceIssues = it) }
            }
            val limited = links.leave.limitedAccounts.map { accountId in it }.distinctUntilChanged()
            combine(link.relay, link.rooms, link.lastRound, limited, issues) { relay, rooms, round, blocked, devices ->
                NativeLinkStatus(
                    running = true,
                    relay = relay?.state,
                    rooms = rooms,
                    lastRound = round?.round,
                    lastRoundAt = round?.at,
                    mailboxLimited = blocked,
                    deviceIssues = devices,
                )
            }
        }.buffer(0)
    }

    /** Neither device details nor the global badge starts relay traffic or reads item contents. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun deviceIssues(accountId: String): Flow<Map<Id, NativeDeviceIssue>> {
        val links = links ?: return flowOf(emptyMap())
        return links.linkOf(accountId).flatMapLatest { link ->
            links.diagnostics.observe(accountId, link)
        }.buffer(0).distinctUntilChanged()
    }

    internal fun affectedDevices(accountId: String): Flow<Int> = deviceIssues(accountId)
        .map { it.size }
        .distinctUntilChanged()

    internal fun waitingSync(accountId: String): Flow<NativeWaitingSync> = combine(
        syncing(accountId),
        failures.byAccount,
    ) { busy, problems ->
        val cause = problems[accountId]?.let { SyncFailureCause.decode(it.causeCode) ?: SyncFailureCause.SYNC }
        NativeWaitingSync(busy, cause)
    }.distinctUntilChanged()

    private fun syncing(accountId: String): Flow<Boolean> {
        val supervisor = supervisor ?: return flowOf(false)
        val id = AccountId(accountId)
        return supervisor.get(AccountTask.SYNC)
            .map { id in it }
            .distinctUntilChanged()
    }

    /**
     * What waits in the outbox, the inbox and the intake of [accountId], each time one of them
     * changes, or a day begins; read at once, then once the commits of a sync pause.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun stored(accountId: String): Flow<NativeSyncStored> = flow { emit(db.get().bind()) }
        .flatMapLatest { database ->
            merge(
                database.nativeOutboxQueries.countByAccountId(accountId).asFlow(),
                database.nativeInboxQueries.getWaitKinds(accountId).asFlow(),
                database.nativeIntakeQueries.countByAccountId(accountId).asFlow(),
                // Today's share is used up no more once tomorrow begins.
                intakeDayStarts(clock),
            )
                .conflate()
                .debounceAfterFirst(READ_PAUSE)
                // Under the vault's lock, as every other read of the account: a transaction of its
                // own beside a writer's is two on one connection, where a platform has but one.
                .map { db.mutate(TAG) { it.transactionWithResult { readStored(it, accountId) } }.bind() }
        }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    private fun readStored(
        database: Database,
        accountId: String,
    ): NativeSyncStored {
        val outbox = NativeOutbox(database, accountId).receivers()
            .map { NativeOutboxWait(it.receiver, it.rows.toInt(), Instant.fromEpochMilliseconds(it.oldest)) }
            .sortedWith(compareByDescending<NativeOutboxWait> { it.count }.thenBy { it.device })
        val inbox = NativeInboxStore(database, accountId).reasons()
        val today = intakeDay(clock.now())
        val host by lazy(LazyThreadSafetyMode.NONE) {
            val token = database.accountQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_
            (token as? NativeAccountToken)?.let { Id.parseHex(it.account) }
        }
        val overLimit = database.nativeIntakeQueries.getByDay(accountId, today).executeAsList()
            .filter { row ->
                // What this device takes in; not what it hands out in answer.
                when (val kind = NativeIntakeStore.kindOf(row.kind)) {
                    IntakeKind.Statements -> row.bytes >= intakeLimits.of(kind, isHost = Id.of(row.person) == host)

                    IntakeKind.Entries -> row.bytes >= intakeLimits.entries

                    IntakeKind.Answers,
                    IntakeKind.BlobRanges,
                    null,
                    -> false
                }
            }
            .map { Id.of(it.person) }
            .distinct()
            .sorted()
        return NativeSyncStored(outbox, inbox, overLimit)
    }
}
