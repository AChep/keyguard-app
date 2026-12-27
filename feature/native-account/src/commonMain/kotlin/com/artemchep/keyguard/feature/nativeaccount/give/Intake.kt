package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.mayRead
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.codec.ID_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.cborHeadSize
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

// Each person has a daily share of statements and entries.
// The host has a larger statement share for grants. The taking code decides, for each object at the
// moment it would be kept, whom it counts against by a check ([Attribution]); an [Intake]
// counts the bytes of one arrival; the app keeps the sums of the day. The Python model
// does not enforce daily limits.

/** A guest's statements a device takes in a day: 1 MiB. */
const val STATEMENTS_PER_DAY: Long = 1L shl 20

/** The host's statements a device takes in a day: 8 MiB. */
const val HOST_STATEMENTS_PER_DAY: Long = 8L shl 20

/** A person's entries a device takes in a day: 64 MiB. */
const val ENTRIES_PER_DAY: Long = 64L shl 20

/** What a device answers a person's asks with in a day: 64 MiB. */
const val ANSWERS_PER_DAY: Long = 64L shl 20

/** The ranges of blobs a device hands a person in answer in a day: 256 MiB. */
const val BLOB_RANGES_PER_DAY: Long = 256L shl 20

/** What a share is counted in. */
enum class IntakeKind {
    /** Statements with their keyboxes, a `deviceAdd` beside a header among them, names, icons and boxes. */
    Statements,

    /** Headers, payloads, a void `deviceAdd` kept beside a header, and blobs fetched. */
    Entries,

    /** On the device that answers: a person's asks and the bytes handed back in answer. */
    Answers,

    /** On the device that answers: the ranges of blobs handed out, apart from [Answers]. */
    BlobRanges,
}

/** The limits of a day, in bytes, by [IntakeKind]: parameters, with protocol defaults. */
data class IntakeLimits(
    val statements: Long = STATEMENTS_PER_DAY,
    val entries: Long = ENTRIES_PER_DAY,
    val answers: Long = ANSWERS_PER_DAY,
    val blobRanges: Long = BLOB_RANGES_PER_DAY,
    val hostStatements: Long = HOST_STATEMENTS_PER_DAY,
) {
    init {
        require(statements >= 0 && hostStatements >= 0 && entries >= 0 && answers >= 0 && blobRanges >= 0) {
            "A limit is not below zero."
        }
    }

    /** The share belongs to the person charged, who can differ from the sender. */
    fun of(
        kind: IntakeKind,
        isHost: Boolean,
    ): Long = when (kind) {
        IntakeKind.Statements -> if (isHost) hostStatements else statements
        IntakeKind.Entries -> entries
        IntakeKind.Answers -> answers
        IntakeKind.BlobRanges -> blobRanges
    }
}

/**
 * [bytes] of [kind] against [person]: a row of the app's table for its day, and what an arrival
 * adds to it ([Intake.charges]).
 */
data class IntakeCharge(
    val person: Id,
    val kind: IntakeKind,
    val bytes: Long,
)

/**
 * What the app's table holds for its day: the bytes of each kind counted against each person so
 * far, from its [rows] (a person and kind may have several). An amount below zero is refused
 * here; sums saturate.
 */
class IntakeUsed(rows: Collection<IntakeCharge> = emptyList()) {
    private val sums = HashMap<Pair<Id, IntakeKind>, Long>()

    init {
        rows.forEach { row ->
            require(row.bytes >= 0) { "A used amount is not below zero." }
            val key = row.person to row.kind
            sums[key] = saturating(sums[key] ?: 0L, row.bytes)
        }
    }

    fun used(
        person: Id,
        kind: IntakeKind,
    ): Long = sums[person to kind] ?: 0L

    companion object {
        /** Nothing used yet. */
        val None = IntakeUsed()
    }
}

/** One object a device is offered, as the intake names it. */
sealed interface IntakeObject {
    data class Statement(val id: Id) : IntakeObject

    data class Header(val id: Id) : IntakeObject

    /** The payload of the entry [entry]. */
    data class Payload(val entry: Id) : IntakeObject
}

/**
 * The size of each object of an arrival as it came, in bytes: what the app read. Each is above
 * zero; one the intake needs and that is missing is the caller's fault, and fails.
 *
 * @property statements by statement id, the `deviceAdd` statements beside its rows included.
 * @property headers by entry id, a header that comes with an entry or answers an ask included.
 * @property payloads by the id of the payload's entry.
 */
data class ArrivedSizes(
    val statements: Map<Id, Long> = emptyMap(),
    val headers: Map<Id, Long> = emptyMap(),
    val payloads: Map<Id, Long> = emptyMap(),
) {
    init {
        (statements.values + headers.values + payloads.values).forEach {
            require(it > 0) { "A size is above zero." }
        }
    }
}

