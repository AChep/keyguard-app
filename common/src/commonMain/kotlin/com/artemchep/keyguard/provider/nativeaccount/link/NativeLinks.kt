package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.connectivity.ConnectivityService
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.util.ReconnectBackoff
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudgets
import com.artemchep.keyguard.provider.nativeaccount.save.NativeItemReads
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceDiagnostics
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeItemEndsListener
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxLeave
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncFailures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock

/** What a bounded sync achieved. Optional mailbox work can be incomplete even when [done]. */
data class NativeExchangeResult(
    val done: Boolean,
    val mailbox: NativeMailboxStatus? = null,
)

fun interface NativeLinkExchange {
    suspend fun exchangeResult(accountId: String): NativeExchangeResult
}

/**
 * The links of the vault's native accounts: made while the vault is
 * unlocked, and [closed][close] as it locks, which cancels what is under way and closes every
 * socket. A link runs while someone leases it: the app [holds][hold] every account's link in
 * the foreground, and a sync of one account leases it for its [exchange]. Once the last lease
 * is gone, the link closes; a new one waits for it.
 */
@Suppress("LongParameterList") // What a link is made of.
class NativeLinks(
    private val db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    private val sessions: NativeSessions,
    private val network: NativeLinkNetwork,
    private val transportFactory: KeyguardTransportFactory,
    private val cryptoGenerator: CryptoGenerator,
    private val cipherEncryptor: CipherEncryptor,
    private val connectivityService: ConnectivityService,
    private val clock: Clock,
    /**
     * The budget of each relay's queue requests, shared by every link: the leave and the rounds
     * of all the accounts on one relay stay under its allowance together, active work first. It
     * outlives the vault: locking and unlocking keeps what was spent and a relay's `Retry-After`.
     */
    private val relayBudgets: RelayQueueBudgets,
    private val timings: NativeLinkTimings = NativeLinkTimings(),
    /** Told what the giver of each mailbox item taken showed it holds; nobody by default. */
    itemEnds: NativeItemEndsListener = NativeItemEndsListener.None,
    /** Told which links have been out of the relay's reach for a while. */
    private val failures: NativeSyncFailures = NativeSyncFailures(),
) : NativeLinkExchange,
    AutoCloseable {
    companion object {
        private const val TAG = "NativeLinks"

        /** How long a sync that ends a link waits for its sockets to close. */
        private const val CLOSE_TIMEOUT_MS = 3_000L
    }

    private val primitives = Primitives(crypto)

    internal val diagnostics = NativeDeviceDiagnostics(
        reads = NativeItemReads(db, primitives, sessions.snapshots),
        sessions = sessions,
        clock = clock,
    )

    /**
     * What every link leaves in the mailbox for the devices that are not online: what it
     * remembers, its back-offs and whom a fetch took items of, lasts while the vault is unlocked.
     */
    internal val leave = NativeMailboxLeave(
        db = db,
        primitives = primitives,
        sessions = sessions,
        clock = clock,
        sha256 = crypto::sha256,
        graceMs = timings.leaveGraceMs,
        retryMs = timings.leaveRetryMs,
        retryMaxMs = timings.leaveRetryMaxMs,
    )

    /**
     * The rounds of fetching of every link: what it remembers of the items it leaves on the
     * relay lasts while the vault is unlocked. What a giver showed in an item goes to [leave].
     */
    internal val mailbox = NativeMailboxFetch(
        db = db,
        primitives = primitives,
        sessions = sessions,
        clock = clock,
        ends = NativeItemEndsListener { database, accountId, giver, ends, asks, transaction ->
            leave.shown(database, accountId, giver, ends, asks, transaction)
            itemEnds.shown(database, accountId, giver, ends, asks, transaction)
        },
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class Lease(val link: NativeAccountLink) {
        var holds = 0
        var exchanges = 0
        lateinit var job: Job
    }

    /** Guards [leases] and [closings]. */
    private val mutex = Mutex()

    private val leases = mutableMapOf<String, Lease>()

    /** The last link of each account that was told to end: the next one waits for it. */
    private val closings = mutableMapOf<String, Job>()

    /** The link of each account that runs, by its local id: [leases] as a screen reads them. */
    private val runningLinks = MutableStateFlow<Map<String, NativeAccountLink>>(emptyMap())

    /** The link of [accountId] while one runs. */
    suspend fun link(accountId: String): NativeAccountLink? = mutex.withLock { leases[accountId]?.link }

    /**
     * The link of [accountId] while one runs, null while none does, each time that changes, for a
     * screen. Once the last lease went, the next one makes a new link, with state of its own: read
     * its flows with `flatMapLatest`.
     */
    fun linkOf(accountId: String): Flow<NativeAccountLink?> = runningLinks
        .map { it[accountId] }
        .distinctUntilChanged { old, new -> old === new }

    /** Holds the link of [accountId] until cancelled, as the app does in the foreground. */
    suspend fun hold(accountId: String): Nothing {
        acquire(accountId, hold = true)
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { release(accountId, hold = true) }
        }
    }

    /**
     * A sync of one account: without a network, and with no link
     * running, it returns without an exchange, as where the account keeps no room with any
     * peer and no device may leave it items. Else it leases the link, the one the foreground
     * holds if it does, waits until the link exchanged with the peers that are there
     * ([NativeAccountLink.awaitSettled]), where it keeps a room, and until a round of fetching of
     * its own, on the connection as it is, ended ([NativeAccountLink.awaitRound]), then leaves
     * what is due to be left, without the grace, turn after turn, until nothing more is due
     * ([NativeAccountLink.leaveDue]), then lets go. An active transfer can extend the wait up to
     * [NativeLinkTimings.exchangeLimitMs]. The result separates the exchange from mailbox availability.
     *
     * A link that runs already and waits to dial the relay again dials it now, once for each sync:
     * only a user, a local change and the unlock ask for one, never a peer or what it left.
     */
    @Suppress("ReturnCount") // Offline, no peers, or the exchange.
    override suspend fun exchangeResult(accountId: String): NativeExchangeResult {
        val running = link(accountId)
        // A new link can commit mail before acquire returns.
        val initial = running?.newItems ?: 0L
        if (running == null && !connectivityService.isInternetAvailable()) {
            return NativeExchangeResult(done = false)
        }
        val candidate = db.mutate(TAG) { database ->
            database.transactionWithResult { hasLinkCandidate(database, accountId) }
        }.bind()
        if (!candidate) return NativeExchangeResult(done = false)
        val link = acquire(accountId, hold = false)
        // A new link dials anyway.
        if (running === link) link.wakeRelay()
        try {
            val before = if (running === link) initial else 0L
            var fetched: NativeFetchRound? = null
            var left = false
            timings.awaitExchange(link::transferIdleMs) {
                val round = async { link.awaitRound() }
                link.awaitSettled()
                fetched = round.await()
                left = link.leaveDue()
                // New mail or a local edit may have given a settled driver more work.
                if (link.needsSettlement()) link.awaitSettled()
            }
            // A timeout can interrupt any wait above. Read the actual drivers and commits now.
            return NativeExchangeResult(
                done = link.exchangeDone(newMail = link.newItems > before),
                mailbox = if (link.hasMailbox && (fetched != null || !left)) {
                    NativeMailboxStatus(fetched, at = clock.now(), incomplete = !left)
                } else {
                    null
                },
            )
        } finally {
            withContext(NonCancellable) {
                val end = release(accountId, hold = false)
                end?.let { withTimeoutOrNull(CLOSE_TIMEOUT_MS) { it.join() } }
            }
        }
    }

    /** Whether the sync exchanged with a peer or took new mail. */
    suspend fun exchange(accountId: String): Boolean = exchangeResult(accountId).done

    private suspend fun acquire(
        accountId: String,
        hold: Boolean,
    ): NativeAccountLink = mutex.withLock {
        val lease = leases.getOrPut(accountId) {
            val link = NativeAccountLink(
                accountId = accountId,
                db = db,
                primitives = primitives,
                sessions = sessions,
                network = network,
                transportFactory = transportFactory,
                cryptoGenerator = cryptoGenerator,
                cipherEncryptor = cipherEncryptor,
                connectivityService = connectivityService,
                clock = clock,
                timings = timings,
                mailbox = mailbox,
                leave = leave,
                budgets = relayBudgets,
            )
            val after = closings[accountId]
            runningLinks.update { it + (accountId to link) }
            Lease(link).also { lease ->
                lease.job = scope.launch {
                    after?.join()
                    // With the job of the link: the next one begins only once this one is over.
                    launch { watchReach(link) }
                    keep(link)
                }
            }
        }
        if (hold) lease.holds += 1 else lease.exchanges += 1
        lease.link
    }

    /** Removes a lease; returns the end of the link if it was the last one. */
    private suspend fun release(
        accountId: String,
        hold: Boolean,
    ): Job? = mutex.withLock {
        val lease = leases[accountId] ?: return null
        if (hold) lease.holds -= 1 else lease.exchanges -= 1
        if (lease.holds + lease.exchanges > 0) return null
        leases.remove(accountId)
        runningLinks.update { it - accountId }
        lease.job.cancel()
        // A lease cancelled while joining its predecessor never ran a link. The next
        // lease must still wait for that predecessor, even if this waiter has ended.
        closings[accountId]?.takeUnless { it.isCompleted }?.let { return it }
        closings[accountId] = lease.job
        lease.job
    }

    /** Runs [link], again after a failure, until cancelled; its end waits in [scope], which a lock cancels. */
    private suspend fun keep(link: NativeAccountLink): Nothing {
        val backoff = ReconnectBackoff()
        while (true) {
            // Nothing of the failure is logged: it may name a room.
            runCatchingUnlessCancelled { link.run(unlocked = scope) }.onFailure { link.broke() }
            delay(backoff.nextDelayMs())
        }
    }

    /**
     * Keeps in [failures] why [link] is out of the relay's reach, once it was so for the whole of
     * [NativeLinkTimings.outOfReachMs] on a device not known to be offline, until it reaches the
     * relay or ends. The wait is that of the outage: another error only changes what shows.
     */
    private suspend fun watchReach(link: NativeAccountLink) {
        try {
            link.outOfReach.map { it != null }.distinctUntilChanged().collectLatest { out ->
                if (!out) return@collectLatest failures.recordRelay(link.accountId, null)
                do {
                    timings.pause(timings.outOfReachMs)
                    // A check that throws, as it does on some devices, counts as online.
                    val wasOffline = runCatchingUnlessCancelled {
                        val offline = !connectivityService.isInternetAvailable()
                        if (offline) connectivityService.awaitAvailable()
                        offline
                    }.getOrDefault(false)
                } while (wasOffline)
                link.outOfReach.filterNotNull().collect { cause ->
                    val failure = BitwardenMeta.LastSyncResult.Failure(clock.now(), causeCode = cause.code)
                    failures.recordRelay(link.accountId, failure)
                }
            }
        } finally {
            failures.recordRelay(link.accountId, null)
        }
    }

    /** Ends every link at once, as the vault locks: what is under way stops, every socket closes. */
    override fun close() {
        diagnostics.close()
        scope.cancel()
        runningLinks.value = emptyMap()
    }
}

/**
 * Run the whole exchange once. Recheck only at the original deadline and the end of each
 * remaining idle allowance. A mailbox wait alone cannot extend the lease. Cancellation of
 * the caller or the overall timeout cancels the work and its in-flight round together.
 */
internal suspend fun NativeLinkTimings.awaitExchange(
    transferIdleMs: () -> Long?,
    exchange: suspend CoroutineScope.() -> Unit,
) {
    withTimeoutOrNull(exchangeLimitMs) {
        val pass = async(block = exchange)
        var wait = exchangeDeadlineMs
        while (wait > 0L && withTimeoutOrNull(wait) { pass.await() } == null) {
            val idle = transferIdleMs() ?: break
            wait = exchangeIdleMs - idle
        }
        pass.cancelAndJoin()
    }
}
