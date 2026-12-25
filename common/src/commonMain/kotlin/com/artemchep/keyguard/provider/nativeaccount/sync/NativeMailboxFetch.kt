package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemRead
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RelayNames
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.provider.keyguard.transport.RELAY_QUEUE_LIST_SLOTS_PER_UNIT
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueGate
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueItem
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueuePriority
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueYield
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueYielded
import com.artemchep.keyguard.provider.keyguard.transport.deleteEach
import com.artemchep.keyguard.provider.keyguard.transport.listEach
import com.artemchep.keyguard.provider.nativeaccount.link.linkableToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.decodeIds
import com.artemchep.keyguard.provider.nativeaccount.store.encodeIds
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.encoding.Base64
import kotlin.time.Clock

/**
 * The objects of one giver's slot that a round may refuse (the app's choice): past it, the
 * round reads that slot no more, and the next round reads it again.
 */
const val NATIVE_FETCH_REFUSED_LIMIT: Int = 256

/**
 * The items of a format this build does not read that the app remembers, so as not to fetch
 * them again, while it runs (the app's choice): the oldest are let go of first.
 */
internal const val NATIVE_FETCH_SKIPPED_LIMIT: Int = 4_096

/**
 * The items of a slot a round fetches ahead of the one it takes (the app's choice): their
 * requests overlap, and they are still taken, and deleted, oldest first.
 */
internal const val NATIVE_FETCH_AHEAD: Int = 4

/**
 * How long the rotation of the givers that are not active takes to read each one once, in
 * milliseconds (the app's choice): a day, well under the 2 days a relay keeps a queue item at
 * least (`RELAY_MAILBOX_QUEUE_MIN_TTL_SECONDS`, `server/relay/README.md`).
 */
const val NATIVE_FETCH_SILENT_SPAN_MS: Long = 24L * 60 * 60 * 1_000

/**
 * The givers that are not active one round's window reads at most (the app's choice): one batch
 * list of the protocol's most slots.
 */
const val NATIVE_FETCH_SILENT_MOST: Int = 128

/**
 * The givers that are not active one round reads at most where more are due than its window
 * holds, those whose listing failed before among them (the app's choice): past the window, it
 * catches up only while the relay's budget lets a request go at once. So a vault opened once a
 * day reads up to so many of them each day.
 */
const val NATIVE_FETCH_SILENT_CATCH_UP: Int = 512

/**
 * The givers that are not active whose listing failed that are kept to be tried again first, at
 * most (the app's choice): one batch list. Past it, a listing that failed holds the rotation.
 */
const val NATIVE_FETCH_RETRY_MOST: Int = 128

/**
 * The givers that are not active listed one by one that a round reads before it keeps where the
 * rotation stands (the app's choice); with the relay's batches, it keeps it after each batch.
 */
const val NATIVE_FETCH_CHECKPOINT_SLOTS: Int = 32

/**
 * Told what the giver of mailbox items showed it holds: its ends,
 * which the giver side keeps as that giver's; and the statements it asked for (`asks` of kind
 * 3). Once a round for each giver it took items of, after the round's last item of that giver,
 * or where the round gave way in its slot: only the newest ends act, and every item's asks do.
 */
fun interface NativeItemEndsListener {
    /**
     * Of the items that [giver] left the account [accountId], by its local id, the newest that a
     * round took and that showed any ends showed [ends]; [Ends.None] where none of those taken
     * did. [asks] are the statements those items asked for, each item's, at most
     * `give.STATEMENT_ASKS_LIMIT` of each, each id once. Called on [database] inside a transaction
     * of its own, [transaction], once the round read the giver's slot, or gave way in it, before
     * any of those items is deleted on the relay or passed over. It must not suspend.
     */
    fun shown(
        database: Database,
        accountId: String,
        giver: Id,
        ends: Ends,
        asks: List<Id>,
        transaction: TransactionCallbacks,
    )

    companion object {
        /** Does nothing. */
        val None = NativeItemEndsListener { _, _, _, _, _, _ -> }
    }
}

/** How a round of fetching ended. */
enum class NativeFetchEnd {
    /** Every slot was read as far as a round reads it. */
    Done,

    /** The relay is full, over an allowance, or keeps no items for now: the next round tries again. */
    RetryLater,

    /** The relay took the connection's ticket no more: the round after a reconnect tries again. */
    TicketRequired,

    /** The relay keeps no queue slots after all. */
    Unsupported,

    /** The account is gone, has storage off, has an unsupported format, or has no device here. */
    NoAccount,

    /** No round ran to its end: its connection failed, or it threw. */
    Failed,
}

/**
 * What one round of fetching came to.
 *
 * @property taken the items taken and deleted on the relay; one that changed nothing, as an
 * item fetched again does, too.
 * @property deleted the items deleted on the relay and not taken: bytes that are not the item
 * named, a seal that does not open, malformed, not for this pair, a wrong signature, or a giver
 * whose `deviceAdd` the device does not hold; and each item a device that has stopped fetches.
 * @property left the items left on the relay, and not fetched again while the app runs: of a
 * format this build does not read, and those of format 1 that it took but where something
 * inside waits, which also count in [taken].
 * @property failed the requests that failed, which the round went on after.
 * @property refused the objects refused: of the items taken, and one for each item deleted
 * and not taken. What a device holds already is not refused: an item fetched again counts
 * for nothing.
 * @property changed something was taken or written: the account's sessions were told.
 * @property end how the round ended.
 * @property retryAfterSeconds where it ended as [NativeFetchEnd.RetryLater], when the relay
 * said to try again, if it did: the next round waits that long, and goes on from there.
 */
data class NativeFetchRound(
    val taken: Int = 0,
    val deleted: Int = 0,
    val left: Int = 0,
    val failed: Int = 0,
    val refused: Int = 0,
    val changed: Boolean = false,
    val end: NativeFetchEnd = NativeFetchEnd.Done,
    val retryAfterSeconds: Long? = null,
)

