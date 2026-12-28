package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemRead
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.UnsignedItem
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedBundle
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedEntry
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedHeader
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedNamed
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedObject
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedSizes
import com.artemchep.keyguard.feature.nativeaccount.give.BundleTaken
import com.artemchep.keyguard.feature.nativeaccount.give.HeldAs
import com.artemchep.keyguard.feature.nativeaccount.give.Intake
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeAnswer
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeObject
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeShare
import com.artemchep.keyguard.feature.nativeaccount.give.ItemTaken
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectKind
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.give.RecordAnswer
import com.artemchep.keyguard.feature.nativeaccount.give.STATEMENT_ASKS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.give.StatementsTaken
import com.artemchep.keyguard.feature.nativeaccount.give.StoredPart
import com.artemchep.keyguard.feature.nativeaccount.give.TakeRecords
import com.artemchep.keyguard.feature.nativeaccount.give.WaitingRow
import com.artemchep.keyguard.feature.nativeaccount.give.WaitsFor
import com.artemchep.keyguard.feature.nativeaccount.give.isPayloadNotOwn
import com.artemchep.keyguard.feature.nativeaccount.give.mailboxGiver
import com.artemchep.keyguard.feature.nativeaccount.give.missingRemovals
import com.artemchep.keyguard.feature.nativeaccount.give.takeBundle
import com.artemchep.keyguard.feature.nativeaccount.give.takeItem
import com.artemchep.keyguard.feature.nativeaccount.give.takeObjects
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountPass
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStatementChange
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStored
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeInboxStore.Companion.union
import kotlin.time.Instant

/**
 * The objects that woke that one round of an arrival reads with their bytes at once (the app's
 * choice): what it holds under the lock stays bounded however many wake.
 */
internal const val NATIVE_WAKE_BATCH: Int = 256

/**
 * A bundle as read outside the lock: what the bytes alone show. Each object read by its own
 * reader; a payload kept with its row only where it is the one its header names by `hash`.
 * Nothing is judged.
 *
 * @property unreadable the objects that did not read, or a payload not of its row's header:
 * refused before the lock.
 */
@Suppress("LongParameterList") // What a bundle holds, kind by kind.
class NativeReadBundle internal constructor(
    internal val removals: Map<Id, List<Id>>,
    internal val statements: List<StatementObject>,
    internal val rows: List<Row>,
    internal val payloads: List<ByteArray>,
    val unreadable: Int,
    internal val names: List<PublicBytes> = emptyList(),
    internal val icons: List<PublicBytes> = emptyList(),
    internal val boxes: List<PublicBytes> = emptyList(),
    /** What the giver showed it holds: the ends of a mailbox item. */
    internal val ends: Ends = Ends.None,
    /** The bytes of the statements that did not read, and of the headers and payloads: thrown away before typed. */
    internal val unreadableBytes: Pair<Long, Long> = 0L to 0L,
    /**
     * The ids of the statements and headers this build cannot read, which wait with the giver:
     * left out of the bundle, not counted, not refused.
     */
    val waiting: Set<Id> = emptySet(),
    /**
     * Of [waiting], the statements: a device asks nobody for one by its id, since an ask brings
     * the same bytes.
     */
    val waitingStatements: Set<Id> = emptySet(),
    /**
     * The statements whose bytes did not read (`codec.Read.Malformed`), each by the hash of its
     * bytes, which is its id: refused for good, as the same bytes would be again.
     */
    internal val malformedStatements: Set<Id> = emptySet(),
) {
    internal class Row(
        val header: HeaderObject,
        val payload: ByteArray?,
        val deviceAdd: StatementObject?,
        val named: List<Named>,
    )

    internal class Named(
        val header: HeaderObject,
        val deviceAdd: StatementObject?,
    )

    /** The statements of the bundle and the `deviceAdd` of each of its rows, each once, in order. */
    internal val allStatements: List<StatementObject>
        get() {
            val beside = rows.flatMap { row -> listOfNotNull(row.deviceAdd) + row.named.mapNotNull { it.deviceAdd } }
            return (statements + beside).distinctBy { it.id }
        }

    /**
     * Records in [peerHas] what the peer handed in it, as read (`give.PeerHas`): its statements
     * and the `deviceAdd` beside its rows; the entry of each row as a row, where to stop a walk
     * at, unless this device ever [asked] the peer for that header in the session: then by its
     * id alone, as the headers that came with the rows; and the payload each row carried. A
     * payload that came alone is recorded once the arrival matched it to a header
     * ([NativeArrivalAnswer.Taken.payloads]).
     */
    internal fun handedTo(
        peerHas: PeerHas,
        asked: Set<Ask>,
    ) {
        allStatements.forEach { peerHas.addStatement(it.id) }
        rows.forEach { row ->
            val id = row.header.id
            if (Ask(AskKind.Header, id) in asked) {
                peerHas.addById(id)
            } else {
                peerHas.addRow(id)
                peerHas.addStop(id)
            }
            if (row.payload != null) peerHas.addPayload(id)
            row.named.forEach { peerHas.addById(it.header.id) }
        }
    }

    override fun toString(): String = "NativeReadBundle(${statements.size} statements, ${rows.size} rows, " +
        "${payloads.size} payloads, ${names.size} names, ${boxes.size} boxes)"
}

/**
 * The bytes of a row whose header does not read, beside the header, but the `deviceAdd`s it
 * names: thrown away with it. A bundle carries each `deviceAdd` once,
 * so those are counted apart, once each ([deviceAddsOf]).
 */
private fun thrownWith(entry: BundleEntry): Long =
    listOfNotNull(entry.payload).sumOf(::sizeOf) + entry.named.sumOf { sizeOf(it.header) }

/** The `deviceAdd`s [entry]'s headers name: its own, and that of each header that comes with it. */
private fun deviceAddsOf(entry: BundleEntry): List<PublicBytes> =
    listOfNotNull(entry.deviceAdd) + entry.named.mapNotNull { it.deviceAdd }

/** What [bytes] count as, at least one byte: their length came. */
private fun sizeOf(bytes: PublicBytes): Long = maxOf(1L, bytes.size.toLong())

/** The bytes of a row whose entry is refused, beside its header: its payload and its named headers. */
private val NativeReadBundle.Row.thrown: Long
    get() = (payload?.let { maxOf(1L, it.size.toLong()) } ?: 0L) +
        named.sumOf { maxOf(1L, it.header.toByteArray().size.toLong()) }

/** What one arrival came to. */
sealed interface NativeArrivalAnswer {
    /**
     * The arrival was judged and what it said is written.
     *
     * @property refused the objects refused: for the session's count (`Session.judged`).
     * @property changed something was taken or written: the account's sessions are told.
     * @property statementsChanged a statement was taken, dropped, kept beside a header or
     * found void: the state's number rose.
     * @property payloads the entries whose payload came alone in the bundle, as the arrival
     * matched each to the headers whose `hash` names it.
     * @property putOff the intake put something of it off: it stays with the giver.
     * @property senderSpent the giver's own share is used up by what it sent that this device
     * refused: the session ends.
     * @property waiting the objects of the arrival this build cannot read, by id: its statements
     * and headers that wait, and the entries whose payload waits. Neither stored nor refused: the
     * session is told them (`Session.judged`), so that it neither waits for them nor asks again.
     * @property refusedStatements the statements of the arrival the rules refused for a reason
     * that does not change, by the ids of their bytes: none is
     * asked for again ([NativeStatementAsks.refused]).
     */
    data class Taken(
        val refused: Int,
        val changed: Boolean,
        val statementsChanged: Boolean,
        val formatWait: NativeFormatWait = NativeFormatWait(),
        val payloads: Set<Id> = emptySet(),
        val putOff: Boolean = false,
        val senderSpent: Boolean = false,
        val waiting: Set<Id> = emptySet(),
        val refusedStatements: Set<Id> = emptySet(),
        /** New headers with final facts, or null if old facts may have changed. */
        val appended: List<HeldHeader>? = null,
    ) : NativeArrivalAnswer

    /** The account is not there, or another build made it: nothing is taken. */
    data object NoAccount : NativeArrivalAnswer
}

