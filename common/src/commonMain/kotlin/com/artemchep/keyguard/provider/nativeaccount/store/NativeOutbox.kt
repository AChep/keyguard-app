package com.artemchep.keyguard.provider.nativeaccount.store

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.give.mailboxActiveReceivers
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers

/** The kinds of a row of `nativeOutbox`. */
internal object NativeOutboxKind {
    const val STATEMENT = "statement"
    const val ENTRY = "entry"
}

/** The ids of statements and of entries: rows of `nativeOutbox`, or what goes of them. */
data class NativeOutboxIds(
    val statements: List<Id> = emptyList(),
    val entries: List<Id> = emptyList(),
) {
    val isEmpty: Boolean get() = statements.isEmpty() && entries.isEmpty()

    val size: Int get() = statements.size + entries.size

    override fun toString(): String = "NativeOutboxIds(${statements.size} statements, ${entries.size} entries)"
}

/**
 * A receiver with rows: how many, when the [oldest] and the [newest] were written, in
 * milliseconds, and whether one of them is of a removal the device holds ([removals]).
 */
class NativeOutboxReceiver(
    val receiver: Id,
    val rows: Long,
    val oldest: Long,
    val newest: Long,
    val removals: Boolean,
) {
    override fun toString(): String = "NativeOutboxReceiver($rows rows)"
}

/**
 * What is still to be left in the mailbox for each device of one account, inside the caller's
 * transaction: ids, never bytes. Rows are written where an object is stored
 * ([NativeAccountStore]), and go once an item that holds them was left (toward a device that is
 * not active, a letter that answers them), a session gave them, the device showed it holds them,
 * or they are old.
 */
class NativeOutbox internal constructor(
    private val database: Database,
    private val accountId: String,
) {
    private val queries = database.nativeOutboxQueries

    /** Writes a row of [kind] for [id] toward [receiver], at [at] in milliseconds; one there already stays. */
    internal fun add(
        receiver: Id,
        kind: String,
        id: Id,
        at: Long,
    ) {
        queries.insert(accountId, receiver.toByteArray(), kind, id.toByteArray(), at)
    }

    /** Writes rows toward [receiver] for [ids], at [at] in milliseconds; those there already stay. */
    fun add(
        receiver: Id,
        ids: NativeOutboxIds,
        at: Long,
    ) {
        ids.statements.forEach { add(receiver, NativeOutboxKind.STATEMENT, it, at) }
        ids.entries.forEach { add(receiver, NativeOutboxKind.ENTRY, it, at) }
    }

    /** Each receiver with rows, by id: one grouping of the account's rows. */
    fun receivers(): List<NativeOutboxReceiver> = queries.getReceivers(accountId).executeAsList().map { row ->
        NativeOutboxReceiver(
            receiver = Id.of(row.receiver_),
            rows = row.rowCount,
            oldest = row.oldest,
            newest = row.newest,
            removals = row.removals == 1L,
        )
    }

    /** At most [limit] rows of [receiver], oldest first; those of one save in the order it wrote them. */
    fun rows(
        receiver: Id,
        limit: Long = Long.MAX_VALUE,
    ): NativeOutboxIds {
        val statements = mutableListOf<Id>()
        val entries = mutableListOf<Id>()
        queries.getByReceiver(accountId, receiver.toByteArray(), limit).executeAsList().forEach { row ->
            when (row.kind) {
                NativeOutboxKind.STATEMENT -> statements += Id.of(row.objectId)
                NativeOutboxKind.ENTRY -> entries += Id.of(row.objectId)
            }
        }
        return NativeOutboxIds(statements, entries)
    }

    /** The rows of [ids] toward [receiver] go. */
    fun remove(
        receiver: Id,
        ids: NativeOutboxIds,
    ) {
        remove(receiver, NativeOutboxKind.STATEMENT, ids.statements)
        remove(receiver, NativeOutboxKind.ENTRY, ids.entries)
    }

    private fun remove(
        receiver: Id,
        kind: String,
        ids: Collection<Id>,
    ) {
        ids.distinct().chunked(DELETE_CHUNK).forEach { chunk ->
            queries.deleteByIds(accountId, receiver.toByteArray(), kind, chunk.map(Id::toByteArray))
        }
    }

    /** Of [receivers], the ones with rows: one query for each [DELETE_CHUNK] of them. */
    fun withRows(receivers: Collection<Id>): Set<Id> = receivers.distinct().chunked(DELETE_CHUNK)
        .flatMapTo(HashSet()) { chunk ->
            queries.getWithRows(accountId, chunk.map(Id::toByteArray)).executeAsList().map(Id::of)
        }

    /** Every row toward [receiver] goes. */
    fun removeAll(receiver: Id) {
        queries.deleteByReceiver(accountId, receiver.toByteArray())
    }

    /** Every row of the account goes. */
    fun clear() {
        queries.deleteByAccountId(accountId)
    }

    /** The rows toward [receiver] written before [before] go, and all but the newest [keep]. */
    fun trim(
        receiver: Id,
        before: Long,
        keep: Int,
    ) {
        queries.deleteOlder(accountId, receiver.toByteArray(), before)
        queries.deleteOldest(accountId, receiver.toByteArray(), keep.toLong())
    }

    override fun toString(): String = "NativeOutbox"

    private companion object {
        /** The ids one delete names at most: below every limit SQLite has on bound values. */
        const val DELETE_CHUNK = 500
    }
}