/** What this giver already stores at one exact inbox key (kind and id). */
data class WaitingRow(
    val hasPayload: Boolean,
    val hasDeviceAdd: Boolean,
    val removals: Map<Id, List<Id>>,
)

/** Format 1 encodes the missing list as [[signer, [removal ids]]]. Each id is
 * a 32-byte CBOR byte string with a two-byte head. Unchanged ids cost nothing. */
private fun newDependencyBytes(
    missing: Map<Id, List<Id>>,
    previous: Map<Id, List<Id>>,
): Long {
    if (missing.isEmpty()) return 0L
    val idBytes = ID_SIZE.toLong() + cborHeadSize(ID_SIZE.toULong())
    var groups = 0
    var bytes = 0L
    for ((signer, ids) in missing) {
        val old = previous[signer]?.toHashSet()
        val retained = if (old == null) 0 else ids.count { it in old }
        if (old == null) {
            bytes += 1 + idBytes + listHead(ids.size) // Pair, signer and list head.
        } else {
            groups++
            bytes += maxOf(0, listHead(ids.size) - listHead(old.size))
        }
        bytes += (ids.size - retained) * idBytes
    }
    return bytes + listHead(missing.size) - listHead(groups)
}

/** Empty groups and the empty removals field are omitted. */
private fun listHead(count: Int): Int = if (count == 0) 0 else cborHeadSize(count.toULong())

/**
 * The count of one arrival: a session's bundle, or a mailbox item. It is the `share` the taking
 * code asks ([IntakeShare]); the taking code decides, for each part of the arrival where it
 * first comes, whom it counts against, and this counts it on top of what the app's table says
 * each person [used] today, against [limits]. Within it the count runs on: a part is counted
 * after those before it, so a bundle cannot pass a share by being one bundle.
 *
 * - **The sender** is established once, when it is made, by the statements [questions] hold
 *   then: [giver], the session's peer or the device that signed the mailbox item ([sender]).
 * - **The arrival** is [arrival] with its [sizes]: what came on the wire, where each statement
 *   came, and which headers the `deviceAdd` beside them goes with. A header and the `deviceAdd`
 *   of its `dev` beside it are one decision, against the header's person: the `deviceAdd`'s
 *   signer where the rules check it, else the verified writer of the entry that names the
 *   header, else the sender. The `deviceAdd` counts as a statement, the header as an entry.
 *   Where the rules take the `deviceAdd`, room for its headers is held then, which only their
 *   first occurrence uses or gives back; where it is void, it is decided with the first of its
 *   headers that is kept, as part of its entry, or else is the sender's. A void `deviceAdd` kept
 *   beside a header the device holds counts alone, with the entries, whichever came first.
 * - **What the device has already counts for nothing,** against nobody: a statement it holds or
 *   recorded as void, a header, a payload or a `deviceAdd` it took ([IntakeShare.held]), and of
 *   the ids the arrival names the parts that wait in its inbox ([waiting]; taken ones the taking
 *   code sees by itself). Judging what waits again may keep it at no new cost. A part of a
 *   waiting object the device lacks is fresh. Each extra stored copy and each new
 *   dependency id needs room against the sender before that row can wait ([keepWaiting]).
 * - **A copy** of a part, after the occurrence of it that was judged, is stored nowhere: it
 *   counts for nobody, and holds or frees no room.
 * - **What is refused** counts against the sender ([IntakeShare.notKept], [thrownAway]): where
 *   that uses up the sender's own share, [senderSpent] says so.
 *
 * For a session's bundle or a mailbox item, in this order: make one with what the app read, its
 * table's rows of today and what waits in its inbox of what the arrival names, and in rows of
 * which giver; `takeStatements`
 * the arrival's statements, the `deviceAdd` statements of its rows and what waits of statements,
 * with this as `share`, and write what that gave; `takeBundle` (or `takeItem`) the rest, with
 * this, and store the parts each answer names; [records] the name records and recovery boxes;
 * then add [charges] to the table in the transaction that writes what was taken, and end the
 * session where [senderSpent] is not empty. What waited and is judged again with no arrival goes
 * through `takeObjects`, which counts nothing. An ask this device answers: [answer] for each
 * answer, and [blobRange] for each range of a blob. A blob it fetches by the app's rule: [blob],
 * before it is fetched.
 */