/**
 * A mailbox item as read outside the lock: its seal opened, its layout read, its `acct`,
 * `from` and `to` the ones its slot names, and its [bundle] read. Its signature is checked
 * under the lock, by the `deviceAdd` of [giver] the device holds then.
 */
class NativeReadItem internal constructor(
    val giver: Id,
    internal val item: UnsignedItem,
    val bundle: NativeReadBundle,
) {
    /**
     * The statements the giver asks this device for, at
     * most `give.STATEMENT_ASKS_LIMIT`, each once, in its order. The item's other asks are not
     * read: an item carries none of a header or a payload yet.
     */
    internal val statementAsks: List<Id> = item.bundle.asks
        .filter { it.kind == AskKind.Statement }
        .map { it.entry }
        .distinct()
        .take(STATEMENT_ASKS_LIMIT)

    override fun toString(): String = "NativeReadItem($bundle)"
}

/** What taking one mailbox item came to. */
sealed interface NativeItemAnswer {
    /**
     * The item was taken: what it held was judged and what that said is written.
     *
     * @property refused the objects refused, those that did not read included.
     * @property changed something was taken or written: the account's sessions are told.
     * @property statementsChanged a statement was taken, dropped, kept beside a header or
     * found void.
     * @property shown what the giver showed it holds, its ends, as the module answers it
     * (`give.ItemTaken.shown`).
     * @property putOff the intake put something of it off: the item stays on the relay.
     * @property waits something of it this build cannot read waits: a
     * statement, a name record, a shared icon, a recovery box, a header, a sealed `what` or a payload.
     * The item stays on the relay. The device takes the parts it can read.
     * @property stopped a statement of it stopped the device: it takes
     * nothing more.
     * @property refusedStatements as [NativeArrivalAnswer.Taken.refusedStatements].
     * @property waitingStatements the statements of it this build cannot read
     * ([NativeReadBundle.waitingStatements]): they wait in the item, on the relay.
     * @property asks the statements the giver asked this device for, at most
     * `give.STATEMENT_ASKS_LIMIT`, in its order; none once it stopped the device.
     */
    data class Taken(
        val refused: Int,
        val changed: Boolean,
        val statementsChanged: Boolean,
        val formatWait: NativeFormatWait = NativeFormatWait(),
        val shown: Ends = Ends.None,
        val putOff: Boolean = false,
        val waits: Boolean = false,
        val stopped: Boolean = false,
        val refusedStatements: Set<Id> = emptySet(),
        val waitingStatements: Set<Id> = emptySet(),
        val asks: List<Id> = emptyList(),
    ) : NativeItemAnswer

    /** The device holds no `deviceAdd` of the item's giver: nothing of it is read. */
    data object NotRead : NativeItemAnswer

    /** Its signature is not the giver's: nothing is taken. */
    data object BadSignature : NativeItemAnswer

    /** The account is not there, or another build made it: nothing is taken. */
    data object NoAccount : NativeItemAnswer

    /** The device has stopped: it takes nothing more, and the item is not read. */
    data object Stopped : NativeItemAnswer
}

/**
 * What arrives of one native account: one way in, for a bundle that a session joined whole
 * ([takeIn]), and for an item of the mailbox ([takeItemIn]).
 *
 * 1. [read], outside the lock: what the bytes alone show.
 * 2. [takeIn], under the lock, in one transaction: the module judges each object by the
 *    account's state as it is then, statements first (`give.takeStatements`), then the name
 *    records and recovery boxes (`give.TakeRecords`), the rest after (`give.takeBundle`). What
 *    is taken is stored as received, what waits is kept in the inbox with its giver and the
 *    removals named, what is refused is counted and dropped.
 * 3. In that transaction, the pass: a rebuild where a statement was taken, a pass over what it
 *    touches where a header or a payload was; then what waited is judged again, as often as
 *    something more is taken. The sessions with a device that is no longer one this device keeps
 *    a room with are closed before the transaction returns.
 *
 * In a shareable account, the intake: before anything of the
 * arrival is taken, a `give.Intake` is made of what the bytes show, of the table's rows of today
 * and of what the device stores already of what the arrival names, and in rows of which giver;
 * the module counts by it; the
 * app stores exactly the parts each answer names, in the inbox as in the tables; and what the
 * intake says to add is written to `nativeIntake` in the same transaction. What is put off is
 * not stored and not counted. In a private account the intake is not asked.
 *
 * All of it or none. An arrival handed again changes nothing. The app decides nothing here:
 * each answer is the module's.
 */