/**
 * The receiving side of the mailbox: one [round] lists the slots of the devices that may have
 * left this one items, fetches them oldest first, takes them, and deletes them on the relay. Once
 * the slot of a giver is read, [ends] is told what the newest of its items taken showed.
 *
 * - **Which slots a round reads** ([NativeFetchInputs.plan]), in this order: every active giver,
 *   every round; then the givers that are not active whose listing failed before, at most
 *   [NATIVE_FETCH_RETRY_MOST], kept in the account's state until one lists them, also where
 *   the window reaches them, which reads each once; then a window of the givers that are not
 *   active, removed lately or long ago, which rotates by id from the giver the last round read
 *   ([NativeFetchCursor], kept in the account's state) so that each is read once in
 *   [silentSpanMs], at most [silentMost] a round. Where more are due, the round catches up, up
 *   to [NATIVE_FETCH_SILENT_CATCH_UP] in all, the retries counted, while the relay's budget lets
 *   each listing go at once ([RelayQueueYield]). The active givers' requests go before the
 *   others' where the relay's budget is short ([RelayQueuePriority]).
 * - **The next poll comes first.** The work for the givers that are not active gives way once
 *   the round's account is due its next round ([round]'s `nextDue`): no other of their slots is
 *   listed or read, and a listing, fetch or delete of theirs that waits for the relay's budget
 *   goes no further. The round keeps where the rotation stands, at the first slot not read to its
 *   end, and ends, so that the next reads the active givers on time. What the giver of a slot
 *   read in part showed in the items taken is stored first; the next read of the slot goes on
 *   from the first item not taken.
 * - **Under the lock** a round reads this device's session secret, the account's state number
 *   and the rotation's place. The devices whose `deviceAdd` it holds, counting, not active or
 *   kept beside a header, with their session keys, are read once for each state number of the
 *   account ([NativeFetchGivers]), and kept while it is the same; and for each item, in one
 *   transaction inside [NativeSessions.takingRemovals], what [NativeArrivals.takeItemIn] does.
 *   **Outside it**, the slots' names and what the bytes alone show. The secret and the keys made
 *   of it are wiped on every way out.
 * - **What a giver showed** is stored once its slot was read, or the read gave way
 *   ([NativeItemEndsListener]), and only then are the items taken of it deleted on the relay.
 * - **An item taken whose delete did not go**, as it waited, failed or was not sent, is
 *   remembered while the app runs, of at most [NATIVE_FETCH_SKIPPED_LIMIT] slots and
 *   [RelayMailboxQueueLimits.MAX_ITEMS] items a slot: the next read of its slot deletes it first
 *   and does not fetch it again. One let go of past those bounds, or after a restart or a crash,
 *   is fetched again, and changes nothing.
 * - **An item that is not taken** is deleted where it cannot be taken; one of a format this
 *   build does not read is left, and remembered while the app runs ([NATIVE_FETCH_SKIPPED_LIMIT]).
 *   So is one taken where something inside waits: what this build cannot read waits in the item
 *   it came in, and the rest of it, taken, is not taken again. It is
 *   remembered only once what its giver showed is stored: a read cancelled before, by a change
 *   of connection for one, leaves it to the next round, which fetches it again and stores that.
 *   A device that has stopped takes nothing more: each item is deleted
 *   unread.
 *   A fetch of an item gone meanwhile, or a request that fails, goes on with the next; a full
 *   relay, an allowance, a ticket refused or a relay without the kind ends the round. The
 *   rotation goes on from the last giver of the window read before it: where it stands is kept
 *   as the round goes, after each batch of them, so that a round cut short keeps what it read.
 *   A listing of the window that failed goes to the retries, and the rotation moves past it;
 *   where they have no room, or the relay refused it, it holds the rotation there. One of an
 *   active giver does not.
 * - **A device that stopped** fetches as background work, its active givers' slots too: from the
 *   request after the item that stopped it, where one of this round did. A fetch ahead asked
 *   before it and not answered yet is asked again as background work.
 * - A slot is read up to the relay's cap of items, and no more once more than [refusedLimit]
 *   objects of it were refused in the round. Up to [NATIVE_FETCH_AHEAD] of its items are
 *   fetched ahead, and still taken, and deleted, oldest first.
 * - **With the relay's batches** ([RelayMailboxQueueLimits.batch]) the slots are listed many
 *   to a request, and the items taken or deleted unread are deleted many to a request, once a
 *   batch is full or the round has read every slot, as active work where one is of an active
 *   giver. A relay that refuses a batch is asked one slot or item at a time for the rest of the
 *   round, from the first slot of the batch it refused. A round the relay ended for this
 *   address's allowance deletes nothing more.
 *
 * Nothing of a slot, a ticket, a key or an item is logged or put in a message.
 */
