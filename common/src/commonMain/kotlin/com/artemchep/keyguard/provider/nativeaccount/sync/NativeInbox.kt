package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.NativeInbox
import com.artemchep.keyguard.feature.nativeaccount.codec.MESSAGE_BYTES_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.give.BUNDLE_PARTS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectKind
import com.artemchep.keyguard.feature.nativeaccount.give.WaitsFor
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.requireNativeReader
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.time.Instant

/** What a removal's id takes at least of a bundle's part: a byte string of 32 bytes. */
private const val REMOVAL_ID_BYTES = 34

/**
 * The most removals one bundle can name: it is at most [BUNDLE_PARTS_LIMIT] messages of
 * [MESSAGE_BYTES_LIMIT] bytes, and each id it names takes [REMOVAL_ID_BYTES] of them at least.
 * An object that waits keeps no more of them than this (`NativeArrivals`).
 */
internal const val NATIVE_BUNDLE_REMOVALS_LIMIT: Int = BUNDLE_PARTS_LIMIT * (MESSAGE_BYTES_LIMIT / REMOVAL_ID_BYTES)

/** What an object in the inbox is: an object of a bundle (`give.ObjectKind`), or a statement. */
internal enum class NativeInboxKind(val column: String) {
    Statement("statement"),
    Entry("entry"),
    Named("named"),
    Payload("payload"),
    ;

    val objectKind: ObjectKind?
        get() = when (this) {
            Statement -> null
            Entry -> ObjectKind.Entry
            Named -> ObjectKind.Named
            Payload -> ObjectKind.Payload
        }

    companion object {
        fun of(kind: ObjectKind): NativeInboxKind = when (kind) {
            ObjectKind.Entry -> Entry
            ObjectKind.Named -> Named
            ObjectKind.Payload -> Payload
        }

        fun of(column: String): NativeInboxKind = entries.first { it.column == column }
    }
}

/**
 * One object that waits: its bytes as received, from its
 * [giver], with the removals its bundle named.
 */
@Suppress("LongParameterList") // A row of the inbox, column by column.
internal class NativeWaiting(
    val giver: Id,
    val kind: NativeInboxKind,
    val id: Id,
    val bytes: ByteArray,
    val payload: ByteArray?,
    val deviceAdd: ByteArray?,
    val removals: Map<Id, List<Id>>,
    val asked: Boolean,
    /** When it first came; null for an object that is offered now. */
    val receivedAt: Instant? = null,
) {
    override fun toString(): String = "NativeWaiting($kind)"
}

/** One row of what waits of an object ([NativeInboxStore.storedParts]): its giver, and what it holds beside it. */
internal class NativeStoredParts(
    val giver: Id,
    val hasPayload: Boolean,
    val deviceAdd: ByteArray?,
)

/** What a screen says an object that waits waits for ([NativeInboxStore.reasonOf]). */
enum class NativeInboxReason {
    /** An entry that waits for a key: `give.EntryAnswer.NoKey`. */
    Key,

    /** A removal its bundle named, which this device lacks. */
    Removal,

    /** What comes before it: a statement, an earlier entry of its chain, or the header a payload is for. */
    Earlier,

    /** The next pass by the clock: an erased payload offered again. */
    NextPass,
}

/** Local receipt of the oldest waiting object, independent of when its current wait began. */
internal data class NativeReceivedChanges(
    val count: Int,
    val oldest: Instant? = null,
)

/** The key of an object that waits: its giver, its kind and its id. */
internal data class NativeInboxKey(
    val giver: Id,
    val kind: NativeInboxKind,
    val id: Id,
)

/** What woke the objects that wait: something arrived that one of [WaitsFor] names. */
internal sealed interface NativeWake {
    /** A statement was taken, dropped, kept beside a header or found void. */
    data object Statements : NativeWake

    /** The header [id] of the chain of [device] and [auth] was taken. */
    data class Header(
        val id: Id,
        val device: Id,
        val auth: Id,
    ) : NativeWake

    /** A pass ran. */
    data object Pass : NativeWake
}

/**
 * The objects of one account that wait, inside the caller's transaction: each kept with its
 * giver, the removals its bundle named and when it came, and indexed by what it waits for, so
 * that it is judged again when that arrives.
 */