@Suppress("TooManyFunctions", "LongParameterList") // One function for each way an object is counted.
class Intake(
    questions: GiveQuestions,
    giver: Id,
    arrival: ArrivedBundle = ArrivedBundle(),
    private val sizes: ArrivedSizes = ArrivedSizes(),
    private val used: IntakeUsed = IntakeUsed.None,
    val limits: IntakeLimits = IntakeLimits(),
    private val waiting: Set<IntakeObject> = emptySet(),
    private val statementsFromGiver: Set<Id> = emptySet(),
    private val waitingRow: (ObjectKind, Id) -> WaitingRow? = { _, _ -> null },
) : IntakeShare {
    private val held: StatementsHeld = questions.statements()

    /** The device that sent the arrival, as the statements held before it show it. */
    val sender: Sender by lazy { Sender.of(held, giver) }

    override val counts: Boolean get() = sender.counts

    /** For each `deviceAdd` beside a header of its `dev`, the pair it makes with its headers. */
    private val pairs = LinkedHashMap<Id, Beside>()
    private val pairOf = HashMap<IntakeObject, Id>()

    /** Each statement decided in this arrival. */
    private val statements = HashMap<Id, Decision>()

    /** The void `deviceAdd` statements not decided yet, by their signer. */
    private val voids = LinkedHashMap<Id, Id>()

    /** Already recorded or deferred with their header. Neither is a new refusal. */
    private val unbilledVoids = HashSet<Id>()

    private val sums = LinkedHashMap<Pair<Id, IntakeKind>, Long>()
    private val reserved = HashMap<Pair<Id, IntakeKind>, Long>()
    private val reservations = LinkedHashMap<IntakeObject, Pair<Id, Long>>()
    private val shut = HashSet<Id>()
    private val senderKinds = LinkedHashSet<IntakeKind>()
    private var finished = false

    /** What the entry of [rows] names, once for each entry ([namedBy]). */
    private val namedOf = HashMap<Id, Set<Id>>()

    init {
        val holdings = held.asHoldings
        arrival.entries.groupBy { it.header.id }.forEach { (_, rows) ->
            rows.forEach { row ->
                place(questions, row.deviceAdd, row.header, row.withPayload, namer = null)
                val namer = (row.header as? ArrivedHeader.Opened)?.header?.let { verifiedWriter(it, holdings) }
                row.named.forEach { named ->
                    val by = namer.takeIf { named.header.id in this.named(rows) }
                    place(questions, named.deviceAdd, named.header, withPayload = false, namer = by)
                }
            }
        }
    }

    private fun named(rows: List<ArrivedEntry>): Set<Id> = namedOf.getOrPut(rows.first().header.id) { namedBy(rows) }

    /**
     * [statement] came beside [header]: it counts as a statement, wherever it came. Only a
     * `deviceAdd` whose id is the header's `dev` is that header's: the header, where the device
     * does not hold it and its signature checks against it, makes a pair with it.
     */
    private fun place(
        questions: GiveQuestions,
        statement: Statement?,
        header: ArrivedHeader,
        withPayload: Boolean,
        namer: Id?,
    ) {
        if (statement == null) return
        val own = statement is DeviceAdd && statement.id == header.device
        if (!own || !header.signed || questions.header(header.id) != null) return
        val pair = pairs.getOrPut(statement.id) { Beside(statement.id) }
        if (pair.namer == null) pair.namer = namer
        listOfNotNull(
            IntakeObject.Header(header.id),
            IntakeObject.Payload(header.id).takeIf { withPayload },
        ).forEach { part ->
            pair.parts += part
            pairOf.getOrPut(part) { statement.id }
        }
    }

    /** What the app adds to its table: every person and kind counted in this arrival, but those at 0. */
    val charges: List<IntakeCharge>
        get() {
            finish()
            return sums.filterValues { it != 0L }.map { (key, bytes) -> IntakeCharge(key.first, key.second, bytes) }
        }

    /**
     * The kinds of which the sender's own share is used up and what it sent that this device
     * refused was counted against it: the app ends the session where it holds any. What the device
     * has already, and a copy, count for nobody and end nothing.
     */
    val senderSpent: Set<IntakeKind>
        get() {
            finish()
            return senderKinds.filterTo(LinkedHashSet()) { kind -> spentOf(sender.counted, kind) }
        }

    private fun limitOf(
        person: Id,
        kind: IntakeKind,
    ): Long = limits.of(kind, isHost = person == held.account.host)

    /** What [person]'s share of [kind] admits still today, in bytes: 0 where it is used up. */
    fun left(
        person: Id,
        kind: IntakeKind,
    ): Long {
        val key = person to kind
        val total = saturating(saturating(used.used(person, kind), sums[key] ?: 0L), reserved[key] ?: 0L)
        val limit = limitOf(person, kind)
        return if (total >= limit) 0L else limit - total
    }

    /** [person]'s share of [kind] is used up by what was counted, room held aside. */
    private fun spentOf(
        person: Id,
        kind: IntakeKind,
    ): Boolean = saturating(used.used(person, kind), sums[person to kind] ?: 0L) >= limitOf(person, kind)

    // ------------------------------------------------------------------------ the hook

    @Suppress("ReturnCount") // A statement, what is stored already, or a header and its payload.
    override fun keep(
        parts: List<IntakeObject>,
        by: Attribution,
    ): Boolean {
        val statement = parts.singleOrNull() as? IntakeObject.Statement
        if (statement != null) return keepStatement(statement.id, by)
        // What waits on the device already counts for nobody again.
        val fresh = parts.filter { it !in waiting }
        // A new void companion can arrive after all of its header's parts are waiting.
        val pair = parts.firstNotNullOfOrNull { pairOf[it] }?.let(pairs::get)
        if (fresh.isEmpty() && pair?.state != PairState.Void) return true
        return when (val state = pair?.state) {
            is PairState.Kept -> consume(fresh, state.person, by)
            PairState.Free -> true.also { fresh.forEach(::release) }
            PairState.PutOff -> false
            PairState.Void -> keepWithVoid(fresh, checkNotNull(pair), by)
            else -> admit(fresh, by)
        }
    }

    override fun notKept(
        parts: List<IntakeObject>,
        signer: Id?,
    ) = drop(parts, signer, refused = true)

    override fun held(parts: List<IntakeObject>) = drop(parts, signer = null, refused = false)

    /**
     * [parts] are not kept: [refused], they count against the sender once, a statement as a
     * statement wherever it came, unless it waits on the device; else nobody is counted.
     * Either way the room held for them is given back, and a pair whose `deviceAdd` they are is
     * decided header by header.
     */
    private fun drop(
        parts: List<IntakeObject>,
        signer: Id?,
        refused: Boolean,
    ) {
        parts.forEach { part ->
            if (part is IntakeObject.Statement) {
                statements[part.id] = Decision.NotKept
                pairs[part.id]?.let { pair ->
                    if (pair.state == PairState.Open || pair.state == PairState.Void) pair.state = PairState.NotKept
                }
                voids -= part.id
                if (refused && part !in waiting) bySender(IntakeKind.Statements, size(part), signer)
            } else {
                release(part)
                if (refused && onWire(part)) bySender(IntakeKind.Entries, size(part), signer)
            }
        }
    }

    override fun keepWaitingStatement(id: Id): Boolean {
        val part = IntakeObject.Statement(id)
        val copy = part in waiting && id !in statementsFromGiver && onWire(part)
        val bytes = if (copy) size(part) else 0L
        if (bytes > left(sender.counted, IntakeKind.Statements) || !keepStatement(id, Attribution(null))) return false
        if (copy) add(sender.counted, IntakeKind.Statements, bytes)
        return true
    }

    override fun keepWaiting(
        row: ArrivedObject,
        parts: List<IntakeObject>,
        by: Attribution,
        missing: Map<Id, List<Id>>,
    ): Boolean {
        val before = waitingRow(row.kind, row.id)
        val dependencies = newDependencyBytes(missing, before?.removals.orEmpty())
        val copies = if (sender.isOwn(by.signer)) 0L else copyBytes(row, parts, before)
        val extra = saturating(dependencies, copies)
        val kind = IntakeKind.Entries
        val person = sender.counted
        if (extra > left(person, kind)) {
            parts.forEach { part ->
                release(part)
                pairOf[part]?.takeIf { it in voids }?.let { unbilledVoids += it }
            }
            return false
        }
        // Hold the sender's room while judging the fresh parts. They may have the same payer.
        val key = person to kind
        val prior = sums[key] ?: 0L
        if (extra > 0L) add(person, kind, extra)
        val kept = keep(parts, by)
        if (!kept && extra > 0L) sums[key] = prior
        return kept
    }

    /** A held header can be copied beside a waiting payload. A void add is paid with
     * its first header by keepWithVoid, then copied once per additional waiting row. */
    private fun copyBytes(
        row: ArrivedObject,
        parts: List<IntakeObject>,
        before: WaitingRow?,
    ): Long {
        val header = IntakeObject.Header(row.id)
        val payload = IntakeObject.Payload(row.id)
        var bytes = 0L
        val copiedHeader = header !in parts || header in waiting
        if (row.kind != ObjectKind.Payload && before == null && copiedHeader) {
            bytes = size(header)
        }
        if (payload in parts && before?.hasPayload != true && payload in waiting) {
            bytes = saturating(bytes, size(payload))
        }
        val add = row.ownBeside
        if (add != null && before?.hasDeviceAdd != true && keptBeside(add.id)) {
            bytes = saturating(bytes, size(IntakeObject.Statement(add.id)))
        }
        return bytes
    }

    override fun voidDeviceAdd(
        add: Id,
        signer: Id,
        held: Boolean,
    ) {
        if (statements.containsKey(add)) return
        voids[add] = signer
        if (held) unbilledVoids += add
        pairs[add]?.let { if (it.state == PairState.Open) it.state = PairState.Void }
    }

    override fun keptBeside(add: Id): Boolean =
        pairs[add]?.state is PairState.WithHeader || IntakeObject.Statement(add) in waiting

    override fun putOff(removalBy: Id) {
        shut += removalBy
    }

    override fun shuts(writer: Id): Boolean = writer in shut

    /**
     * A statement that would be kept. A `deviceAdd` beside headers of its device counts as a
     * statement, with their room in the entries held against the same person; its other copies in
     * the arrival count for nobody. A removal of the host's is never put off. A void `deviceAdd`
     * is kept here only beside a header the device holds, as bytes beside it, with the entries:
     * one of this arrival kept it with itself.
     */
    private fun keepStatement(
        id: Id,
        by: Attribution,
    ): Boolean = decidedBefore(id) ?: decideStatement(id, by)

    /** What the arrival decided of the statement [id] before, by itself or with its pair; null where nothing. */
    private fun decidedBefore(id: Id): Boolean? {
        val before = when (statements[id]) {
            Decision.Kept -> true
            Decision.NotKept, Decision.PutOff -> false
            null -> null
        }
        val decided = before ?: when (pairs[id]?.state) {
            is PairState.WithHeader -> true
            PairState.PutOff -> false
            else -> null
        }
        if (before == null && decided != null) statements[id] = if (decided) Decision.Kept else Decision.PutOff
        return decided
    }

    /** [keepStatement] of a statement the arrival did not decide before. */
    private fun decideStatement(
        id: Id,
        by: Attribution,
    ): Boolean {
        val obj = IntakeObject.Statement(id)
        val pair = pairs[id]
        if (obj in waiting) return keptBefore(id)
        val void = voids.remove(id) != null
        val person = by.signer ?: pair?.namer ?: sender.counted
        val kept = when {
            sender.isOwn(by.signer) -> {
                pair?.state = PairState.Free
                true
            }

            by.removalOfHost -> {
                add(person, IntakeKind.Statements, size(obj))
                true
            }

            void -> keepAlone(obj, person)

            else -> admitStatement(obj, person, pair?.parts.orEmpty().filter { it !in waiting }, pair)
        }
        statements[id] = if (kept) Decision.Kept else Decision.PutOff
        // Kept alone, beside a header the device held: the pair's headers are decided on their own.
        if (void && pair != null) pair.state = PairState.NotKept
        return kept
    }

    /**
     * The statement [obj] against [person], with the room of [unit], its pair's headers: kept
     * where [person]'s share of statements admits it and their share of entries the unit, it
     * counted and the unit's room held; else put off, the pair with it.
     */
    private fun admitStatement(
        obj: IntakeObject.Statement,
        person: Id,
        unit: List<IntakeObject>,
        pair: Beside?,
    ): Boolean {
        val bytes = size(obj)
        val unitBytes = unit.fold(0L) { sum, part -> saturating(sum, size(part)) }
        val fits = bytes <= left(person, IntakeKind.Statements) && unitBytes <= left(person, IntakeKind.Entries)
        if (fits) {
            add(person, IntakeKind.Statements, bytes)
            unit.forEach { reserve(it, person) }
        }
        pair?.state = if (fits) PairState.Kept(person) else PairState.PutOff
        return fits
    }

    /**
     * A void `deviceAdd` kept alone, beside a header the device holds: only bytes beside it, it
     * counts with the entries against [person], as one kept with a header of the arrival does
     * ([keepWithVoid]), or is put off.
     */
    private fun keepAlone(
        obj: IntakeObject.Statement,
        person: Id,
    ): Boolean {
        val bytes = size(obj)
        val fits = bytes <= left(person, IntakeKind.Entries)
        if (fits) add(person, IntakeKind.Entries, bytes)
        return fits
    }

    /** The statement [id], kept once already and made to wait: counted when it came, it counts for nobody now. */
    private fun keptBefore(id: Id): Boolean {
        statements[id] = Decision.Kept
        voids -= id
        unbilledVoids -= id
        return true
    }

    /** Headers and payloads that would be kept, against the person [by] names. */
    private fun admit(
        parts: List<IntakeObject>,
        by: Attribution,
    ): Boolean {
        if (sender.isOwn(by.signer)) return true
        val person = by.signer ?: by.namer ?: sender.counted
        val bytes = parts.fold(0L) { sum, part -> saturating(sum, size(part)) }
        val fits = bytes <= left(person, IntakeKind.Entries)
        if (fits) add(person, IntakeKind.Entries, bytes)
        return fits
    }

    /**
     * [parts] of a pair whose void `deviceAdd` is not decided yet: the two are kept together, as
     * entries, against the header's person, or put off together. A void `deviceAdd` is kept only
     * as bytes beside its header, and never enters the account's state.
     */
    @Suppress("ReturnCount") // Nothing counts, put off, or kept.
    private fun keepWithVoid(
        parts: List<IntakeObject>,
        pair: Beside,
        by: Attribution,
    ): Boolean {
        val add = IntakeObject.Statement(pair.add)
        voids.remove(pair.add)
        unbilledVoids -= pair.add
        if (sender.isOwn(by.signer)) {
            pair.state = PairState.WithHeader
            statements[pair.add] = Decision.Kept
            return true
        }
        val person = by.signer ?: by.namer ?: sender.counted
        val addBytes = if (add in waiting) 0L else size(add)
        val bytes = parts.fold(addBytes) { sum, part -> saturating(sum, size(part)) }
        if (bytes > left(person, IntakeKind.Entries)) {
            pair.state = PairState.PutOff
            statements[pair.add] = Decision.PutOff
            return false
        }
        add(person, IntakeKind.Entries, bytes)
        pair.state = PairState.WithHeader
        statements[pair.add] = Decision.Kept
        return true
    }

    /** [parts] of a pair whose `deviceAdd` was kept, against [person]: each uses the room held for it. */
    private fun consume(
        parts: List<IntakeObject>,
        person: Id,
        by: Attribution,
    ): Boolean {
        val unheld = parts.filter { it !in reservations }
        if (unheld.isNotEmpty() && !admit(unheld, by.copy(signer = by.signer ?: person))) return false
        parts.filter { it in reservations }.forEach { part ->
            val (holder, bytes) = checkNotNull(reservations[part])
            release(part)
            add(holder, IntakeKind.Entries, bytes)
        }
        return true
    }

    private fun reserve(
        part: IntakeObject,
        person: Id,
    ) {
        val bytes = size(part)
        reservations[part] = person to bytes
        val key = person to IntakeKind.Entries
        reserved[key] = saturating(reserved[key] ?: 0L, bytes)
    }

    /** The room held for [part], if any, is given back. */
    private fun release(part: IntakeObject) {
        val (person, bytes) = reservations.remove(part) ?: return
        val key = person to IntakeKind.Entries
        val now = reserved[key] ?: 0L
        reserved[key] = if (now == Long.MAX_VALUE) {
            reservations.values.filter { it.first == person }.fold(0L) { sum, held -> saturating(sum, held.second) }
        } else {
            now - bytes
        }
    }

    /**
     * [bytes] of [kind] the sender sent and this device refused, against its person; not where
     * [signer], who verifiably signed it, is the device's own and the sender an active device of
     * theirs.
     */
    private fun bySender(
        kind: IntakeKind,
        bytes: Long,
        signer: Id?,
    ) {
        if (sender.isOwn(signer)) return
        add(sender.counted, kind, bytes)
        senderKinds += kind
    }

    /** Thrown away before it was typed: bytes of [kind] that did not read. They are the sender's. */
    fun thrownAway(
        kind: IntakeKind,
        bytes: Long,
    ) {
        require(bytes > 0) { "A size is above zero." }
        if (sender.counts) bySender(kind, bytes, signer = null)
    }

    /**
     * The void `deviceAdd` statements no header of the arrival kept beside it: found void now, their
     * bytes were the sender's, once; recorded as void before, or waiting on the device, nobody's.
     */
    private fun finish() {
        if (finished) return
        finished = true
        voids.forEach { (id, signer) ->
            statements[id] = Decision.NotKept
            val obj = IntakeObject.Statement(id)
            if (id !in unbilledVoids && obj !in waiting) bySender(IntakeKind.Statements, size(obj), signer)
        }
        voids.clear()
        unbilledVoids.clear()
    }

    private fun add(
        person: Id,
        kind: IntakeKind,
        bytes: Long,
    ) {
        val key = person to kind
        sums[key] = saturating(sums[key] ?: 0L, bytes)
    }

    /** [part] came on the wire: the app gave its size. */
    private fun onWire(part: IntakeObject): Boolean = when (part) {
        is IntakeObject.Statement -> part.id in sizes.statements
        is IntakeObject.Header -> part.id in sizes.headers
        is IntakeObject.Payload -> part.entry in sizes.payloads
    }

    private fun size(part: IntakeObject): Long {
        val size = when (part) {
            is IntakeObject.Statement -> sizes.statements[part.id]
            is IntakeObject.Header -> sizes.headers[part.id]
            is IntakeObject.Payload -> sizes.payloads[part.entry]
        }
        return requireNotNull(size) { "The intake was given no size of a part." }
    }

    // ------------------------------------------------------------------------ records

    /**
     * The name records and recovery boxes of the arrival, as `TakeRecords` answered them. One
     * kept is counted, as statements, against the host for a name record and against its person
     * for a box (their keys sign them), and is put off where that share does not admit it: the
     * app stores only those [RecordsIntake.kept] lists. One the device holds already, or that came
     * before in the arrival, counts for nothing. One refused counts against the sender, for at
     * least one byte: its length came.
     */
    fun records(
        names: List<NameTaken> = emptyList(),
        boxes: List<BoxTaken> = emptyList(),
    ): RecordsIntake = RecordsIntake(
        kept = names.filter { record(it.answer, sender.host, it.bytes.size.toLong()) },
        keptBoxes = boxes.filter { record(it.answer, it.person, it.bytes.size.toLong()) },
    )

    /** A shared image is authorized by the owner's settings statement. */
    fun vaultIcon(
        answer: RecordAnswer,
        size: Int,
    ): Boolean = record(answer, sender.host, size.toLong())

    /** One record, which [signer] verifiably signed where it checked: `true` where the app keeps it. */
    private fun record(
        answer: RecordAnswer,
        signer: Id?,
        size: Long,
    ): Boolean {
        val kind = IntakeKind.Statements
        val bytes = maxOf(1L, size)
        return when {
            !sender.counts -> answer == RecordAnswer.Keep

            // Held already, or one this build cannot read yet: nobody's.
            answer == RecordAnswer.Have || answer == RecordAnswer.Waits -> false

            answer == RecordAnswer.Keep && signer != null -> when {
                sender.isOwn(signer) -> true
                bytes <= left(signer, kind) -> true.also { add(signer, kind, bytes) }
                else -> false
            }

            else -> false.also { bySender(kind, bytes, signer = null) }
        }
    }

    // ------------------------------------------------------------------------ answers and blobs

    /**
     * `true` where an answer of [bytes] to [asker], a device, is given: its person's share of
     * answers admits it whole, and it is counted. Once one does not fit, the rest of the share is
     * counted as used, so that the person is answered no more that day, whatever they ask for.
     * Always `true` between devices of one person and in a private account.
     */
    fun answer(
        asker: Id,
        bytes: Long,
    ): Boolean {
        require(bytes > 0) { "A size is above zero." }
        val person = answersAgainst(held, asker) ?: return true
        val left = left(person, IntakeKind.Answers)
        // A miss consumes the balance, so no later answer for this person can fit.
        if (left > 0) add(person, IntakeKind.Answers, minOf(bytes, left))
        return bytes <= left
    }

    /**
     * `true` where a range of a blob of [bytes] is handed to [asker], a device: counted range by
     * range against its person's share of [IntakeKind.BlobRanges], apart from its answers. A
     * range that does not fit is not handed out, and nothing is counted for it.
     */
    fun blobRange(
        asker: Id,
        bytes: Long,
    ): Boolean {
        require(bytes > 0) { "A size is above zero." }
        val person = answersAgainst(held, asker)
        val given = person == null || bytes <= left(person, IntakeKind.BlobRanges)
        if (given && person != null) add(person, IntakeKind.BlobRanges, bytes)
        return given
    }

    /**
     * Reserve the increase from [paid] to [bytes] before an automatic fetch. The writer
     * must list the requested size, even when only the difference counts. An exempt
     * fetch creates no charge and therefore earns no retry credit.
     */
    fun blob(
        questions: GiveQuestions,
        blob: Id,
        bytes: Long,
        paid: Long = 0L,
    ): BlobIntake {
        require(paid in 0L until bytes) { "Only an increase needs a reservation." }
        val person = blobPerson(questions, blob, bytes.toULong()) ?: return BlobIntake.NotListed
        val growth = bytes - paid
        return when {
            !sender.counts || sender.isOwn(person) -> BlobIntake.Fetch
            growth > left(person, IntakeKind.Entries) -> BlobIntake.Deferred
            else -> BlobIntake.Fetch.also { add(person, IntakeKind.Entries, growth) }
        }
    }

    /** What became of a statement of the arrival. */
    private enum class Decision {
        Kept,
        NotKept,
        PutOff,
    }

    /** A `deviceAdd` beside headers of its device, and those of its headers the device does not hold. */
    private class Beside(val add: Id) {
        val parts = LinkedHashSet<IntakeObject>()

        /** The verified writer of an entry of the arrival that names one of its headers. */
        var namer: Id? = null
        var state: PairState = PairState.Open
    }

    /** How a pair stands. */
    private sealed interface PairState {
        /** Not decided yet. */
        data object Open : PairState

        /** Its `deviceAdd` kept, counted against [person]; the headers' room is held there. */
        data class Kept(val person: Id) : PairState

        /** Kept, and nothing counts: a person's own, between their own devices. */
        data object Free : PairState

        /** Put off: its headers are put off with it. */
        data object PutOff : PairState

        /** Its `deviceAdd` not kept (refused, or held already): its headers are decided on their own. */
        data object NotKept : PairState

        /** Its `deviceAdd` is void: decided with the first of its headers that is kept. */
        data object Void : PairState

        /** Its void `deviceAdd` was kept with a header of the arrival, which keeps its bytes. */
        data object WithHeader : PairState
    }
}

