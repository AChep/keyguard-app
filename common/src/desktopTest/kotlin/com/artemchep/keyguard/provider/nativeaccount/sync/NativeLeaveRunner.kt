package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RelayNames
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueAdded
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueItem
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * TEST ONLY: the giving side of the mailbox of [device] on its own, as `NativeLinks` runs it for
 * a link, but with no link: the loop of `NativeMailboxLeave` over [queue], on a connection that
 * stays open with [mail]'s ticket and the relay's limits. Its grace is long, so that nothing is
 * left but by [leaveDue], a sync's forced turns; a failed receiver waits [retryMs].
 */
internal class NativeLeaveRunner(
    val device: SyncDevice,
    val mail: TestMail,
    val queue: RelayMailboxQueue = mail.mailbox,
    retryMs: Long = LONG_MS,
) : AutoCloseable {
    val leave = NativeMailboxLeave(
        db = device.manager,
        primitives = device.primitives,
        sessions = device.sessions,
        clock = device.clock,
        sha256 = testNativeCrypto::sha256,
        graceMs = LONG_MS,
        retryMs = retryMs,
        retryMaxMs = retryMs,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val state = MutableStateFlow<RelayHoldState>(
        RelayHoldState.Open(self = "giver", ticket = mail.ticket, limits = mail.relay.limits),
    )

    init {
        scope.launch { leave.run(device.accountId, state, queue) }
    }

    /** A sync's forced turns, until nothing more is due now: `true` where all that was due was left. */
    fun leaveDue(timeout: Duration = 1.minutes): Boolean = runBlocking {
        withTimeout(timeout) { leave.leaveDue(device.accountId) }
    }

    /** The rounds of fetching of [device], which tell this giving side what each giver showed, as a link's do. */
    fun fetch(): NativeMailboxFetch =
        NativeMailboxFetch(device.manager, device.primitives, device.sessions, device.clock, leave)

    /** One round of fetching of [device] on [mail]'s relay. */
    fun fetchRound(): NativeFetchRound = runBlocking {
        fetch().round(device.accountId, mail.mailbox, mail.ticket, mail.limits)
    }

    override fun close() {
        scope.cancel()
    }

    companion object {
        /** Longer than any test runs: ten minutes. */
        const val LONG_MS: Long = 600_000L
    }
}

/** TEST ONLY: one request a [ScriptedQueue] served: its [method], its [slot] where it names one, and its [size]. */
internal data class QueueRequest(
    val method: String,
    val slot: String?,
    val size: Int = 1,
)

/**
 * TEST ONLY: the queue slots of [inner], each request recorded ([requests]), where a test may
 * answer a request itself: [onAdd] is given each add with how many came before and what lets it
 * through, and [onOther] each other request by method (`LIST`, `GET`, `DELETE`, `LIST_MANY`,
 * `DELETE_MANY`), null to let it through. [beforeEach] runs before every request: a long run
 * keeps its ticket fresh there.
 */
internal class ScriptedQueue(private val inner: RelayMailboxQueue) : RelayMailboxQueue {
    val requests = ConcurrentLinkedQueue<QueueRequest>()

    private val adds = AtomicInteger()

    @Volatile
    var onAdd: suspend (
        ref: RelayQueueRef,
        index: Int,
        pass: suspend () -> RelayQueueResult<RelayQueueAdded>,
    ) -> RelayQueueResult<RelayQueueAdded> = { _, _, pass -> pass() }

    @Volatile
    var onOther: (method: String) -> RelayQueueResult<Nothing>? = { null }

    @Volatile
    var beforeEach: () -> Unit = {}

    private fun record(request: QueueRequest) {
        beforeEach()
        requests += request
    }

    /** The requests of [method] so far; toward [slot] alone where given. */
    fun count(
        method: String,
        slot: String? = null,
    ): Int = requests.count { it.method == method && (slot == null || it.slot == slot) }

    /**
     * The relay's request units these requests cost (the relay's README, "Batches"): one for
     * each single request, a batch list one for each 32 slots and a batch delete one for each 64
     * items, rounded up.
     */
    fun units(): Int = requests.sumOf { request ->
        when (request.method) {
            "LIST_MANY" -> (request.size + LIST_UNIT - 1) / LIST_UNIT
            "DELETE_MANY" -> (request.size + DELETE_UNIT - 1) / DELETE_UNIT
            else -> 1
        }
    }

    override suspend fun add(
        ref: RelayQueueRef,
        body: ByteArray,
        ttlSeconds: Long?,
    ): RelayQueueResult<RelayQueueAdded> {
        record(QueueRequest("PUT", ref.slot, body.size))
        return onAdd(ref, adds.getAndIncrement()) { inner.add(ref, body, ttlSeconds) }
    }

    override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> {
        record(QueueRequest("LIST", ref.slot))
        return onOther("LIST") ?: inner.list(ref)
    }

    override suspend fun fetch(
        ref: RelayQueueRef,
        entry: String,
        maxBytes: Int,
    ): RelayQueueResult<RelayQueueItem> {
        record(QueueRequest("GET", ref.slot))
        return onOther("GET") ?: inner.fetch(ref, entry, maxBytes)
    }

    override suspend fun delete(
        ref: RelayQueueRef,
        entry: String,
    ): RelayQueueResult<Unit> {
        record(QueueRequest("DELETE", ref.slot))
        return onOther("DELETE") ?: inner.delete(ref, entry)
    }

    override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
        record(QueueRequest("LIST_MANY", null, refs.size))
        return onOther("LIST_MANY") ?: inner.listMany(refs)
    }

    override suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
        record(QueueRequest("DELETE_MANY", null, items.size))
        return onOther("DELETE_MANY") ?: inner.deleteMany(items)
    }

    private companion object {
        const val LIST_UNIT = 32
        const val DELETE_UNIT = 64
    }
}

/** Queue enough work for three smaller plans. Only the slot for [peer] refuses the messages. */
internal fun SyncDevice.queueWithRefusedChanges(
    mail: TestMail,
    peer: SyncDevice,
    collection: String? = null,
): ScriptedQueue {
    repeat(12) { saved(NativeChange.NewItem(noteRow("Change $it", notes = "x".repeat(8_000)), collection)) }
    val slot = slotTo(peer.device)
    return ScriptedQueue(mail.mailbox).apply {
        onAdd = { ref, _, pass -> if (ref.slot == slot) RelayQueueResult.TooLarge() else pass() }
    }
}

/** TEST ONLY: the name of the slot of what [this] device leaves [receiver], by its id, as it works it out. */
internal fun SyncDevice.slotTo(receiver: Id): String {
    val secret = Base64.decode((token.deviceKeys as NativeAccountToken.DeviceKeys.InVault).sessionSecret)
    val keys = SealingKeys.of(primitives, secret)
    try {
        val names = checkNotNull(RelayNames.of(primitives, keys, sessionKeyOf(receiver), acct, device, receiver))
        names.signalKey.fill(0)
        return names.toPeer.toByteArray().toHexString()
    } finally {
        keys.wipe()
        secret.fill(0)
    }
}

/** TEST ONLY: the ids of the statements of this bundle, as [device] reads them. */
internal fun Bundle.statementIds(device: SyncDevice): List<Id> = statements.map { bytes ->
    assertIs<Read.Ok<StatementObject>>(Statements(device.primitives).read(bytes.toByteArray())).value.id
}