@Suppress("TooManyFunctions") // One function for each read of the rows, and the parts of a write.
internal class NativeInboxStore(
    private val database: Database,
    private val accountId: String,
) {
    private val queries = database.nativeInboxQueries

    // One store per arrival transaction. Once a put can have added a row, always
    // consult the index, including for objects woken later in the same arrival.
    private var pending: Boolean? = null

    private fun mayHaveRows(): Boolean =
        pending ?: (queries.firstWaiting(accountId).executeAsOneOrNull() != null).also { pending = it }

    /**
     * Keeps [waiting] with what it [waitsFor], received at [receivedAt]: an object kept already
     * from the same giver keeps its row and when it came, gains the payload and the `deviceAdd`
     * it lacked, takes the removals of [waiting] (the caller judged it with the row's and its
     * bundle's, and passes those still missing: a removal held or found void need not be kept),
     * and waits for what it waits for now, by the judgment of the row it keeps. With [replace],
     * nothing of the row before stays: [waiting] is kept alone, received at [receivedAt].
     *
     * [stored] is the row [waiting] was read from, where it woke and waits again: a long chain
     * may wake whole and wait on for the same, and then nothing is written.
     */
    fun put(
        waiting: NativeWaiting,
        waitsFor: Set<WaitsFor>,
        receivedAt: Instant,
        replace: Boolean = false,
        stored: NativeWaiting? = null,
    ) {
        pending = true
        val same = stored != null && !replace &&
            waiting.removals == stored.removals && waiting.asked == stored.asked
        if (!same) putRow(waiting, receivedAt, replace)
        putWaits(waiting, waitsFor)
    }

    private fun putRow(
        waiting: NativeWaiting,
        receivedAt: Instant,
        replace: Boolean,
    ) {
        val giver = waiting.giver.toByteArray()
        val id = waiting.id.toByteArray()
        val kind = waiting.kind.column
        if (waiting.kind != NativeInboxKind.Payload) database.requireNativeReader(accountId, waiting.bytes)
        waiting.deviceAdd?.let { database.requireNativeReader(accountId, it) }
        if (replace) queries.delete(accountId, giver, kind, id)
        // A standalone payload is already in bytes. Only entries need a second column.
        val payload = waiting.payload.takeUnless { waiting.kind == NativeInboxKind.Payload }
        val removals = json.encodeToString(REMOVALS, waiting.removals.toColumn())
        queries.insert(
            accountId = accountId,
            giver = giver,
            kind = kind,
            objectId = id,
            bytes = waiting.bytes,
            payload = payload,
            deviceAdd = waiting.deviceAdd,
            removals = removals,
            asked = if (waiting.asked) 1L else 0L,
            receivedAt = receivedAt.toEpochMilliseconds(),
        )
        queries.fill(
            payload = payload,
            deviceAdd = waiting.deviceAdd,
            removals = removals,
            asked = if (waiting.asked) 1L else 0L,
            accountId = accountId,
            giver = giver,
            kind = kind,
            objectId = id,
        )
    }

    /** Writes what [waiting] waits for in the index, where it is not what the index has. */
    private fun putWaits(
        waiting: NativeWaiting,
        waitsFor: Set<WaitsFor>,
    ) {
        val giver = waiting.giver.toByteArray()
        val id = waiting.id.toByteArray()
        val kind = waiting.kind.column
        // All removals wake together. Keep the first key in index order for each object.
        val firstRemoval = waitsFor.asSequence().filterIsInstance<WaitsFor.Removal>().minByOrNull { it.removal }
        val waits = waitsFor
            .filter { it !is WaitsFor.Removal || it == firstRemoval }
            .map { it.toColumns() }
        val before = queries
            .getWaits(accountId, giver, kind, id) { waitsKind, waitsId -> waitsKind to waitsId.toHexString() }
            .executeAsList()
            .toSet()
        if (before == waits.mapTo(HashSet()) { (waitsKind, waitsId) -> waitsKind to waitsId.toHexString() }) return
        if (before.isNotEmpty()) queries.deleteWaits(accountId, giver, kind, id)
        waits.forEach { (waitsKind, waitsId) ->
            queries.insertWait(accountId, waitsKind, waitsId, giver, kind, id)
        }
    }

    /** Lets go of the object [id] of [kind] from [giver]: it was taken, refused, or no longer waits. */
    fun remove(
        giver: Id,
        kind: NativeInboxKind,
        id: Id,
    ) {
        if (!mayHaveRows()) return
        queries.delete(accountId, giver.toByteArray(), kind.column, id.toByteArray())
    }

    /**
     * The non-statement objects waiting for [wakes], each once, as their keys. One query
     * for each distinct thing that woke (a chain once, however many of its headers came), which
     * reads no bytes. [read] reads them, in bounded batches.
     */
    fun woken(wakes: Collection<NativeWake>): List<NativeInboxKey> {
        if (wakes.isEmpty() || !mayHaveRows()) return emptyList()
        val things = LinkedHashMap<Pair<String, String>, ByteArray?>()
        fun thing(
            kind: String,
            id: ByteArray?,
        ) {
            things.getOrPut(kind to (id?.toHexString() ?: "")) { id }
        }
        wakes.forEach { wake ->
            when (wake) {
                NativeWake.Statements -> {
                    thing(STATEMENT, null)
                    thing(REMOVAL, null)
                }

                is NativeWake.Header -> {
                    thing(HEADER, wake.id.toByteArray())
                    thing(CHAIN, chainKey(wake.device, wake.auth))
                }

                NativeWake.Pass -> thing(PASS, null)
            }
        }
        val keys = LinkedHashSet<NativeInboxKey>()
        things.forEach { (key, id) ->
            if (id == null) {
                queries.getWokenKeysByKind(
                    accountId,
                    key.first,
                    NativeInboxKind.Statement.column,
                ) { giver, kind, objectId ->
                    NativeInboxKey(Id.of(giver), NativeInboxKind.of(kind), Id.of(objectId))
                }.executeAsList()
            } else {
                queries.getWokenKeys(accountId, key.first, id) { giver, kind, objectId ->
                    NativeInboxKey(Id.of(giver), NativeInboxKind.of(kind), Id.of(objectId))
                }.executeAsList()
            }.let(keys::addAll)
        }
        return keys.toList()
    }

    /** The rows of [keys] that are still there, with their bytes. */
    fun read(keys: Collection<NativeInboxKey>): List<NativeWaiting> =
        keys.mapNotNull { key -> get(key.giver, key.kind, key.id) }

    /** The object [id] of [kind] that [giver] handed over and that waits; null where none does. */
    fun get(
        giver: Id,
        kind: NativeInboxKind,
        id: Id,
    ): NativeWaiting? {
        if (!mayHaveRows()) return null
        return queries.getOne(accountId, giver.toByteArray(), kind.column, id.toByteArray())
            .executeAsOneOrNull()
            ?.let(::waiting)
    }

    /** The bytes of the object [key] names, without what came with it; null where it waits no more. */
    fun bytes(key: NativeInboxKey): ByteArray? =
        queries.getBytes(accountId, key.giver.toByteArray(), key.kind.column, key.id.toByteArray())
            .executeAsOneOrNull()

    /**
     * What waits of the object [id] of [kind], from any giver: for each row, its giver, whether it
     * holds a payload, and the `deviceAdd` it holds (what the device stores).
     */
    fun storedParts(
        kind: NativeInboxKind,
        id: Id,
    ): List<NativeStoredParts> {
        if (!mayHaveRows()) return emptyList()
        return queries.getStoredParts(accountId, kind.column, id.toByteArray()) { giver, hasPayload, deviceAdd ->
            NativeStoredParts(Id.of(giver), hasPayload == true, deviceAdd)
        }.executeAsList()
    }

    /** The statements that wait: one query, which reads no other kind. */
    fun statements(): List<NativeWaiting> = queries
        .getOfKind(accountId, NativeInboxKind.Statement.column)
        .executeAsList()
        .map(::waiting)

    /** Waiting statement ids by giver, without reading their bytes. */
    fun statementKeys(): List<Pair<Id, Id>> = queries
        .getKeysOfKind(accountId, NativeInboxKind.Statement.column) { giver, id -> Id.of(giver) to Id.of(id) }
        .executeAsList()

    /**
     * How many objects wait, by what a screen says they wait for ([reasonOf]): an object counts
     * once, from two givers, as an entry and by id, or with its payload.
     */
    fun reasons(): Map<NativeInboxReason, Int> = queries
        .getWaitKinds(accountId) { kinds, waitsKinds -> reasonOf(kinds.split(','), waitsKinds.split(',')) }
        .executeAsList()
        .groupingBy { it }
        .eachCount()

    /** A change can arrive from more than one peer. Only count deliveries from this one. */
    fun reasons(giver: Id): Map<NativeInboxReason, NativeReceivedChanges> = buildMap {
        queries.getPeerWaitKinds(accountId, giver.toByteArray()).executeAsList().forEach { row ->
            val reason = reasonOf(row.kinds.split(','), row.waitsKinds.split(','))
            // Several combinations of dependencies can have the same primary reason.
            val previous = get(reason)
            val received = row.oldest?.let(Instant::fromEpochMilliseconds)
            put(
                reason,
                NativeReceivedChanges(
                    count = (previous?.count ?: 0) + row.objects.toInt(),
                    oldest = listOfNotNull(previous?.oldest, received).minOrNull(),
                ),
            )
        }
    }

    private fun waiting(row: NativeInbox) = NativeWaiting(
        giver = Id.of(row.giver),
        kind = NativeInboxKind.of(row.kind),
        id = Id.of(row.objectId),
        bytes = row.bytes,
        payload = if (row.kind == NativeInboxKind.Payload.column) row.bytes else row.payload,
        deviceAdd = row.deviceAdd,
        removals = json.decodeFromString(REMOVALS, row.removals).fromColumn(),
        asked = row.asked == 1L,
        receivedAt = Instant.fromEpochMilliseconds(row.receivedAt),
    )

    companion object {
        private const val REMOVAL = "removal"
        private const val STATEMENT = "statement"
        private const val HEADER = "header"
        private const val CHAIN = "chain"
        private const val PASS = "pass"

        private val json = Json
        private val REMOVALS = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

        private val NONE = ByteArray(0)

        /**
         * What a screen says an object that waits as [kinds] for [waits], the kinds of the
         * index, waits for (`give.WaitsFor`): a removal its bundle named; the next pass; what comes
         * before it on its chain, or the header a payload is for; and, for an entry that waits for
         * a statement alone, a key. A statement that waits waits for statements before it.
         */
        fun reasonOf(
            kinds: Collection<String>,
            waits: Collection<String>,
        ): NativeInboxReason = when {
            REMOVAL in waits -> NativeInboxReason.Removal
            PASS in waits -> NativeInboxReason.NextPass
            HEADER in waits || CHAIN in waits -> NativeInboxReason.Earlier
            NativeInboxKind.Statement.column in kinds -> NativeInboxReason.Earlier
            else -> NativeInboxReason.Key
        }

        /** A chain's key in the index: its `dev` and `auth`, joined. */
        fun chainKey(
            device: Id,
            auth: Id,
        ): ByteArray = device.toByteArray() + auth.toByteArray()

        private fun WaitsFor.toColumns(): Pair<String, ByteArray> = when (this) {
            is WaitsFor.Removal -> REMOVAL to removal.toByteArray()
            WaitsFor.Statement -> STATEMENT to NONE
            is WaitsFor.Header -> HEADER to id.toByteArray()
            is WaitsFor.Chain -> CHAIN to chainKey(chain.device, chain.auth)
            WaitsFor.Pass -> PASS to NONE
        }

        /** The removals of both, for each signer: [this]'s first, each once. */
        fun Map<Id, List<Id>>.union(other: Map<Id, List<Id>>): Map<Id, List<Id>> =
            (keys + other.keys).associateWith { signer ->
                (this[signer].orEmpty() + other[signer].orEmpty()).distinct()
            }

        private fun Map<Id, List<Id>>.toColumn(): Map<String, List<String>> =
            entries.associate { (signer, ids) -> signer.toString() to ids.map(Id::toString) }

        private fun Map<String, List<String>>.fromColumn(): Map<Id, List<Id>> =
            entries.associate { (signer, ids) -> Id.parseHex(signer) to ids.map(Id::parseHex) }
    }
}