/** What the intake answers for a blob the app's rule would fetch. */
enum class BlobIntake {
    /** Fetch it: counted, or nothing counts. */
    Fetch,

    /** Its person's share cannot cover the remaining bytes today. */
    Deferred,

    /** No entry that counts and that the device reads lists it: it is fetched for nobody's share. */
    NotListed,
}

/** The name records and recovery boxes of an arrival the app keeps ([Intake.records]). */
class RecordsIntake(
    val kept: List<NameTaken>,
    val keptBoxes: List<BoxTaken>,
)

/**
 * The device that sent an arrival, established once, by the statements the device held before
 * any of it was taken: its person, and whether it is an active device of the device's own
 * person. In a private account nothing [counts].
 */
class Sender private constructor(
    val device: Id,
    val person: Id?,
    val own: Boolean,
    val counts: Boolean,
    val host: Id,
    private val me: Id,
) {
    /**
     * Whom what it sends counts against where it is not its signer's: its person, or, where the
     * device cannot tell it, the sending device itself, as a share of its own.
     */
    val counted: Id get() = person ?: device

    /**
     * What [signer] verifiably signed counts for nothing from this sender: the device's own
     * person's, from an active device of theirs.
     */
    fun isOwn(signer: Id?): Boolean = own && signer != null && signer == me

    companion object {
        fun of(
            statements: StatementsHeld,
            giver: Id,
        ): Sender {
            val holdings = statements.asHoldings
            return Sender(
                device = giver,
                person = (holdings.statement(giver) as? DeviceAdd)?.by,
                own = statements.state.isActiveDeviceOf(giver, holdings.person),
                counts = holdings.account.type.countsIntake,
                host = holdings.account.host,
                me = holdings.person,
            )
        }
    }
}