class NativeMailboxFetch(
    private val db: VaultDatabaseManager,
    private val primitives: Primitives,
    private val sessions: NativeSessions,
    private val clock: Clock,
    private val ends: NativeItemEndsListener = NativeItemEndsListener.None,
    private val refusedLimit: Int = NATIVE_FETCH_REFUSED_LIMIT,
    private val silentSpanMs: Long = NATIVE_FETCH_SILENT_SPAN_MS,
    private val silentMost: Int = NATIVE_FETCH_SILENT_MOST,
) {
    private companion object {
        const val TAG = "NativeMailbox"
    }

    private val items = MailboxItems(primitives)

    private val lock = SynchronizedObject()

    /** The items of another format, by account, slot and entry, oldest first. Under [lock]. */
    private val skipped = NativeMailboxWaits()

    /**
     * The items that held something the intake put off, by account, slot and entry, to the day:
     * left on the relay, and not fetched again before the day changes, whichever way the clock
     * moves. One is put here only once what its giver showed is
     * stored: a read cancelled before leaves it to the next round. Under [lock].
     */
    private val putOff = LinkedHashMap<String, Long>()

    /**
     * The items of each slot, by account and slot, that a round took or deleted unread, what
     * their giver showed stored, and whose delete did not go yet: the next read of the slot
     * deletes them first, and does not fetch them. One is let go of once its delete went, or it is
     * no longer listed. At most [NATIVE_FETCH_SKIPPED_LIMIT] slots, the oldest let go of first, of
     * at most [RelayMailboxQueueLimits.MAX_ITEMS] each. Under [lock].
     */
    private val undeleted = LinkedHashMap<String, LinkedHashSet<String>>()

    /** The givers of each account as its last round read them, kept while its state number stays. Under [lock]. */
    private val givers = HashMap<String, NativeFetchGivers>()

    /** TEST ONLY: told the secret and the keys a round made, which it wipes before it returns. */
    internal var onSecrets: ((ByteArray, SealingKeys) -> Unit)? = null

    /** Active and already scheduled givers take no extra retry slots. Leave overflow for the next round. */
    private fun released(
        accountId: String,
        inputs: NativeFetchInputs,
    ): Set<Id> {
        if (inputs.givers.minimum <= 1uL) return emptySet()
        val scheduled = inputs.givers.active.mapTo(inputs.retry.toHashSet()) { it.id }
        val room = NATIVE_FETCH_RETRY_MOST - inputs.retry.size
        return synchronized(lock) { skipped.release(accountId, inputs.givers.minimum, scheduled, room) }
    }

    /**
     * One round of fetching for the account [accountId] on [queue], the relay's queue slots,
     * under [ticket], the ticket of the link's connection, by the relay's [limits]. Rounds of
     * one account must not overlap: the caller runs them one after the other. Once [nextDue]
     * holds, the next round of the account is due: no more slots of givers that are not active
     * are listed or read, and a listing, fetch or delete of them that waits for the relay's
     * budget gives way.
     */
    @Suppress("ReturnCount") // No account, a secret that does not read, or the round.
    suspend fun round(
        accountId: String,
        queue: RelayMailboxQueue,
        ticket: String,
        limits: RelayMailboxQueueLimits,
        nextDue: StateFlow<Boolean> = MutableStateFlow(false),
        onChanged: () -> Unit = {},
    ): NativeFetchRound {
        val now = clock.now().toEpochMilliseconds()
        val known = synchronized(lock) { givers[accountId] }
        val inputs = db.mutate(TAG) {
            it.transactionWithResult { readFetchInputs(it, accountId, primitives, known, sessions.snapshots) }
        }.bind()
        synchronized(lock) {
            if (inputs != null) givers[accountId] = inputs.givers else givers -= accountId
        }
        if (inputs == null) return NativeFetchRound(end = NativeFetchEnd.NoAccount)
        val unit = if (limits.batch != null) RELAY_QUEUE_LIST_SLOTS_PER_UNIT else 1
        val plan = inputs.plan(now, silentSpanMs, silentMost, unit, released(accountId, inputs))
        val secret = inputs.secret() ?: return NativeFetchRound(end = NativeFetchEnd.NoAccount)
        var keys: SealingKeys? = null
        try {
            val mine = SealingKeys.of(primitives, secret).also { keys = it }
            onSecrets?.invoke(secret, mine)
            val slotOf = { giver: NativeFetchGiver, active: Boolean, silentAt: Int? ->
                RelayNames.of(primitives, mine, giver.sessionKey, inputs.account, inputs.me, giver.id)
                    ?.let { names ->
                        names.signalKey.fill(0)
                        Slot(giver.id, names.fromPeer.toByteArray().toHexString(), active, silentAt)
                    }
            }
            val active = plan.active.mapNotNull { slotOf(it, true, null) }
            // Preserve positions even where a slot cannot be named. The cursor must stop at that gap.
            val rotation = plan.rotation.mapIndexed { index, giver -> slotOf(giver, false, index) }
            val retry = plan.retry.mapNotNull { giver ->
                val at = plan.retryPositions[giver.id]
                if (at == null) slotOf(giver, false, null) else rotation[at]
            }
            val window = rotation.subList(0, plan.window.size).filterNotNull()
            val catchUp = rotation.subList(plan.window.size, rotation.size).filterNotNull()
            secret.fill(0)
            // Where the rotation stands is kept as the round goes, so a round cut short keeps it.
            val checkpoint: suspend (Int, List<Id>) -> Unit = { read, retrying ->
                saveCursor(accountId, plan.cursorAfter(read, now, silentSpanMs), retrying)
            }
            val work = Round(
                accountId,
                queue,
                ticket,
                limits,
                inputs,
                mine,
                checkpoint,
                plan.retry.map { it.id },
                Rotation(rotation.size, nextDue),
                onChanged,
            )
            val end = try {
                withContext(work.gate) { work.readAll(active, retry, window, catchUp) } ?: NativeFetchEnd.Done
            } catch (_: StorageOff) {
                NativeFetchEnd.NoAccount
            }
            return work.result(end)
        } finally {
            secret.fill(0)
            keys?.wipe()
        }
    }

    /**
     * Keeps where the rotation of the givers of [accountId] that are not active stands, in its
     * state, where it moved ([cursor] not null), and the givers whose listing failed, [retry], to
     * be tried again first: in one transaction.
     */
    private suspend fun saveCursor(
        accountId: String,
        cursor: NativeFetchCursor?,
        retry: List<Id>,
    ) {
        db.mutate(TAG) { database ->
            database.transaction {
                val queries = database.nativeAccountStateQueries
                if (cursor != null) {
                    queries.updateFetchCursor(
                        cursor = cursor.last.toByteArray(),
                        cursorAt = cursor.at,
                        accountId = accountId,
                    )
                }
                queries.updateFetchRetry(retry = encodeIds(retry), accountId = accountId)
            }
        }.bind()
    }

    /**
     * The slot of the items [giver] leaves this device; [active] where the giver is; [silentAt],
     * its place in the rotation (window and catch-up), including when read first as a retry.
     */
    private class Slot(
        val giver: Id,
        val name: String,
        val active: Boolean,
        val silentAt: Int?,
    ) {
        override fun toString(): String = "Slot"
    }

    /**
     * What one item came to: the objects of it refused; how it ends the round, if it does;
     * whether it is to be deleted on the relay, [delete]; whether it is left there and not
     * fetched again while the app runs, once what its giver showed is stored, [waits]; and
     * whether it is left there and not fetched again that day, once that is stored, [putOff].
     */
    private class Step(
        val refused: Int = 0,
        val end: NativeFetchEnd? = null,
        val delete: Boolean = false,
        val waits: Boolean = false,
        val minimum: ULong? = null,
        val putOff: Boolean = false,
    )

    /**
     * The rotation of a round: its [size], the window and what it catches up on; and [nextDue],
     * which holds once the account's next round is due.
     */
    private class Rotation(
        val size: Int,
        val nextDue: StateFlow<Boolean>,
    ) {
        override fun toString(): String = "Rotation($size)"
    }

    /** What became of one item fetched. */
    private sealed interface Outcome {
        class Taken(val answer: NativeItemAnswer.Taken) : Outcome

        /** Not taken, and deleted on the relay. */
        data object Deleted : Outcome

        /** Of another format: left on the relay. */
        data object Left : Outcome

        /** The account is gone. */
        data object NoAccount : Outcome

        /** The device has stopped: it takes nothing more, and the item is deleted on the relay unread. */
        data object Stopped : Outcome
    }

    private class StorageOff : CancellationException("Mailbox disabled")

    /** The work of one round. */
    // A round's account, relay, ticket, limits, inputs and keys; its listing, items and deletes.
    @Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
    private inner class Round(
        private val accountId: String,
        private val queue: RelayMailboxQueue,
        private val ticket: String,
        private val limits: RelayMailboxQueueLimits,
        private val inputs: NativeFetchInputs,
        private val keys: SealingKeys,
        /**
         * Keeps where the rotation stands once the first so many givers of the window were read,
         * and the givers whose listing failed, to be tried again first.
         */
        private val checkpoint: suspend (Int, List<Id>) -> Unit,
        /** Of the givers whose listing failed as kept, those that are still givers that are not active. */
        retrying: List<Id>,
        private val rotation: Rotation,
        private val onChanged: () -> Unit,
    ) {
        // Check at each request and, through the paced queue, again after a budget wait.
        // The vault lock never spans network I/O.
        val gate = RelayQueueGate {
            val enabled = db.mutate(TAG) { linkableToken(it, accountId)?.relayStorage == true }.bind()
            if (!enabled) throw StorageOff()
        }

        private var taken = 0
        private var deleted = 0
        private var left = 0
        private var failed = 0
        private var refusedAll = 0
        private var changed = false

        /** When the relay said to try again, of the answer that ended the round. */
        private var retryAfterSeconds: Long? = null

        /** The answer that ended the round was that this address is over the relay's allowance. */
        private var rateLimited = false

        /** The relay's batches, while it takes them. */
        private var batch = limits.batch

        /** The items to delete in a batch, once it is full or the round has read every slot. */
        private val pending = mutableListOf<Pair<RelayQueueRef, String>>()

        /** An item of [pending] is of an active giver: their batch goes as active work. */
        private var pendingActive = false

        /**
         * This device stopped: as the round began, or as an item it took stopped it. It takes
         * nothing more, and deletes each item unread: its work is background work from then on.
         */
        private var stopped = inputs.givers.stopped

        /**
         * The givers of the rotation that were read, by their place in it: listed and read, or as
         * much of it as a round reads, or its listing failed and it is in [retry]. One whose
         * listing the relay refused, or that [retry] has no room for, is not, and holds
         * [silentRead] there. A listing of an active giver's slot that failed holds nothing.
         */
        private val silentDone = BooleanArray(rotation.size)

        /** The givers of the round's rotation read, the first of them in order: up to the first not in [silentDone]. */
        private var silentRead = 0

        /**
         * What the slots of givers that are not active are read under: a fetch or a delete of
         * them that waits for the relay's budget gives way once the account's next round is due.
         */
        private val reading = RelayQueueYield(rotation.nextDue)

        /** [silentRead] as [checkpoint] last kept it. */
        private var silentKept = 0

        /**
         * The givers that are not active whose listing failed, at most [NATIVE_FETCH_RETRY_MOST]:
         * each is tried again first in the next round, until one lists it.
         */
        private val retry = retrying.toCollection(LinkedHashSet())

        /** [retry] changed since [checkpoint] last kept it: one kept is a giver that is not active no more. */
        private var retryChanged = retry.size != inputs.retry.size

        fun result(end: NativeFetchEnd) = NativeFetchRound(
            taken = taken,
            deleted = deleted,
            left = left,
            failed = failed,
            refused = refusedAll,
            changed = changed,
            end = end,
            retryAfterSeconds = retryAfterSeconds.takeIf { end == NativeFetchEnd.RetryLater },
        )

        /**
         * Reads the items of the slots of [active] givers, as active work, then of those whose
         * listing failed before, [retrying], then of the [window] of the rotation, and of the
         * slots it [catchUp]s on while the relay's budget lets a listing go at once; then deletes
         * what is due. A giver of the rotation that [retrying] read is not listed again. Once the
         * account's next round is due ([Rotation.nextDue]), no more of the givers that are not
         * active is read. How the round ends, or null. Where the rotation stands is kept as the
         * window is read ([keep]), and as it ends.
         */
        suspend fun readAll(
            active: List<Slot>,
            retrying: List<Slot>,
            window: List<Slot>,
            catchUp: List<Slot>,
        ): NativeFetchEnd? {
            var end = readSlots(active) ?: try {
                withContext(reading) {
                    readSlots(retrying)
                        ?: readSlots(unread(window))
                        // Only catch-up listings give way on the first budget wait.
                        ?: readSlots(unread(catchUp), RelayQueueYield(MutableStateFlow(true)))
                }
            } catch (_: RelayQueueYielded) {
                // Keep completed slots of a partial batch before the final deletes can suspend.
                keep()
                null
            }
            // What was taken is stored: its deletes go, unless the relay refuses this connection,
            // or this address for now, which the next round's fetches find again.
            if (mayDelete(end)) end = flushOrGiveWay() ?: end
            keep(force = true)
            return end
        }

        /**
         * [flush], where the deletes of givers that are not active alone wait for the relay's
         * budget once the account's next round is due, as [reading]: they give way then, and the
         * next read of each slot deletes its items ([undeleted]).
         */
        private suspend fun flushOrGiveWay(): NativeFetchEnd? = try {
            withContext(reading) { flush() }
        } catch (_: RelayQueueYielded) {
            null
        }

        /**
         * The priority of a request for the slot of an [active] giver or not: active work, but
         * where this device [stopped], as it is from the request after the item that stopped it.
         */
        private fun priorityOf(active: Boolean): RelayQueuePriority =
            if (active && !stopped) RelayQueuePriority.Active else RelayQueuePriority.Background

        /**
         * The items taken may be deleted after the round ended so: not where the relay refused
         * this connection or address.
         */
        private fun mayDelete(end: NativeFetchEnd?): Boolean =
            end == null || (end == NativeFetchEnd.RetryLater && !rateLimited)

        /** Skip positions completed during retries, including failures already kept for the next round. */
        private fun unread(slots: List<Slot>): List<Slot> = slots.filterNot { silentDone[checkNotNull(it.silentAt)] }

        /**
         * Lists the [slots] a group at a time, as many to a request as the relay's batch takes
         * now, one where it refused a batch, and reads each; how the round ends, or null. A
         * group whose batch list the relay refused is listed again from its first slot, one slot
         * to a request. Only the listing uses [listing] in place of the scan's budget rule.
         */
        private suspend fun readSlots(
            slots: List<Slot>,
            listing: CoroutineContext = EmptyCoroutineContext,
        ): NativeFetchEnd? {
            var at = 0
            while (at < slots.size) {
                giveWayIfDue(slots[at])
                val many = batch
                val group = slots.subList(at, minOf(slots.size, at + (many?.slots ?: 1)))
                val refs = group.map { RelayQueueRef(ticket, it.name) }
                val answer = withContext(priorityOf(group.first().active) + listing) {
                    if (many != null) {
                        gate.pass()
                        queue.listMany(refs)
                    } else {
                        queue.listEach(refs)
                    }
                }
                if (many != null && answer == RelayQueueResult.Unsupported) {
                    batch = null
                    continue
                }
                at += group.size
                readGroup(group, answer)?.let { return it }
                keep()
            }
            return null
        }

        /** Stop before listing another group or starting another slot in a group already listed. */
        private fun giveWayIfDue(slot: Slot) {
            if (!slot.active && rotation.nextDue.value) throw RelayQueueYielded()
        }

        /**
         * Keeps where the rotation stands ([checkpoint]) where more givers of the window were read
         * since it last did: after each batch, or each [NATIVE_FETCH_CHECKPOINT_SLOTS] listed one
         * by one, or with [force] as the round ends.
         */
        private suspend fun keep(force: Boolean = false) {
            val read = silentRead
            val due = read > silentKept &&
                (force || batch != null || read - silentKept >= NATIVE_FETCH_CHECKPOINT_SLOTS)
            if (!due && !(force && retryChanged)) return
            checkpoint(read, retry.toList())
            silentKept = read
            retryChanged = false
        }

        /**
         * Reads each slot of [group], listed as [answer]; how the round ends, or null. Once the
         * account's next round is due, no other slot of a giver that is not active is read
         * and the rotation stands at the first slot left unread.
         */
        private suspend fun readGroup(
            group: List<Slot>,
            answer: RelayQueueResult<List<List<RelayQueueEntry>>>,
        ): NativeFetchEnd? {
            if (answer !is RelayQueueResult.Done) {
                // A listing that failed: the next slots are read still, unless it ends the round.
                val end = endOf(answer)
                if (end == null) group.forEach(::listingFailed)
                return end
            }
            return group.zip(answer.value).firstNotNullOfOrNull { (slot, listed) ->
                giveWayIfDue(slot)
                read(slot, listed).also { end -> if (end == null) slotRead(slot) }
            }
        }

        /**
         * The listing of [slot] failed, and the round goes on. One of the window is tried again
         * first next round, and the rotation goes on past it; one that the retries have no room
         * for holds it there. One of the retries stays one, and the rotation does not list it
         * again.
         */
        private fun listingFailed(slot: Slot) {
            val at = slot.silentAt ?: return
            if (retryLater(slot.giver)) readAt(at)
        }

        /** [slot] was listed and read: of a giver that is not active, it leaves the retries. */
        private fun slotRead(slot: Slot) {
            slot.silentAt?.let(::readAt)
            if (!slot.active && retry.remove(slot.giver)) retryChanged = true
        }

        /** The giver at [at] in the rotation was read: [silentRead] goes past each read in order. */
        private fun readAt(at: Int) {
            silentDone[at] = true
            while (silentRead < silentDone.size && silentDone[silentRead]) silentRead += 1
        }

        /** [giver]'s listing failed: it is tried again first next round, where [retry] has room; `false` where not. */
        private fun retryLater(giver: Id): Boolean = when {
            giver in retry -> true

            retry.size >= NATIVE_FETCH_RETRY_MOST -> false

            else -> {
                retry += giver
                retryChanged = true
                true
            }
        }

        /**
         * Deletes the items [entries] of [ref], of the slot of an [active] giver or not, once what
         * each brought is stored: now, one by one, or with the batch, which goes once it is full.
         * Each one deleted is let go of ([deleted]).
         */
        private suspend fun deleteTaken(
            ref: RelayQueueRef,
            entries: List<String>,
            active: Boolean,
        ): NativeFetchEnd? {
            val batch = batch ?: return entries.firstNotNullOfOrNull { entry ->
                withContext(priorityOf(active)) {
                    gate.pass()
                    queue.delete(ref, entry)
                }.also { if (it is RelayQueueResult.Done) deleted(listOf(ref to entry)) }
                    .takeIf { it !is RelayQueueResult.Done }
                    ?.let(::endOf)
            }
            entries.forEach { pending += ref to it }
            if (active) pendingActive = true
            return if (pending.size >= batch.items) flush() else null
        }

        /**
         * Deletes the items [pending]: a batch at a time, while the relay takes them; else one by
         * one. As active work where one of them is an active giver's.
         */
        private suspend fun flush(): NativeFetchEnd? {
            if (pending.isEmpty()) return null
            val items = pending.toList()
            val priority = priorityOf(pendingActive)
            pending.clear()
            pendingActive = false
            return withContext(priority) {
                var end: NativeFetchEnd? = null
                for (chunk in items.chunked(batch?.items ?: items.size)) {
                    end = deleteChunk(chunk)
                    if (end != null) break
                }
                end
            }
        }

        /** Deletes the items of [chunk]: in one batch, while the relay takes them; else one by one. */
        private suspend fun deleteChunk(chunk: List<Pair<RelayQueueRef, String>>): NativeFetchEnd? {
            val answer = if (batch != null) {
                gate.pass()
                queue.deleteMany(chunk)
            } else {
                RelayQueueResult.Unsupported
            }
            val done = when (answer) {
                is RelayQueueResult.Done -> answer

                RelayQueueResult.Unsupported -> {
                    batch = null
                    queue.deleteEach(chunk)
                }

                else -> answer
            }
            return when (done) {
                // Those it could not delete stay on the relay: the next read of their slot deletes them.
                is RelayQueueResult.Done -> null.also {
                    failed += done.value.size
                    deleted(chunk.filterIndexed { index, _ -> index !in done.value })
                }

                else -> endOf(done)
            }
        }

        /**
         * Reads the [listed] items of [slot], each entry once; null to go on with the next slot,
         * else how the round ends. The items taken before whose delete did not go ([undeleted])
         * are deleted first, and not fetched. What the giver showed is stored ([tellShown]) before
         * any item of it is deleted on the relay, or one where something waits or was put off is
         * passed over by later rounds: a crash or a cancellation between leaves the items, which
         * the next round takes again. A fetch that gives way ([RelayQueueYielded]) ends the read
         * there, and it throws so, once what the items taken showed is stored and their deletes
         * are kept for the next read of the slot.
         */
        @Suppress("CyclomaticComplexMethod", "LongMethod") // The fetches ahead, and what each item came to.
        private suspend fun read(
            slot: Slot,
            listed: List<RelayQueueEntry>,
        ): NativeFetchEnd? {
            val ref = RelayQueueRef(ticket, slot.name)
            var refused = 0
            var end: NativeFetchEnd? = null
            var yielded = false
            val shown = Shown()
            val all = listed.map { it.entry }
            val taken = undeletedOf(slot, all)
            if (taken.isNotEmpty()) deleteTaken(ref, taken.toList(), slot.active)?.let { return it }
            val entries = all
                .take(limits.items)
                .filterNot { entry -> entry in taken || keyOf(slot, entry).let { isSkipped(it) || isPutOffToday(it) } }
            val deletes = mutableListOf<String>()
            val waiting = mutableMapOf<String, ULong?>()
            val putOff = mutableListOf<String>()
            coroutineScope {
                // The next items are fetched while one is taken; they are taken in order.
                val ahead = ArrayDeque<Deferred<RelayQueueResult<RelayQueueItem>?>>()

                // The storage check can suspend. Do it in order, then start the request
                // immediately so a later entry cannot spend this one's budget first.
                suspend fun fetchAhead(entry: String): Deferred<RelayQueueResult<RelayQueueItem>?> {
                    gate.pass()
                    return async(start = CoroutineStart.UNDISPATCHED) { fetch(ref, entry, slot.active) }
                }
                var next = 0
                var at = 0
                while (end == null && refused <= refusedLimit && at < entries.size) {
                    while (ahead.size < NATIVE_FETCH_AHEAD && next < entries.size) {
                        ahead += fetchAhead(entries[next++])
                    }
                    val entry = entries[at++]
                    val wasStopped = stopped
                    val answer = ahead.removeFirst().await()
                    if (answer == null) {
                        yielded = true
                        break
                    }
                    val step = item(slot, entry, answer, shown)
                    end = step.end
                    refused += step.refused
                    if (step.delete) deletes += entry
                    if (step.waits) waiting[entry] = step.minimum
                    if (step.putOff) putOff += entry
                    if (stopped && !wasStopped && slot.active) {
                        // Cancel every pending active request before any background retry.
                        // Its storage check can suspend and let another active waiter spend the budget.
                        val ready = ahead.map { fetching ->
                            if (fetching.isCompleted) {
                                fetching
                            } else {
                                fetching.cancel()
                                null
                            }
                        }
                        ahead.clear()
                        ready.forEachIndexed { index, fetching ->
                            ahead += fetching ?: fetchAhead(entries[at + index])
                        }
                    }
                }
                ahead.forEach { it.cancel() }
            }
            if (shown.took) tellShown(slot.giver, shown)
            // Only now: where the read is cancelled before, the next fetches them again and stores what they showed.
            synchronized(lock) {
                waiting.forEach { (entry, minimum) ->
                    skipped.remember(keyOf(slot, entry), accountId, slot.giver, minimum)
                }
            }
            putOff.forEach { entry -> rememberPutOff(keyOf(slot, entry)) }
            keepUndeleted(slot, deletes)
            if (yielded) throw RelayQueueYielded()
            if (deletes.isNotEmpty() && mayDelete(end)) {
                val gone = deleteTaken(ref, deletes, slot.active)
                if (end == null) end = gone
            }
            return end
        }

        /**
         * Fetches the item [entry] of [ref], of the slot of an [active] giver or not, at its
         * priority now ([priorityOf]); a request that threw failed as the network would. Null
         * where it gave way to the account's next round ([reading]): no request went.
         */
        private suspend fun fetch(
            ref: RelayQueueRef,
            entry: String,
            active: Boolean,
        ): RelayQueueResult<RelayQueueItem>? = try {
            withContext(priorityOf(active)) { queue.fetch(ref, entry, limits.itemBytes) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RelayQueueYielded) {
            null
        } catch (_: Exception) {
            RelayQueueResult.Failed(RelayMailboxError.NETWORK)
        }

        /**
         * What the giver showed in the newest of its items taken that showed any ends; [took]
         * where an item of it was taken at all; and what each item taken asked for, [asks].
         */
        private inner class Shown {
            var took = false
            var ends: Ends = Ends.None
            val asks = LinkedHashSet<Id>()

            /** [outcome] is the newest item taken. */
            fun taken(outcome: NativeItemAnswer.Taken) {
                took = true
                if (!outcome.shown.isEmpty) ends = outcome.shown
                asks += outcome.asks
            }
        }

        /**
         * Records [giver] as met, since an item it left shows it was online, and tells [ends] what
         * it [shown], once its slot was read or the read gave way, in a transaction of its own:
         * before any item taken of it is deleted on the relay. Met counts for whom the mailbox
         * leaves items and for the rooms (`give.mailboxReceivers`, `give.rooms`): a device in
         * regular use that never opens a session with this one still counts as met.
         */
        private suspend fun tellShown(
            giver: Id,
            shown: Shown,
        ) {
            db.mutate(TAG) { database ->
                database.transaction {
                    NativePeers(database, accountId).recordMet(giver, clock.now())
                    ends.shown(database, accountId, giver, shown.ends, shown.asks.toList(), this)
                }
            }.bind()
        }

        /**
         * Takes the item [entry] of [slot], fetched as [answer]: what it came to, and whether it
         * is to be deleted, once what the giver showed is stored.
         */
        @Suppress("ReturnCount", "CyclomaticComplexMethod") // Each way an item is passed over, left, or ends the round.
        private suspend fun item(
            slot: Slot,
            entry: String,
            answer: RelayQueueResult<RelayQueueItem>,
            shown: Shown,
        ): Step {
            val key = keyOf(slot, entry)
            val body = when (answer) {
                is RelayQueueResult.Done -> answer.value.body

                // Gone meanwhile: deleted by another round, or expired.
                RelayQueueResult.NotFound -> return Step()

                // Bytes that are not the item named: they never open, and come back each round.
                RelayQueueResult.Mismatch -> null

                else -> return Step(end = endOf(answer))
            }
            val outcome = body?.let { take(slot.giver, it) } ?: Outcome.Deleted
            val intake = (outcome as? Outcome.Taken)?.answer
            // This device stopped: what the round asks of the relay from now on is background work.
            if (outcome == Outcome.Stopped || intake?.stopped == true) stopped = true
            val refused = when (outcome) {
                Outcome.NoAccount -> return Step(end = NativeFetchEnd.NoAccount)

                // A device that has stopped takes nothing more: what is left for it goes unread.
                Outcome.Stopped -> {
                    deleted += 1
                    0
                }

                Outcome.Left -> {
                    synchronized(lock) { skipped.remember(key, accountId, slot.giver, null) }
                    left += 1
                    return Step()
                }

                Outcome.Deleted -> {
                    deleted += 1
                    1
                }

                is Outcome.Taken -> took(outcome.answer, shown)
            }
            refusedAll += refused
            // Something of it was put off: it stays on the relay, and is fetched again another day,
            // once what the giver showed is stored.
            if (intake?.putOff == true) return Step(refused, putOff = true)
            // Leave the item on the relay until its required minimum is committed, or until
            // restart for an unknown reader. Save what the giver showed before skipping it.
            if (intake?.waits == true) {
                left += 1
                return Step(refused, waits = true, minimum = intake.formatWait.minimum)
            }
            // What it held is stored: it is deleted on the relay once what the giver showed is.
            return Step(refused, delete = true)
        }

        /**
         * Of [taken], what this device asks nobody for again: its statements refused for good,
         * and, where it waits on the relay, those of its statements this build cannot read.
         */
        private fun notAsked(taken: NativeItemAnswer.Taken) {
            sessions.statementAsks.refused(accountId, taken.refusedStatements)
            if (taken.waits) {
                sessions.statementAsks.unreadable(accountId, taken.waitingStatements)
                sessions.statementAsks.defer(accountId, taken.formatWait)
            }
        }

        /** The key of the item [entry] of [slot] in what the app remembers while it runs. */
        private fun keyOf(
            slot: Slot,
            entry: String,
        ): String = "$accountId/${slot.name}/$entry"

        /**
         * Of [listed], the entries of [slot] taken before whose delete did not go ([undeleted]);
         * those no longer listed are let go of.
         */
        private fun undeletedOf(
            slot: Slot,
            listed: List<String>,
        ): Set<String> = synchronized(lock) {
            val key = "$accountId/${slot.name}"
            val held = undeleted[key] ?: return@synchronized emptySet()
            held.retainAll(listed.toHashSet())
            if (held.isEmpty()) undeleted.remove(key)
            held.toSet()
        }

        /** [entries] of [slot] were taken, what their giver showed stored: they wait for their delete ([undeleted]). */
        private fun keepUndeleted(
            slot: Slot,
            entries: List<String>,
        ) {
            if (entries.isEmpty()) return
            synchronized(lock) {
                val held = undeleted.getOrPut("$accountId/${slot.name}") { LinkedHashSet() }
                held += entries
                while (held.size > RelayMailboxQueueLimits.MAX_ITEMS) held.remove(held.first())
                if (undeleted.size > NATIVE_FETCH_SKIPPED_LIMIT) undeleted.remove(undeleted.keys.first())
            }
        }

        /** [items] were deleted on the relay: they are let go of ([undeleted]). */
        private fun deleted(items: List<Pair<RelayQueueRef, String>>) {
            synchronized(lock) {
                items.forEach { (ref, entry) ->
                    val key = "$accountId/${ref.slot}"
                    val held = undeleted[key] ?: return@forEach
                    held -= entry
                    if (held.isEmpty()) undeleted.remove(key)
                }
            }
        }

        /** [outcome], an item taken, is counted, and what it showed kept in [shown]; returns the objects refused. */
        private fun took(
            outcome: NativeItemAnswer.Taken,
            shown: Shown,
        ): Int {
            taken += 1
            shown.taken(outcome)
            if (outcome.changed) changed = true
            return outcome.refused
        }

        /**
         * How an answer that is not [RelayQueueResult.Done] ends the round: null, and counted as
         * failed, where the round goes on.
         */
        private fun endOf(answer: RelayQueueResult<*>): NativeFetchEnd? = when (answer) {
            is RelayQueueResult.RetryLater -> {
                retryAfterSeconds = answer.retryAfterSeconds
                rateLimited = answer.error == RelayMailboxError.RATE_LIMITED
                NativeFetchEnd.RetryLater
            }

            is RelayQueueResult.SlotFull -> {
                retryAfterSeconds = answer.retryAfterSeconds
                NativeFetchEnd.RetryLater
            }

            RelayQueueResult.TicketRequired -> NativeFetchEnd.TicketRequired

            RelayQueueResult.Unsupported -> NativeFetchEnd.Unsupported

            is RelayQueueResult.Done,
            RelayQueueResult.NotFound,
            is RelayQueueResult.TooLarge,
            RelayQueueResult.Mismatch,
            is RelayQueueResult.Failed,
            -> null.also { failed += 1 }
        }

        /** Opens [body], an item [giver] left, outside the lock, and takes it under the lock. */
        @Suppress("ReturnCount") // Each step of opening an item.
        private suspend fun take(
            giver: Id,
            body: ByteArray,
        ): Outcome {
            val unsigned = when (val read = items.open(body, keys, inputs.account, giver, inputs.me)) {
                is ItemRead.Ok -> read.value
                is ItemRead.OtherFormat -> return Outcome.Left
                else -> return Outcome.Deleted
            }
            val read = NativeReadItem(giver, unsigned, sessions.arrivals.read(unsigned.bundle))
            // A retry will see no change. Tell both the link and the sessions once the lock
            // is released, even if the round was cancelled after the transaction committed.
            var committedChange = false
            val answer = try {
                sessions.takingRemovals { removals ->
                    db.mutate(TAG) { database ->
                        val context = currentCoroutineContext()
                        sessions.arrivals.takeItemIn(database, accountId, read, clock.now(), removals) {
                            context.ensureActive()
                        }.also { committedChange = (it as? NativeItemAnswer.Taken)?.changed == true }
                    }.bind()
                }
            } finally {
                if (committedChange) {
                    onChanged()
                    sessions.changed(accountId)
                }
            }
            (answer as? NativeItemAnswer.Taken)?.let(::notAsked)
            return when (answer) {
                is NativeItemAnswer.Taken -> Outcome.Taken(answer)
                NativeItemAnswer.NotRead, NativeItemAnswer.BadSignature -> Outcome.Deleted
                NativeItemAnswer.NoAccount -> Outcome.NoAccount
                NativeItemAnswer.Stopped -> Outcome.Stopped
            }
        }
    }

    private fun isSkipped(key: String): Boolean = synchronized(lock) { key in skipped }

    private fun isPutOffToday(key: String): Boolean = synchronized(lock) {
        putOff[key] == intakeDay(clock.now())
    }

    private fun rememberPutOff(key: String) {
        synchronized(lock) {
            putOff[key] = intakeDay(clock.now())
            if (putOff.size > NATIVE_FETCH_SKIPPED_LIMIT) putOff.remove(putOff.keys.first())
        }
    }

    override fun toString(): String = "NativeMailboxFetch"
}

// ---------------------------------------------------------------------------- the givers

/** A device that may leave this one items: its `deviceAdd`'s id and `sessionKey`. */
internal class NativeFetchGiver(
    val id: Id,
    val sessionKey: PublicBytes,
) {
    override fun toString(): String = "NativeFetchGiver"
}

/**
 * The devices that may leave the device [me] of the account [account] items, as the account's
 * state numbered [stateNumber] has them: the [active] ones and those that are not, [notActive],
 * each by id; and whether [me] [stopped], not active itself. A round keeps them while the number
 * is the same, so their keys are read once.
 */
@Suppress("LongParameterList") // The state, the two devices, the givers, and whether it stopped.
internal class NativeFetchGivers(
    val stateNumber: Long,
    val account: Id,
    val me: Id,
    val active: List<NativeFetchGiver>,
    val notActive: List<NativeFetchGiver>,
    val stopped: Boolean = false,
    val minimum: ULong = 1uL,
) {
    /** These are the givers of [token]'s device at the state numbered [stateNumber]. */
    fun isOf(
        token: NativeAccountToken,
        stateNumber: Long,
    ): Boolean = this.stateNumber == stateNumber &&
        account == Id.parseHex(token.account) &&
        token.device?.let(Id::parseHex) == me

    override fun toString(): String = "NativeFetchGivers(${active.size} active, ${notActive.size} not)"

    companion object {
        /**
         * The givers of [store]'s device, inside the caller's transaction, at the state numbered
         * [stateNumber]: every device whose `deviceAdd` it holds, counting, not active or kept
         * beside a header ([mailGivers]), with the `sessionKey` of its `deviceAdd`, all read at once.
         * Null where the device is not the account's.
         */
        fun read(
            store: NativeAccountStore,
            stateNumber: Long,
        ): NativeFetchGivers? {
            val statements = store.statements()
            val me = statements.device ?: return null
            val giverState = store.giverState()
            val active = mutableListOf<NativeFetchGiver>()
            val others = mutableListOf<NativeFetchGiver>()
            val givers = mailGivers(statements)
            givers.zip(store.deviceFieldsOfEach(givers)).forEach { (id, fields) ->
                val sessionKey = fields?.sessionKey ?: return@forEach
                val giver = NativeFetchGiver(id, sessionKey)
                if (giverState.isNotActive(id)) others += giver else active += giver
            }
            val stopped = !giverState.state.isActive(me)
            return NativeFetchGivers(
                stateNumber,
                statements.account.host,
                me,
                active,
                others,
                stopped,
                giverState.state.minimumVersion,
            )
        }
    }
}

/**
 * Where the rotation of the givers that are not active stands: [last], the id of the last one a
 * round read, and [at], the time in milliseconds the rotation caught up to; the next round reads
 * the ones due since, from the one after [last].
 */
internal class NativeFetchCursor(
    val last: Id,
    val at: Long,
) {
    override fun toString(): String = "NativeFetchCursor($at)"
}

/**
 * What one round reads, in order: the [active] givers, then of those that are not active the
 * ones whose listing failed before, [retry], then the [window] of the rotation, and past it, while
 * the relay's budget lets a listing go at once, those it [catchUp]s on. [silent] is how many
 * givers are not active; [from], when the rotation was caught up to; [due], how many of them were
 * due since.
 */
@Suppress("LongParameterList") // The givers of each part, and where the rotation stands.
internal class NativeFetchPlan(
    val active: List<NativeFetchGiver>,
    val window: List<NativeFetchGiver>,
    val silent: Int,
    val from: Long,
    val due: Int,
    val catchUp: List<NativeFetchGiver> = emptyList(),
    val retry: List<NativeFetchGiver> = emptyList(),
) {
    /** The same order for deriving slots and checkpointing the completed prefix. */
    val rotation = window + catchUp

    /** Index the rotation only when a retry can overlap it. */
    val retryPositions = if (retry.isEmpty()) emptyMap() else rotation.indices.associateBy { rotation[it].id }

    /**
     * Where the rotation stands once a round at [now] read the first [read] givers of [window]
     * and [catchUp]: after the last of them, caught up to [now] where it read every one due, else
     * to as far as they reach of [spanMs]. Null where it read none: it stands where it stood.
     */
    fun cursorAfter(
        read: Int,
        now: Long,
        spanMs: Long,
    ): NativeFetchCursor? {
        val count = read.coerceAtMost(rotation.size)
        if (count <= 0) return null
        val at = if (count == rotation.size && count >= due) {
            now
        } else {
            (from + count.toLong() * spanMs / silent).coerceAtMost(now)
        }
        return NativeFetchCursor(rotation[count - 1].id, at)
    }

    override fun toString(): String =
        "NativeFetchPlan(${active.size} active, ${window.size} + ${catchUp.size} of $silent not, ${retry.size} again)"
}

/**
 * The window of [silent], the givers that are not active by id, that a round at [now] reads,
 * after [cursor]: as many as are due in the time since the rotation caught up, for each to be
 * read once in [spanMs], at least one, made as large as a batch list's units of [unit] slots
 * hold; at most [most], and past them, at most [catchUp] in all, those it catches up on. With no
 * cursor, a whole rotation is due, from the first. One the rotation reached and a round did not
 * read is due still: the next window starts at it.
 */
@Suppress("LongParameterList") // The givers, where the rotation stands, the time, and the sizes.
internal fun silentWindow(
    silent: List<NativeFetchGiver>,
    cursor: NativeFetchCursor?,
    now: Long,
    spanMs: Long,
    most: Int,
    unit: Int = 1,
    catchUp: Int = most,
): NativeFetchPlan {
    // At most a whole rotation is due: one that waited longer reads each once more, no more.
    val from = (cursor?.at ?: Long.MIN_VALUE).coerceIn(now - spanMs, now)
    val due = ((silent.size.toLong() * (now - from) + spanMs - 1) / spanMs).toInt()
    val want = ((due.coerceAtLeast(1) + unit - 1) / unit * unit)
        .coerceAtMost(maxOf(most, catchUp))
        .coerceAtMost(silent.size)
    val last = cursor?.last
    val rotated = if (last == null) {
        silent
    } else {
        val (after, upTo) = silent.partition { it.id > last }
        after + upTo
    }
    val read = rotated.take(want)
    return NativeFetchPlan(
        active = emptyList(),
        window = read.take(most),
        silent = silent.size,
        from = from,
        due = due,
        catchUp = read.drop(most),
    )
}

/**
 * What a round of fetching reads under the lock: this device's `sessionSecret` as the token
 * keeps it, the devices that may leave it items ([givers]), and where the rotation of those that
 * are not active stands ([cursor]). No secret byte is made under the lock: [secret] makes it
 * after.
 */
internal class NativeFetchInputs(
    private val sessionSecret: String,
    val account: Id,
    val me: Id,
    val givers: NativeFetchGivers,
    val cursor: NativeFetchCursor? = null,
    /** The givers that are not active whose listing failed, as kept, to be tried again first. */
    val retry: List<Id> = emptyList(),
) {
    /** The secret, for the caller to wipe; null where it does not read. */
    fun secret(): ByteArray? = try {
        Base64.decode(sessionSecret)
    } catch (_: IllegalArgumentException) {
        null
    }

    /**
     * What a round at [now] reads, in order ([NativeMailboxFetch]): the active givers by id, then
     * of those that are not active the ones of [retry] that still are, then the window of the
     * rotation and what it catches up on ([silentWindow], [NATIVE_FETCH_SILENT_CATCH_UP]), listed
     * [unit] slots to a request unit. Each giver is listed once: the retries count toward
     * [NATIVE_FETCH_SILENT_CATCH_UP] where the rotation does not reach them, and cut what it
     * catches up on short.
     */
    fun plan(
        now: Long,
        spanMs: Long,
        most: Int,
        unit: Int,
        ready: Set<Id> = emptySet(),
    ): NativeFetchPlan {
        val window = silentWindow(givers.notActive, cursor, now, spanMs, most, unit, NATIVE_FETCH_SILENT_CATCH_UP)
        val retrying = retry.toHashSet().also { it.addAll(ready) }
        val retries = if (retrying.isEmpty()) emptyList() else givers.notActive.filter { it.id in retrying }
        val listed = (retries + window.window).mapTo(HashSet()) { it.id }
        var room = NATIVE_FETCH_SILENT_CATCH_UP - listed.size
        val catchUp = window.catchUp.takeWhile { it.id in listed || room-- > 0 }
        return NativeFetchPlan(
            active = givers.active,
            window = window.window,
            silent = window.silent,
            from = window.from,
            due = window.due,
            catchUp = catchUp,
            retry = retries,
        )
    }

    override fun toString(): String = "NativeFetchInputs($givers)"
}

/**
 * The devices that may leave the device of [statements] items (a slot's name needs the giver's
 * key): every device whose `deviceAdd` it holds, counting, not active or kept beside a header;
 * never itself. By id.
 */
internal fun mailGivers(statements: StatementsHeld): List<Id> =
    (statements.statements.values + statements.keptBeside.values)
        .filterIsInstance<DeviceAdd>()
        .map { it.id }
        .filter { it != statements.device }
        .distinct()
        .sorted()

/** Any device may leave the device of [statements] items ([mailGivers]): it stops at the first. */
internal fun hasMailGiver(statements: StatementsHeld): Boolean {
    val isGiver = { statement: Statement -> statement is DeviceAdd && statement.id != statements.device }
    return statements.statements.values.any(isGiver) || statements.keptBeside.values.any(isGiver)
}

/**
 * Reads what a round of fetching for [accountId] needs, inside the caller's transaction: the
 * givers are [known]'s where they are of the account's state now, else read again. Null where
 * the account is gone, in an unsupported format, or not on a device of its own.
 */
@Suppress("ReturnCount") // Each way an account has no mailbox.
internal fun TransactionCallbacks.readFetchInputs(
    database: Database,
    accountId: String,
    primitives: Primitives,
    known: NativeFetchGivers? = null,
    /** The vault's snapshots, which the statements are taken from in this transaction. */
    snapshots: NativeStatementSnapshots? = null,
): NativeFetchInputs? {
    val token = linkableToken(database, accountId)?.takeIf { it.relayStorage } ?: return null
    val sessionSecret = (token.deviceKeys as? NativeAccountToken.DeviceKeys.InVault)
        ?.sessionSecret
        ?: return null
    val state = database.nativeAccountStateQueries.getByAccountId(accountId).executeAsOneOrNull() ?: return null
    val givers = known?.takeIf { it.isOf(token, state.stateNumber) }
        ?: NativeFetchGivers.read(
            NativeAccountStore(database, token, primitives, shared = snapshots?.within(this)),
            state.stateNumber,
        )
        ?: return null
    val cursor = state.fetchCursor?.let { NativeFetchCursor(Id.of(it), state.fetchCursorAt ?: Long.MIN_VALUE) }
    return NativeFetchInputs(
        sessionSecret = sessionSecret,
        account = givers.account,
        me = givers.me,
        givers = givers,
        cursor = cursor,
        retry = state.fetchRetry?.let(::decodeIds).orEmpty(),
    )
}