/** The most bytes an id of [encodeIds] has: its length is one byte. */
private const val MAX_ID_BYTES = 0xFF

/** Ids one after another, each after a byte of its length: a column of ids. */
internal fun encodeIds(ids: List<Id>): ByteArray {
    val all = ids.map(Id::toByteArray)
    val out = ByteArray(all.sumOf { it.size + 1 })
    var at = 0
    all.forEach { bytes ->
        require(bytes.size <= MAX_ID_BYTES) { "An id longer than a byte counts." }
        out[at] = bytes.size.toByte()
        bytes.copyInto(out, at + 1)
        at += 1 + bytes.size
    }
    return out
}

/** The ids of [encodeIds]. */
internal fun decodeIds(bytes: ByteArray): List<Id> {
    val ids = mutableListOf<Id>()
    var at = 0
    while (at < bytes.size) {
        val size = bytes[at].toInt() and MAX_ID_BYTES
        ids += Id.of(bytes.copyOfRange(at + 1, at + 1 + size))
        at += 1 + size
    }
    return ids
}

/**
 * The active mailbox receivers, or null if this device is absent or inactive.
 * One query reads last meeting times only for people with more than one other active device.
 */
internal fun leaveActiveReceivers(
    database: Database,
    store: NativeAccountStore,
    now: Long,
): List<Id>? = leaveActiveReceivers(database, store.accountId, store.giverState(), now)

/**
 * [leaveActiveReceivers] by [giverState], the giver's state of the account [accountId] that the
 * caller holds: of one leave's turn, which loads no statement again for it.
 */
@Suppress("ReturnCount") // No device of its own, or not active.
internal fun leaveActiveReceivers(
    database: Database,
    accountId: String,
    giverState: GiverState,
    now: Long,
): List<Id>? {
    val me = giverState.statements.device ?: return null
    if (!giverState.state.isActive(me)) return null
    val met by lazy(LazyThreadSafetyMode.NONE) {
        // Only a person with a choice among their devices is ranked by when each was met.
        val ranked = giverState.activeByPerson.values
            .map { devices -> devices.filter { it != me } }
            .filter { it.size > 1 }
            .flatten()
        NativePeers(database, accountId).lastMetOf(ranked, mailboxNow = now)
    }
    return mailboxActiveReceivers(giverState, { met[it] }, now)
}