/**
 * Whom [asker]'s asks and the answers to them count against, on the device of [statements]: the
 * person of its `deviceAdd`, or, where the device holds none, [asker] itself, as a share of its
 * own. Null where nothing counts: a private account, or an asker of the device's own person.
 */
fun answersAgainst(
    statements: StatementsHeld,
    asker: Id,
): Id? {
    val person = (statements.asHoldings.statement(asker) as? DeviceAdd)?.by
    return when {
        !statements.account.type.countsIntake -> null
        person == null -> asker
        person == statements.person -> null
        else -> person
    }
}

/**
 * Whom [blob] of sealed [size] counts against, from the headers [questions] hold that list both: of
 * those that count and are of a collection the device reads, the person of each one's verified
 * writer, and of those the one of the lowest id, so that the choice does not depend on the order
 * the rows are read in. Null where no such header lists it.
 */
fun blobPerson(
    questions: GiveQuestions,
    blob: Id,
    size: ULong,
): Id? {
    val giver = questions.giverState()
    return questions.listing(blob, size).mapNotNull(giver::blobWriter).minOrNull()
}

/** Use the same eligible listings for choosing a size and for charging its writer. */
fun GiverState.blobWriter(held: HeldHeader): Id? = when {
    held.facts?.verdict != EntryVerdict.Counts -> null
    !mayRead(holdings.collectionOf(held.header), holdings, state, keys) -> null
    else -> verifiedWriter(held.header, holdings)
}

/**
 * The person who verifiably wrote [header]: its signature is the key of its `dev`, whose
 * `deviceAdd` [holdings] hold, counting or kept beside a header. Null where it cannot be told.
 */
internal fun verifiedWriter(
    header: EntryHeader,
    holdings: Holdings,
): Id? {
    if (!header.signed) return null
    return (holdings.statement(header.device) as? DeviceAdd)?.by
}

/** [a] + [b], both not below zero, at most [Long.MAX_VALUE]. */
internal fun saturating(
    a: Long,
    b: Long,
): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