class NativeArrivals(
    private val primitives: Primitives,
    /** The removals an object that waits keeps at most: what one bundle can name. */
    private val removalsLimit: Int = NATIVE_BUNDLE_REMOVALS_LIMIT,
    /** What each person may make this device take in a day: parameters, with protocol defaults. */
    private val limits: IntakeLimits = IntakeLimits(),
    /**
     * The vault's statement snapshots: the store of a bundle ([takeIn]) and of a mailbox item
     * ([takeItemIn]) takes the statements from them. What it writes it keeps to itself; only
     * what it loaded before is published.
     */
    private val snapshots: NativeStatementSnapshots? = null,
) {
    private val statementCodec = Statements(primitives)
    private val entryCodec = Entries(primitives)
    private val records = TakeRecords(primitives)
    private val mailboxItems = MailboxItems(primitives)

    /** One snapshot for intake and judgment. Keep every giver's row even if its bytes do not read. */
    private inner class StatementBatch(
        val offered: List<StatementObject>,
        val rows: List<NativeWaiting>,
    ) {
        val reads = rows.mapNotNull { row ->
            (statementCodec.read(row.bytes) as? Read.Ok)?.value?.let { it to row }
        }
        val all = if (reads.isEmpty()) offered else (offered + reads.map { it.first }).distinctBy { it.id }
    }

    /**
     * Reads [bundle] from its bytes, outside the lock. An object this build cannot read waits
     * (`codec.Read.Waits`: of a later format, or with a field it does not know that is needed):
     * it is left out, neither counted as unreadable nor thrown away, and its id is kept in
     * [NativeReadBundle.waiting]. A row whose header waits is left out
     * whole, with what came beside it. A `deviceAdd` comes once in a bundle, however many of its
     * headers name it: it is read once, and counted once where it does
     * not read or is thrown away.
     */
    @Suppress("CyclomaticComplexMethod", "LongMethod") // Each object of a bundle: read, waiting, or not read.
    fun read(bundle: Bundle): NativeReadBundle {
        var unreadable = 0
        var statementBytes = 0L
        var entryBytes = 0L
        val waiting = LinkedHashSet<Id>()
        val waitingStatements = LinkedHashSet<Id>()
        val malformedStatements = LinkedHashSet<Id>()
        fun statement(bytes: ByteArray): StatementObject? = when (val read = statementCodec.read(bytes)) {
            is Read.Ok -> read.value

            Read.Waits -> null.also {
                val id = statementCodec.idOf(bytes)
                waiting += id
                waitingStatements += id
            }

            is Read.Malformed -> null.also {
                unreadable++
                statementBytes += maxOf(1, bytes.size)
                malformedStatements += statementCodec.idOf(bytes)
            }
        }

        // Each `deviceAdd` the headers that read name, read once.
        val deviceAdds = HashMap<PublicBytes, StatementObject?>()
        fun deviceAdd(bytes: PublicBytes): StatementObject? = if (bytes in deviceAdds) {
            deviceAdds[bytes]
        } else {
            statement(bytes.toByteArray()).also { deviceAdds[bytes] = it }
        }

        // The `deviceAdd`s that came beside a header that does not read: thrown away with it, as
        // statements, unless a header that reads names it too.
        val thrownAdds = HashSet<PublicBytes>()

        // Null for one that waits, kept apart from one that does not read by [waited].
        fun header(bytes: ByteArray): HeaderObject? = when (val read = entryCodec.read(bytes)) {
            is Read.Ok -> read.value

            Read.Waits -> null.also { waiting += entryCodec.idOf(bytes) }

            is Read.Malformed -> null.also {
                unreadable++
                entryBytes += maxOf(1, bytes.size)
            }
        }

        fun waited(bytes: ByteArray): Boolean = entryCodec.idOf(bytes) in waiting

        val statements = bundle.statements.mapNotNull { statement(it.toByteArray()) }
        val rows = bundle.entries.mapNotNull { entry ->
            // What came with a header that does not read is thrown away with it, and counted with
            // it; what came with one that waits waits with it, counted against nobody.
            val headerBytes = entry.header.toByteArray()
            val header = header(headerBytes)
                ?: return@mapNotNull null.also {
                    if (!waited(headerBytes)) {
                        entryBytes += thrownWith(entry)
                        thrownAdds += deviceAddsOf(entry)
                    }
                }
            val payload = entry.payload?.toByteArray()?.takeIf { bytes ->
                entryCodec.namesPayload(header, bytes).also {
                    if (!it) {
                        unreadable++
                        entryBytes += maxOf(1, bytes.size)
                    }
                }
            }
            NativeReadBundle.Row(
                header = header,
                payload = payload,
                deviceAdd = entry.deviceAdd?.let(::deviceAdd),
                named = entry.named.mapNotNull { named ->
                    val namedBytes = named.header.toByteArray()
                    // Only a header of a later format names no `deviceAdd`: it waits.
                    val add = named.deviceAdd
                        ?: return@mapNotNull null.also { waiting += entryCodec.idOf(namedBytes) }
                    val namedHeader = header(namedBytes)
                        ?: return@mapNotNull null.also { if (!waited(namedBytes)) thrownAdds += add }
                    NativeReadBundle.Named(namedHeader, deviceAdd(add))
                },
            )
        }
        statementBytes += (thrownAdds - deviceAdds.keys).sumOf(::sizeOf)
        return NativeReadBundle(
            removals = bundle.removals,
            statements = statements,
            rows = rows,
            payloads = bundle.payloads.map { it.toByteArray() },
            unreadable = unreadable,
            names = bundle.names,
            icons = bundle.icons,
            boxes = bundle.boxes,
            ends = bundle.ends,
            unreadableBytes = statementBytes to entryBytes,
            waiting = waiting,
            waitingStatements = waitingStatements,
            malformedStatements = malformedStatements,
        )
    }

    /**
     * Takes [bundle] from [giver], a device of the account [accountId], which this device
     * [asked] for some headers and payloads, at [now]; under the caller's lock, in one
     * transaction it opens. [removals] has the sessions with every device this device no longer
     * keeps a room with closed inside that transaction; the caller got it from
     * [NativeSessions.takingRemovals], which waits for their writers after it, and no caller
     * takes a bundle without it: any bundle may carry a removal.
     */
    @Suppress("LongParameterList") // Who gave what, when, and whom to tell.
    fun takeIn(
        database: Database,
        accountId: String,
        giver: Id,
        bundle: NativeReadBundle,
        asked: Set<Ask>,
        now: Instant,
        removals: NativeRemovals,
        checkActive: () -> Unit = {},
    ): NativeArrivalAnswer = database.transactionWithResult {
        val token = database.nativeAccountToken(accountId)
            ?: return@transactionWithResult NativeArrivalAnswer.NoAccount
        val store = NativeAccountStore(database, token, primitives, checkActive, snapshots?.within(this))
        // A device that has stopped takes nothing more.
        if (store.isStopped()) {
            return@transactionWithResult NativeArrivalAnswer.Taken(
                refused = 0,
                changed = false,
                statementsChanged = false,
            )
        }
        val work = Taking(database, store, now)
        // The sender, and what the device stores of what the arrival names, before any of it is taken.
        val admitted = bundle.admit(work.minimumBefore)
        work.begin(giver, admitted.bundle)
        // Nor the rest of an arrival once one of its statements stopped it. What this build
        // cannot read is told from the rest by the keys the device holds once the statements of
        // the arrival are taken, before any of it is counted or kept ([Taking.offer]).
        if (!work.stopped) {
            work.records(admitted.bundle)
            store.withEntryKeys { work.bundle(giver, admitted.bundle, asked) }
            work.wake()
        }
        work.writeIntake()
        work.closeWhereRemoved(removals)
        NativeArrivalAnswer.Taken(
            appended = work.appended.takeUnless { work.statementsChanged },
            refused = bundle.unreadable + work.refused,
            changed = work.changed,
            statementsChanged = work.statementsChanged,
            formatWait = admitted.wait,
            payloads = work.payloadsMatched,
            putOff = work.putOff,
            senderSpent = work.senderSpent,
            waiting = admitted.bundle.waiting + work.waiting,
            refusedStatements = bundle.malformedStatements + work.refusedStatements,
        )
    }

    /**
     * Takes the mailbox [item] at [now], an item of the account [accountId] read outside the
     * lock; under the caller's lock, in one transaction it opens. First the giver's `signKey`, by
     * the `deviceAdd` the device holds now, before any statement of the item is taken
     * (`give.mailboxGiver`): an item of a giver it holds none of is not read
     * ([NativeItemAnswer.NotRead]); then the signature ([NativeItemAnswer.BadSignature]). That is
     * the one check of the giver: the item is then judged by what it holds, even where one of its
     * statements makes the giver's `deviceAdd` void. Then as [takeIn] takes a session's bundle:
     * statements first, names, icons and boxes, the rest through `give.takeItem`, which decides
     * what differs from a session; what waits goes to the inbox with [NativeReadItem.giver] and
     * the removals the item named; the pass; what woke. The answer holds what the giver showed,
     * as the module answers it. [removals] is as for [takeIn]: an item may carry a removal. A
     * device that has stopped takes nothing ([NativeItemAnswer.Stopped]), and nothing of an item
     * after the statement that stops it.
     */
    @Suppress("ReturnCount") // Each way an item is not read.
    fun takeItemIn(
        database: Database,
        accountId: String,
        item: NativeReadItem,
        now: Instant,
        removals: NativeRemovals,
        checkActive: () -> Unit = {},
    ): NativeItemAnswer = database.transactionWithResult {
        val token = database.nativeAccountToken(accountId)
            ?: return@transactionWithResult NativeItemAnswer.NoAccount
        val store = NativeAccountStore(database, token, primitives, checkActive, snapshots?.within(this))
        // A device that has stopped takes nothing more, from the mailbox too.
        if (store.isStopped()) return@transactionWithResult NativeItemAnswer.Stopped
        val giver = mailboxGiver(store.statements(), item.giver)
            ?: return@transactionWithResult NativeItemAnswer.NotRead
        val signKey = store.deviceFieldsOf(giver.id)?.publicKey
            ?: return@transactionWithResult NativeItemAnswer.NotRead
        if (mailboxItems.check(item.item, signKey) !is ItemRead.Ok) {
            return@transactionWithResult NativeItemAnswer.BadSignature
        }
        val work = Taking(database, store, now)
        // What this build cannot read waits: neither counted nor stored; the item is dealt with whole.
        val admitted = item.bundle.admit(work.minimumBefore)
        val bundle = admitted.bundle
        // The sender is the device that signed the item, established before any of it is taken.
        work.begin(item.giver, bundle)
        // Nor the rest of the item once one of its statements stopped it.
        val judged = if (work.stopped) {
            null
        } else {
            work.records(bundle)
            store.withEntryKeys { work.item(item.giver, bundle) }.also { work.wake() }
        }
        work.writeIntake()
        work.closeWhereRemoved(removals)
        NativeItemAnswer.Taken(
            refused = bundle.unreadable + work.refused,
            changed = work.changed,
            statementsChanged = work.statementsChanged,
            formatWait = admitted.wait,
            shown = judged?.shown ?: Ends.None,
            putOff = work.putOff,
            waits = !work.stopped && (
                admitted.wait.minimum != null || work.recordWaits ||
                    bundle.waiting.isNotEmpty() || work.waiting.isNotEmpty()
                ),
            stopped = work.stopped,
            refusedStatements = bundle.malformedStatements + work.refusedStatements,
            waitingStatements = bundle.waitingStatements,
            asks = if (work.stopped) emptyList() else item.statementAsks,
        )
    }

    /**
     * The work of one arrival inside its transaction: what the module answers, written as it
     * says, and what woke because of it.
     */
    // Each kind of object an arrival takes, what waited of it, and the pass.
    @Suppress("TooManyFunctions", "LargeClass")
    private inner class Taking(
        private val database: Database,
        val store: NativeAccountStore,
        private val now: Instant,
    ) {
        val minimumBefore = store.minimumVersion()
        private val inbox = NativeInboxStore(database, store.accountId)
        private val wakes = LinkedHashSet<NativeWake>()

        var refused = 0
        var changed = false
        var statementsChanged = false

        // Only retain the first pass's headers. Inbox wakes or rebuilds can change older facts.
        var appended: List<HeldHeader>? = emptyList()
            private set

        /**
         * The statements refused for good ([NativeArrivalAnswer.Taken.refusedStatements]): of the
         * arrival, and those that waited in the inbox, judged again.
         */
        val refusedStatements = LinkedHashSet<Id>()

        /**
         * A statement of the arrival stopped the device: it holds its own
         * `deviceRemove` or `deviceCut`, or its person's `personRemove`. It took no statement of
         * the arrival after that one, and takes nothing else of it.
         */
        var stopped = false
            private set

        /** The intake of the arrival, in a shareable account; null in a private one, where nothing counts. */
        private var intake: Intake? = null

        /** The arrival's giver only. Filled by offer before judging, even if it must retry unjoined. */
        private val previous = mutableMapOf<Pair<ObjectKind, Id>, WaitingRow>()

        private var deferredIcons: Set<Id> = emptySet()

        /** The intake put something of the arrival off: it stays with the giver. */
        var putOff = false

        /** A name record or recovery box needs a newer reader. Only the mailbox needs this flag. */
        var recordWaits = false
            private set

        /** The giver's own share is used up by what it sent that this device refused. */
        val senderSpent: Boolean get() = intake?.senderSpent?.isNotEmpty() == true

        /** What the module counts the arrival by: the intake, or, in a private account, nothing. */
        private val share: IntakeShare get() = intake ?: IntakeShare.Unlimited

        /** The entries the payloads that came alone in the bundle were matched to. */
        val payloadsMatched = LinkedHashSet<Id>()

        /** How many times something new was stored: a statement, a header, a payload. */
        private var stored = 0L

        /**
         * The objects of the arrival this build cannot read, which wait with the giver: the
         * entries whose payload waits, and the headers whose sealed `what` waits.
         */
        private val payloadsWaiting = LinkedHashSet<Id>()

        /**
         * The objects that wait, each neither counted in the intake, nor stored, nor refused:
         * those [offer] and [wakeGroup] found by the keys the device holds after the arrival's
         * statements, and those the store did not store.
         */
        val waiting: Set<Id> get() = payloadsWaiting

        /**
         * `true` where [payload] is [header]'s and this build cannot read it, by the keys the
         * device holds now (`NativeAccountStore.payloadWaits`): [header]'s entry waits.
         */
        private fun payloadWaits(
            header: HeaderObject,
            payload: ByteArray,
        ): Boolean = store.payloadWaits(header, payload).also { if (it) payloadsWaiting += header.id }

        // ------------------------------------------------------------ statements

        /** Count against the state before any write, then judge offered and waiting statements together. */
        fun begin(
            giver: Id,
            bundle: NativeReadBundle,
        ) {
            val offered = bundle.allStatements
            val counts = store.account.type.countsIntake
            if (offered.isEmpty() && !counts) return
            val rows = if (offered.isEmpty()) emptyList() else inbox.statements()
            val batch = StatementBatch(offered, rows)
            if (counts) store.withEntryKeys { countBy(giver, bundle, batch) }
            if (offered.isNotEmpty()) judgeStatements(giver, batch)
        }

        /** Take the statements of the arrival, or on a wake only those waiting now. */
        @Suppress("CyclomaticComplexMethod") // What waits and what is offered, each kept, let go of or written.
        private fun judgeStatements(giver: Id?, batch: StatementBatch) {
            val offered = batch.offered
            val waitingReads = batch.reads
            val offeredIds = offered.mapTo(HashSet()) { it.id }
            val typed = typedAll(batch.all, offeredIds)
            if (typed.isEmpty()) return
            // An arrival's statements by its intake; what waits, judged again with no arrival, by nothing.
            val by = if (giver != null) share else IntakeShare.Unlimited
            val judged = typed.values.map { it.first }
            // Where one of them stops the device, it takes them up to that one: the rest of the
            // arrival is not taken.
            val untilStop = untilStopped(judged)
            val taken = takeStatements(store, untilStop ?: judged, by)
            if (taken.taken.isNotEmpty() || taken.dropped.isNotEmpty()) stopped = store.isStopped(taken.statements)
            if (taken.deferred.isNotEmpty()) {
                putOff = true
                deferredIcons = taken.deferred.mapNotNullTo(HashSet()) { (it as? Settings)?.icon?.record }
            }
            val refusedNow = taken.answers.filterValues { it == StatementAnswer.Refuse }.keys
            // Only what the arrival offered counts as refused; one that waited is refused for good too.
            refused += refusedNow.count { it in offeredIds }
            refusedStatements += refusedNow
            // A statement that waited is stored with the time it first came.
            val came = waitingReads.groupBy({ it.first.id }, { it.second.receivedAt ?: now })
                .mapValues { (_, times) -> times.min() }
            // Each statement came from its giver: no row of what is left goes back to it.
            val froms = giversOf(waitingReads.map { (read, row) -> read.id to row.giver }, giver, offered)
            val wrote = store.recordTaken(taken, typed.mapValues { (_, made) -> made.second }, now, came, froms::get)
            // What waits: the statements offered now that wait, kept from their giver; those
            // that waited and no longer do, let go of.
            val stillWaiting = taken.waiting.mapTo(HashSet()) { it.id }
            // Deferring a new copy must leave earlier givers' waits intact.
            val retained = stillWaiting + taken.deferred.map { it.id }
            waitingReads.forEach { (read, row) ->
                if (read.id !in retained) inbox.remove(row.giver, NativeInboxKind.Statement, read.id)
            }
            if (giver != null) {
                offered.filter { it.id in stillWaiting }.forEach { read ->
                    val waiting = NativeWaiting(
                        giver = giver,
                        kind = NativeInboxKind.Statement,
                        id = read.id,
                        bytes = read.toByteArray(),
                        payload = null,
                        deviceAdd = null,
                        removals = emptyMap(),
                        asked = false,
                    )
                    inbox.put(waiting, setOf(WaitsFor.Statement), now)
                }
            }
            if (wrote) {
                stored++
                changed = true
                statementsChanged = true
                wakes += NativeWake.Statements
                val checked = store.checkUncheckedSignatures()
                if (taken.rebuild) rebuildAfterStatements(taken, checked)
            }
        }

        /**
         * The statements of [all], in order, up to the first that, taken with those before it,
         * stops the device: its own `deviceRemove` or `deviceCut`, or its person's
         * `personRemove`. Null where none of them stops it. Each try is judged without an intake,
         * which only the statements taken count against.
         */
        private fun untilStopped(all: List<Statement>): List<Statement>? {
            val device = store.device
            val first = all.indexOfFirst { statement ->
                when (statement) {
                    is DeviceRemove -> device != null && statement.device == device
                    is DeviceCut -> device != null && statement.device == device
                    is PersonRemove -> device != null && statement.person == store.person
                    else -> false
                }
            }
            if (first < 0) return null
            return (first + 1..all.size)
                .asSequence()
                .map { all.take(it) }
                .firstOrNull { tried ->
                    store.isStopped(takeStatements(store, tried, IntakeShare.Unlimited).statements)
                }
        }

        /** The giver of each statement: of those that waited, [waited]; of those [offered], [giver] where known. */
        private fun giversOf(
            waited: List<Pair<Id, Id>>,
            giver: Id?,
            offered: List<StatementObject>,
        ): Map<Id, Id> {
            val givers = waited.toMap(HashMap())
            if (giver != null) offered.forEach { givers[it.id] = giver }
            return givers
        }

        /**
         * Each of [all] as the rules read it, with its read bytes and its recorded checks; one of
         * [offeredIds] that is of another account or carries a key that is not usable is refused.
         * Any of [all] that is, one that waited too, is refused for good ([refusedStatements]).
         */
        private fun typedAll(
            all: List<StatementObject>,
            offeredIds: Set<Id>,
        ): Map<Id, Pair<Statement, Pair<StatementObject, StatementSignatures?>>> {
            val typed = LinkedHashMap<Id, Pair<Statement, Pair<StatementObject, StatementSignatures?>>>()
            all.forEach { read ->
                val made = store.typedStatement(read, all)
                if (made == null) {
                    if (read.id in offeredIds) refused++
                    refusedStatements += read.id
                } else {
                    typed[read.id] = made.first to (read to made.second)
                }
            }
            return typed
        }

        // ------------------------------------------------------------ names, icons and boxes

        /** Judge the records against the statements held now, then update the profile once. */
        fun records(bundle: NativeReadBundle) {
            val icon = takeIcons(bundle)
            val named = takeNamesAndBoxes(bundle)
            if (icon || named) {
                NativeAccountRows(database, store, primitives).writeNames()
                changed = true
            }
        }

        @Suppress("CyclomaticComplexMethod") // Each answer to a name record and to a box, and the intake's.
        private fun takeNamesAndBoxes(bundle: NativeReadBundle): Boolean {
            if (bundle.names.isEmpty() && bundle.boxes.isEmpty()) return false
            val statements = store.recordStatements()
            var named = false
            var kept = false
            val names = records.names(bundle.names, statements, store::holdsNameRecord)
            val boxes = records.boxes(bundle.boxes, store.account.host, statements, store::keepsRecoveryBox)
            // What the intake keeps of them: one put off stays with the giver.
            val counted = intake?.records(names, boxes)
            val keptNames = counted?.kept ?: names.filter { it.answer == RecordAnswer.Keep }
            val keptBoxes = counted?.keptBoxes ?: boxes.filter { it.answer == RecordAnswer.Keep }
            val keep = names.count { it.answer == RecordAnswer.Keep } + boxes.count { it.answer == RecordAnswer.Keep }
            if (keptNames.size + keptBoxes.size < keep) putOff = true
            names.forEach { taken ->
                when (taken.answer) {
                    RecordAnswer.Keep -> if (taken in keptNames) {
                        store.storeNameRecord(taken.bytes.toByteArray())
                        named = true
                    }

                    RecordAnswer.Have -> Unit

                    RecordAnswer.Waits -> recordWaits = true

                    RecordAnswer.Refuse -> refused++
                }
            }
            boxes.forEach { taken ->
                when (taken.answer) {
                    RecordAnswer.Keep -> if (taken in keptBoxes) {
                        store.keepRecoveryBox(checkNotNull(taken.person), taken.bytes.toByteArray())
                        kept = true
                    }

                    RecordAnswer.Have -> Unit

                    RecordAnswer.Waits -> recordWaits = true

                    RecordAnswer.Refuse -> refused++
                }
            }
            // A box kept is something new, even though it does not change the profile.
            if (kept) changed = true
            return named
        }

        private fun takeIcons(bundle: NativeReadBundle): Boolean = store.vaultIcons.take(
            records = bundle.icons,
            deferred = deferredIcons,
            unreadableDecision = bundle.waitingStatements.isNotEmpty(),
        ) { answer, size ->
            val accepted = intake?.vaultIcon(answer, size) ?: (answer == RecordAnswer.Keep)
            if (answer == RecordAnswer.Refuse) refused++
            if (answer == RecordAnswer.Keep && !accepted) putOff = true
            accepted
        }

        // ------------------------------------------------------------ the rest

        /**
         * Takes what [bundle] holds but its statements, from [giver], by `takeBundle`: each object
         * with what of it waits in the inbox from the same giver. Where those, with what this
         * bundle names, name more removals still missing than one bundle can, each object is
         * judged and kept as this bundle offers it alone, and what waited of it goes: nothing of
         * an offer is judged without the removals its own bundle named.
         */
        @Suppress("ReturnCount") // Nothing to offer, the module read nothing, or the bundle alone.
        fun bundle(
            giver: Id,
            bundle: NativeReadBundle,
            asked: Set<Ask>,
            take: (ArrivedBundle, Set<Id>) -> BundleTaken? = { arrived, askedHeaders ->
                takeBundle(store, giver, arrived, share, askedHeaders)
            },
        ) {
            val askedHeaders = asked.filter { it.kind == AskKind.Header }.mapTo(HashSet()) { it.entry }
            val joined = offer(giver, bundle, withWaiting = true) ?: return
            // Judged once: the intake counts what it is asked. Where what waited, with what this bundle
            // names, names more removals still missing than one bundle can, the bundle is judged alone.
            val tooMany = joined.waited &&
                missingRemovals(store, joined.arrived.removals).values.sumOf { it.size } > removalsLimit
            if (!tooMany) {
                val taken = take(joined.arrived, askedHeaders) ?: return
                apply(giver, taken, joined.sources, askedHeaders, joined.deviceAdds)
                return
            }
            // The same objects again: what they bring to be refused was counted once.
            val refusedOnce = refused
            val alone = checkNotNull(offer(giver, bundle, withWaiting = false))
            refused = refusedOnce
            val takenAlone = take(alone.arrived, askedHeaders) ?: return
            apply(giver, takenAlone, alone.sources, askedHeaders, alone.deviceAdds, replace = true)
        }

        /**
         * Takes what the mailbox item [bundle] that [giver] left holds but its statements, as
         * [bundle] takes a session's, through `give.takeItem`, with the ends the giver showed.
         * Returns the module's answer; for an item with no entry and no payload a held header
         * names, its answer to the item's removals alone.
         */
        fun item(
            giver: Id,
            bundle: NativeReadBundle,
        ): ItemTaken {
            var judged: ItemTaken? = null
            bundle(giver, bundle, emptySet()) { arrived, askedHeaders ->
                val answer = takeItem(store, giver, arrived, bundle.ends, share, askedHeaders)
                judged = answer
                answer.taken
            }
            return judged ?: takeItem(store, giver, ArrivedBundle(removals = bundle.removals), bundle.ends)
        }

        /**
         * Makes the intake of the arrival [bundle] from [giver], in a shareable account, before
         * anything of it is taken: the sender as the statements held now show it; what came, by
         * what its bytes show and their sizes; the table's rows of today; and what of the ids it
         * names waits in the inbox already, whoever handed it, and every statement that waits,
         * with what of it waits in rows of [giver]. What it throws away before it is typed is the
         * sender's.
         */
        @Suppress("CyclomaticComplexMethod") // Each kind of object of an arrival, with its size.
        private fun countBy(
            giver: Id,
            bundle: NativeReadBundle,
            batch: StatementBatch,
        ) {
            val typed = HashMap<Id, Statement>()
            val statementSizes = HashMap<Id, Long>()
            var thrownStatements = bundle.unreadableBytes.first
            var thrownEntries = bundle.unreadableBytes.second
            batch.offered.forEach { read ->
                val size = maxOf(1L, read.toByteArray().size.toLong())
                statementSizes[read.id] = size
                val statement = store.typedStatement(read, batch.all)?.first
                if (statement == null) thrownStatements += size else typed[read.id] = statement
            }
            val headerSizes = HashMap<Id, Long>()
            val payloadSizes = HashMap<Id, Long>()
            // A header whose sealed `what` this build cannot read waits, with what came beside it:
            // counted against nobody.
            var waits = false

            // A header is opened here only where the intake needs its `what`: the entry of a row
            // that brings a header with the `deviceAdd` of its `dev` beside it, and that header.
            // Its signature is checked by that `deviceAdd`'s key where the device holds none of
            // its `dev`: a new device and its first headers are one decision.
            fun header(
                read: HeaderObject,
                opened: Boolean,
                beside: StatementObject?,
            ): ArrivedHeader? {
                val size = maxOf(1L, read.toByteArray().size.toLong())
                val add = beside?.takeIf { typed[it.id] is DeviceAdd }
                val arrived = if (opened) store.arrivedHeader(read, add)?.first else unopened(read)
                waits = arrived == null && store.whatWaits(read)
                when {
                    arrived != null -> headerSizes[arrived.id] = size
                    !waits -> thrownEntries += size
                }
                return arrived
            }
            val rows = bundle.rows.mapNotNull { row ->
                val pairs = row.named.any { it.deviceAdd?.id == it.header.fields.place.dev }
                val own = row.deviceAdd?.id == row.header.fields.place.dev
                // A row whose entry is refused brings its payload and its named headers to nothing.
                val entry = header(row.header, opened = pairs || own, beside = row.deviceAdd)
                    ?: return@mapNotNull null.also { if (!waits) thrownEntries += row.thrown }
                row.payload?.let { payloadSizes[entry.id] = maxOf(1L, it.size.toLong()) }
                ArrivedEntry(
                    header = entry,
                    withPayload = row.payload != null,
                    deviceAdd = row.deviceAdd?.let { typed[it.id] },
                    named = row.named.mapNotNull { named ->
                        val opened = named.deviceAdd?.id == named.header.fields.place.dev
                        val add = named.deviceAdd?.let { typed[it.id] }
                        header(named.header, opened, beside = named.deviceAdd)?.let { ArrivedNamed(it, add) }
                    },
                )
            }
            val payloads = bundle.payloads.flatMap { bytes ->
                val entries = store.headersOfPayload(bytes)
                if (entries.isEmpty()) thrownEntries += maxOf(1L, bytes.size.toLong())
                entries.onEach { payloadSizes.getOrPut(it) { maxOf(1L, bytes.size.toLong()) } }
            }.distinct()
            val (waiting, fromGiver) = storedOf(giver, rows, payloads, batch)
            val made = Intake(
                questions = store,
                giver = giver,
                arrival = ArrivedBundle(
                    removals = bundle.removals,
                    statements = bundle.statements.mapNotNull { typed[it.id] },
                    entries = rows,
                    payloads = payloads,
                ),
                sizes = ArrivedSizes(statementSizes, headerSizes, payloadSizes),
                used = NativeIntakeStore(database, store.accountId).used(intakeDay(now)),
                limits = limits,
                waiting = waiting,
                statementsFromGiver = fromGiver,
                waitingRow = { kind, id -> previous[kind to id] },
            )
            if (thrownStatements > 0) made.thrownAway(IntakeKind.Statements, thrownStatements)
            if (thrownEntries > 0) made.thrownAway(IntakeKind.Entries, thrownEntries)
            intake = made
        }

        /** [read] with no `what` opened and no signature checked: what the intake needs of a header in no pair. */
        private fun unopened(read: HeaderObject): ArrivedHeader = ArrivedHeader.Unopened(
            id = read.id,
            device = read.fields.place.dev,
            auth = read.fields.place.auth,
            prev = read.fields.place.prev,
            key = read.key,
            signed = false,
        )

        /**
         * Of the headers of [rows] and the payloads of [payloads], what waits in the inbox already,
         * whoever handed it: the header, its payload and the `deviceAdd` beside it; and every
         * statement that waits. Second, this giver's standalone statement rows. The exact
         * entry, named header and payload rows are read when joining the offer ([previous]).
         */
        private fun storedOf(
            giver: Id,
            rows: List<ArrivedEntry>,
            payloads: List<Id>,
            batch: StatementBatch,
        ): Pair<Set<IntakeObject>, Set<Id>> {
            val stored = HashSet<IntakeObject>()
            val fromGiver = HashSet<Id>()
            val keys = if (batch.offered.isEmpty()) inbox.statementKeys() else batch.rows.map { it.giver to it.id }
            keys.forEach { (from, id) ->
                stored += IntakeObject.Statement(id)
                if (from == giver) fromGiver += id
            }
            val headers = rows.flatMap { row -> listOf(row.header.id) + row.named.map { it.header.id } }.toSet()
            headers.forEach { id ->
                listOf(NativeInboxKind.Entry, NativeInboxKind.Named).forEach { kind ->
                    inbox.storedParts(kind, id).forEach { row ->
                        stored += IntakeObject.Header(id)
                        if (row.hasPayload) stored += IntakeObject.Payload(id)
                        statementIdOf(row.deviceAdd)?.let { stored += IntakeObject.Statement(it) }
                    }
                }
            }
            (payloads + rows.filter { it.withPayload }.map { it.header.id }).toSet().forEach { id ->
                if (inbox.storedParts(NativeInboxKind.Payload, id).isNotEmpty()) stored += IntakeObject.Payload(id)
            }
            return stored to fromGiver
        }

        private fun statementIdOf(bytes: ByteArray?): Id? =
            bytes?.let { (statementCodec.read(it) as? Read.Ok)?.value?.id }

        /** Adds what the intake counted of the arrival to the table, in its transaction. */
        fun writeIntake() {
            val counted = intake ?: return
            NativeIntakeStore(database, store.accountId).add(intakeDay(now), counted.charges)
        }

        /**
         * Where a statement was taken: has the sessions and what listens told, through
         * [removals], inside the transaction ([NativeRemovals.statementsTaken]): a removal closes
         * the sessions with the devices it removed, and in a shareable account what was made
         * before the statement goes nowhere. The store recorded the person of each new device as
         * it took its `deviceAdd` ([NativePeers.recordPerson]).
         */
        fun closeWhereRemoved(removals: NativeRemovals) {
            if (!statementsChanged) return
            removals.statementsTaken(database, store, now, minimumBefore)
        }

        /**
         * The objects of [bundle] from [giver], as the module takes them, with their bytes; with
         * [withWaiting], each with what of it waits in the inbox from the same giver: the
         * payload and `deviceAdd` it lacks, the time it first came, and the removals named.
         * Null where it holds no entry and no payload a held header names.
         */
        @Suppress("LongMethod", "CyclomaticComplexMethod") // Each kind of object of a bundle, with what of it waited.
        private fun offer(
            giver: Id,
            bundle: NativeReadBundle,
            withWaiting: Boolean,
        ): Offer? {
            val sources = HashMap<Pair<ObjectKind, Id>, Source>()
            val deviceAdds = LinkedHashMap(bundle.allStatements.associateBy { it.id })
            var removals = bundle.removals
            var waitedAny = false
            // The bundle's one `deviceAdd` of a writer comes beside each of its rows: typed once.
            val typed = HashMap<Id, Statement?>()

            // An object of the bundle that waits in the inbox from the same giver is judged and
            // stored as the two together: what the bundle lacks of it, the payload and the
            // `deviceAdd`, the earlier time it came, and the removals of both.
            fun waited(
                kind: NativeInboxKind,
                id: Id,
            ): Waited? {
                val row = inbox.takeIf { withWaiting }?.get(giver, kind, id) ?: return null
                waitedAny = true
                previous[checkNotNull(kind.objectKind) to id] = WaitingRow(
                    hasPayload = row.payload != null,
                    hasDeviceAdd = row.deviceAdd != null,
                    removals = row.removals,
                )
                removals = removals.union(row.removals)
                val deviceAdd = row.deviceAdd?.let { (statementCodec.read(it) as? Read.Ok)?.value }
                deviceAdd?.let { if (it.id !in deviceAdds) deviceAdds[it.id] = it }
                return Waited(row.payload, deviceAdd, row.receivedAt)
            }

            val entries = bundle.rows.mapNotNull { row ->
                val (header, signed) = arrived(row.header) ?: return@mapNotNull null
                // An entry may come in several rows, only the first with its payload and its
                // `deviceAdd` (`give.toBundles`): the rows of one entry are read together, as
                // the module reads them, so a later row does not lose what an earlier one carried.
                val key = ObjectKind.Entry to header.id
                val before = sources[key]
                val waited = if (before == null) waited(NativeInboxKind.Entry, header.id) else null
                // A payload this build cannot read, by the keys held after the arrival's
                // statements, waits with its giver: the header comes without it.
                val payload = (row.payload ?: waited?.payload)?.takeUnless { payloadWaits(row.header, it) }
                val deviceAdd = row.deviceAdd ?: waited?.deviceAdd
                sources[key] = Source(
                    bytes = row.header.toByteArray(),
                    payload = before?.payload ?: payload,
                    deviceAdd = before?.deviceAdd ?: deviceAdd,
                    receivedAt = before?.receivedAt ?: waited?.receivedAt,
                    signed = signed,
                )
                ArrivedEntry(
                    header = header,
                    withPayload = payload != null,
                    deviceAdd = deviceAdd?.let { typedIn(typed, it) },
                    named = row.named.mapNotNull { named ->
                        val (namedHeader, namedSigned) = arrived(named.header) ?: return@mapNotNull null
                        val namedKey = ObjectKind.Named to namedHeader.id
                        val namedWaited = namedHeader.id
                            .takeIf { namedKey !in sources }
                            ?.let { waited(NativeInboxKind.Named, it) }
                        val namedAdd = named.deviceAdd ?: namedWaited?.deviceAdd
                        sources[namedKey] = Source(
                            bytes = named.header.toByteArray(),
                            payload = null,
                            deviceAdd = namedAdd,
                            receivedAt = sources[namedKey]?.receivedAt ?: namedWaited?.receivedAt,
                            signed = namedSigned,
                        )
                        ArrivedNamed(namedHeader, namedAdd?.let { typedIn(typed, it) })
                    },
                )
            }
            // A payload is matched to the held headers whose `hash` names it, by the index on
            // the hash; one that no held header names is refused. Each match is classified on its
            // own: where this build cannot read the payload as that header's, that entry waits,
            // and the payload goes on for the others. The giver's check comes first: a payload
            // its giver may not hand is judged, and refused, whether or not it waits.
            val payloads = bundle.payloads.flatMap { bytes ->
                val named = store.headersOfPayload(bytes)
                if (named.isEmpty()) refused++
                val entries = named.filterNot { entry ->
                    !isPayloadNotOwn(store, giver, entry) &&
                        store.payloadWaits(entry, bytes).also { if (it) payloadsWaiting += entry }
                }
                payloadsMatched += entries
                entries.onEach { id ->
                    val key = ObjectKind.Payload to id
                    val waited = if (key !in sources) waited(NativeInboxKind.Payload, id) else null
                    val receivedAt = sources[key]?.receivedAt ?: waited?.receivedAt
                    sources[key] = Source(bytes, bytes, null, receivedAt, signed = null)
                }
            }.distinct()
            if (entries.isEmpty() && payloads.isEmpty()) return null
            val arrived = ArrivedBundle(
                removals = removals,
                statements = emptyList(),
                entries = entries,
                payloads = payloads,
            )
            return Offer(arrived, sources, deviceAdds, waitedAny)
        }

        /**
         * Judges again what waits for what arrived, round after round, until a round takes
         * nothing. It ends: each round that goes on took something new, which the inbox and
         * the bundle hold a bounded number of.
         *
         * An entry is taken once the one before it is; of a chain that a cut-off covers, once
         * the one after it is (`chain.EntryIntake`). So a round goes along the chains, and the
         * next one back along them: a long chain is taken whole in two rounds, either way.
         */
        fun wake() {
            var forwards = true
            while (wakes.isNotEmpty()) {
                val current = wakes.toList()
                wakes.clear()
                val before = stored
                if (NativeWake.Statements in current) {
                    judgeStatements(null, StatementBatch(emptyList(), inbox.statements()))
                }
                // Read with their bytes in bounded batches: a round may wake very many. Where a
                // statement that waited stopped the device, it takes nothing more.
                if (!stopped) {
                    val batches = alongChains(inbox.woken(current)).chunked(NATIVE_WAKE_BATCH)
                    (if (forwards) batches else batches.asReversed()).forEach { keys ->
                        inbox.read(keys)
                            .groupBy { it.giver to it.removals }
                            .forEach { (key, group) ->
                                store.withEntryKeys { wakeGroup(key.first, key.second, group) }
                            }
                    }
                    forwards = !forwards
                }
                if (stopped || stored == before) break
            }
        }

        /**
         * [keys] with the entries of each chain in the order of the chain, so that a batch holds
         * neighbours: judged together, they are taken together. In the order of their ids, a batch
         * holds links from all over a long chain, and a round takes only a few of them. The order
         * within one batch does not matter (`give.takeObjects`): the keys of one are not read.
         */
        private fun alongChains(keys: List<NativeInboxKey>): List<NativeInboxKey> {
            if (keys.size <= NATIVE_WAKE_BATCH) return keys
            val prevs = LinkedHashMap<Id, Id?>()
            keys.forEach { key ->
                if (key.kind != NativeInboxKind.Entry || key.id in prevs) return@forEach
                val header = inbox.bytes(key)?.let { (entryCodec.read(it) as? Read.Ok)?.value }
                if (header != null) prevs[key.id] = header.fields.place.prev
            }
            val nexts = prevs.entries.groupBy({ it.value }, { it.key })
            val places = HashMap<Id, Int>()
            val todo = ArrayDeque(prevs.filterValues { it !in prevs }.keys)
            while (todo.isNotEmpty()) {
                val id = todo.removeLast()
                places[id] = places.size
                todo += nexts[id].orEmpty()
            }
            // A payload goes with its entry; what is on no chain goes last.
            return keys.sortedBy { places[it.id] ?: places.size }
        }

        /** Judges again, by `takeObjects`, what [giver] handed over with [removals] named and that woke. */
        private fun wakeGroup(
            giver: Id,
            removals: Map<Id, List<Id>>,
            group: List<NativeWaiting>,
        ) {
            val sources = HashMap<Pair<ObjectKind, Id>, Source>()
            val deviceAdds = HashMap<Id, StatementObject>()
            // Each `deviceAdd` of the group typed once, by the statements held now.
            val typed = HashMap<Id, Statement?>()
            val objects = group.mapNotNull { waiting ->
                val deviceAdd = waiting.deviceAdd?.let { (statementCodec.read(it) as? Read.Ok)?.value }
                deviceAdd?.let { deviceAdds[it.id] = it }
                val made = if (waiting.kind == NativeInboxKind.Payload) {
                    waitingPayload(waiting, deviceAdd)
                } else {
                    waitingHeader(waiting, deviceAdd, typed)
                }
                val (obj, source) = made
                    ?: return@mapNotNull null.also { inbox.remove(giver, waiting.kind, waiting.id) }
                sources[obj.kind to waiting.id] = source
                obj
            }
            if (objects.isEmpty()) return
            val adds = deviceAdds.values.mapNotNull { typedIn(typed, it) as? DeviceAdd }
            val taken = takeObjects(store, giver, removals, objects, adds)
            val asked = group.filter { it.asked }.mapTo(HashSet()) { it.id }
            apply(giver, taken, sources, asked, deviceAdds)
        }

        /** Check the giver of a standalone payload first, as for a new offer. */
        private fun waitingPayload(
            waiting: NativeWaiting,
            beside: StatementObject?,
        ): Pair<ArrivedObject, Source>? {
            val waits = !isPayloadNotOwn(store, waiting.giver, waiting.id) &&
                store.payloadWaits(waiting.id, waiting.bytes)
            if (waits) {
                payloadsWaiting += waiting.id
                return null
            }
            val source = Source(
                waiting.bytes,
                waiting.bytes,
                beside,
                waiting.receivedAt,
                signed = null,
                stored = waiting,
            )
            return ArrivedObject.payload(waiting.id) to source
        }

        /** Decode once for both the payload and the header check, using the keys held now. */
        private fun waitingHeader(
            waiting: NativeWaiting,
            beside: StatementObject?,
            typed: MutableMap<Id, Statement?>,
        ): Pair<ArrivedObject, Source>? {
            val kind = checkNotNull(waiting.kind.objectKind)
            val read = (entryCodec.read(waiting.bytes) as? Read.Ok)?.value ?: return null
            val payload = waiting.payload?.takeUnless { payloadWaits(read, it) }
            return arrived(read)?.let { (header, signed) ->
                val add = beside?.let { typedIn(typed, it) }
                val obj = ArrivedObject(kind, header, header.id, payload != null, waiting.asked, add)
                val source = Source(
                    waiting.bytes,
                    payload,
                    beside,
                    waiting.receivedAt,
                    signed,
                    payloadLeftOut = waiting.payload != null && payload == null,
                    stored = waiting,
                )
                obj to source
            }
        }

        /**
         * Writes what the module said of the objects of one giver: taken, waits, or refused. What
         * waits keeps of the removals it was judged with only those still missing; with
         * [replace], it is kept as this offer alone, and nothing of what waited of it stays.
         */
        @Suppress("LongParameterList", "CyclomaticComplexMethod", "LongMethod") // One branch for each answer.
        private fun apply(
            giver: Id,
            taken: BundleTaken,
            sources: Map<Pair<ObjectKind, Id>, Source>,
            asked: Set<Id>,
            deviceAdds: Map<Id, StatementObject>,
            replace: Boolean = false,
        ) {
            val headers = LinkedHashSet<Id>()
            val decoded = mutableListOf<EntryHeader>()
            val payloads = LinkedHashSet<Id>()
            // Every header the module said to take first, as it said to hold it, then the
            // payloads: the module answers in the order of the objects, and a payload may be
            // taken for a header that a later object brings.
            // The module names the parts to store for both metered and unlimited intake.
            taken.objects.forEach { obj ->
                val heldAs = obj.heldAs ?: return@forEach
                val source = sources[obj.kind to obj.id] ?: return@forEach
                if (StoredPart.Header !in obj.parts) return@forEach
                val payload = source.payload.takeIf {
                    heldAs == HeldAs.Entry && StoredPart.Payload in obj.parts
                }
                val at = source.receivedAt ?: now
                val header = store.storeEntry(
                    header = source.bytes,
                    payload = payload,
                    receivedAt = at,
                    byId = heldAs == HeldAs.ById,
                    from = giver,
                    // Checked when it was offered, by the statements held still: not checked again.
                    checkSignature = { source.signed },
                )
                headers += obj.id
                if (header != null) decoded += header
                // A payload this build cannot read is not held: it waits with its giver.
                if (payload != null && !waitedIn(obj.id)) payloads += obj.id
                header?.let { wakes += NativeWake.Header(it.id, it.device, it.auth) }
            }
            taken.objects.forEach { obj ->
                // Put off, or a copy of what came before in the arrival: nothing of it is stored,
                // and what waited of it stays as it was.
                if (obj.answer == IntakeAnswer.Deferred) putOff = true
                if (obj.answer == IntakeAnswer.Deferred || obj.answer == IntakeAnswer.Copy) return@forEach
                val source = sources[obj.kind to obj.id] ?: return@forEach
                if (obj.heldAs == null && obj.payload && StoredPart.Payload in obj.parts) {
                    store.storePayload(obj.id, checkNotNull(source.payload), source.receivedAt ?: now)
                    if (!waitedIn(obj.id)) payloads += obj.id
                }
                val kind = NativeInboxKind.of(obj.kind)
                val main = if (obj.kind == ObjectKind.Payload) StoredPart.Payload else StoredPart.Header
                when {
                    // All of it is on the device already: no row is written for it.
                    obj.waitsFor.isNotEmpty() && main !in obj.parts -> Unit

                    obj.waitsFor.isNotEmpty() -> {
                        val waiting = NativeWaiting(
                            giver = giver,
                            kind = kind,
                            id = obj.id,
                            bytes = source.bytes,
                            payload = source.payload.takeIf { StoredPart.Payload in obj.parts },
                            deviceAdd = source.deviceAdd?.takeIf { StoredPart.DeviceAdd in obj.parts }
                                ?.toByteArray(),
                            removals = taken.missing,
                            asked = obj.id in asked,
                        )
                        // A payload that woke and waits is not kept: the row goes without it, as it came.
                        inbox.put(
                            waiting,
                            obj.waitsFor,
                            source.receivedAt ?: now,
                            replace = replace || source.payloadLeftOut,
                            stored = source.stored,
                        )
                    }

                    else -> inbox.remove(giver, kind, obj.id)
                }
                if (obj.answer == IntakeAnswer.Refuse || obj.answer == IntakeAnswer.NotOwn) refused++
            }
            taken.keptBeside.forEach { statement ->
                deviceAdds[statement.id]?.let { store.keepBeside(it, now, from = giver) }
            }
            if (taken.keptBeside.isNotEmpty()) {
                stored++
                statementsChanged = true
                changed = true
                wakes += NativeWake.Statements
            }
            if (headers.isEmpty() && payloads.isEmpty() && !taken.rebuild) return
            stored += headers.size + payloads.size
            changed = true
            if (taken.rebuild) {
                rebuild()
            } else {
                val stored = NativeStored(headers = headers, payloads = payloads)
                val outcome = NativeAccountPass(database, store, primitives).run(stored, now)
                val onlyNew = decoded.size == headers.size && outcome.headers.keys == headers
                appended = if (appended?.isEmpty() == true && onlyNew) {
                    decoded.map { header -> HeldHeader(header, outcome.headers.getValue(header.id)) }
                } else {
                    null
                }
                wakes += NativeWake.Pass
            }
        }

        /** The store did not store the payload of [entry] it was handed: this build cannot read it. */
        private fun waitedIn(entry: Id): Boolean = store.payloadWaited(entry).also {
            if (it) payloadsWaiting += entry
        }

        private fun rebuildAfterStatements(
            taken: StatementsTaken,
            checked: Boolean,
        ) {
            // The entries and payloads of this arrival are still to come. Their pass
            // must see the results of these statements, just as after a full rebuild.
            val rows = NativeAccountRows(database, store, primitives)
            rows.rebuildAfterStatements(now, NativeStatementChange(taken, checked), store.checkActive)
            wakes += NativeWake.Pass
        }

        private fun rebuild() {
            appended = null
            NativeAccountRows(database, store, primitives).rebuildAdaptive(now, ensureActive = store.checkActive)
            wakes += NativeWake.Pass
        }

        /**
         * [read] as the rules take it, with its signature as checked by the statements held now,
         * which [apply] stores it with; null where refused, or where its sealed `what` is one this
         * build cannot read (`NativeAccountStore.whatWaits`): that header waits with its giver, not
         * refused, and what came beside it is left out with it.
         */
        private fun arrived(read: HeaderObject): Pair<ArrivedHeader, Boolean?>? = store.arrivedHeader(read).also {
            if (it == null) {
                if (store.whatWaits(read)) payloadsWaiting += read.id else refused++
            }
        }

        /**
         * [read] typed once for one call of [offer] or [wakeGroup], kept in [typed]: no statement is
         * taken inside either. A memo never outlives that call: a statement taken in
         * [judgeStatements] may turn a typing that was not checked into a checked one.
         */
        private fun typedIn(
            typed: MutableMap<Id, Statement?>,
            read: StatementObject,
        ): Statement? = if (read.id in typed) {
            typed[read.id]
        } else {
            store.typedStatement(read, listOf(read))?.first.also { typed[read.id] = it }
        }
    }

    /**
     * The objects of a bundle as offered to the module, with their bytes and the `deviceAdd`s
     * they came with; [waited] where something of them waited in the inbox and was joined in.
     */
    private class Offer(
        val arrived: ArrivedBundle,
        val sources: Map<Pair<ObjectKind, Id>, Source>,
        val deviceAdds: Map<Id, StatementObject>,
        val waited: Boolean,
    )

    /** What of an object of a bundle waited in the inbox from the same giver. */
    private class Waited(
        val payload: ByteArray?,
        val deviceAdd: StatementObject?,
        val receivedAt: Instant?,
    )

    /**
     * The bytes of one object as received, for storing it once the module answered; with
     * [receivedAt], when it first came, where it waited in the inbox.
     */
    private class Source(
        val bytes: ByteArray,
        val payload: ByteArray?,
        val deviceAdd: StatementObject?,
        val receivedAt: Instant? = null,
        /** A header's signature as checked when offered (`NativeAccountStore.arrivedHeader`); null for a payload. */
        val signed: Boolean?,
        /** Replace this giver's row so filling it cannot restore a payload discarded on wake. */
        val payloadLeftOut: Boolean = false,
        /** The row of the inbox it was read from; null for an object that is offered. */
        val stored: NativeWaiting? = null,
    )
}
