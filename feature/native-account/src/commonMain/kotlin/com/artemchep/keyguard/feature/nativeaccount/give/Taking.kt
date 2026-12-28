@file:Suppress("TooManyFunctions") // The taking of statements and of the rest, and the intake's hook in both.

package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.StatementTable
import com.artemchep.keyguard.feature.nativeaccount.account.judgeStatement
import com.artemchep.keyguard.feature.nativeaccount.account.mayRead
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryAnswer
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryIntake
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderRules
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.chain.isWholeAfter
import com.artemchep.keyguard.feature.nativeaccount.chain.judgeHeaderById
import com.artemchep.keyguard.feature.nativeaccount.keep.Loss
import com.artemchep.keyguard.feature.nativeaccount.keep.lossBy
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.PassChange
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.resolveFields

// What a device takes of what a giver hands it, judged by the account's state as it is at
// that moment through questions answered by index. It gives what the whole-account functions
// (`takeStatement`, `takeEntry`) give for the same facts.

// ---------------------------------------------------------------------------- what arrives

/**
 * A header as the app read it from its bytes, its signature checked where the key is there.
 */
sealed interface ArrivedHeader {
    val id: Id

    /** Its `dev`, in the clear. */
    val device: Id

    /** Its `prev`, in the clear. */
    val prev: Id?

    /** Whether the signature checked under the key of [device]. */
    val signed: Boolean

    /** A header whose `what` the app opened with a key the device holds. */
    data class Opened(val header: EntryHeader) : ArrivedHeader {
        override val id: Id get() = header.id

        override val device: Id get() = header.device

        override val prev: Id? get() = header.prev

        override val signed: Boolean get() = header.signed
    }

    /**
     * A header whose `what` the app did not open, because the device holds no key `gen`
     * names: its fields in the clear. It is answered without its `what`; a header the device
     * holds the key of and that the app could not open is refused.
     */
    data class Unopened(
        override val id: Id,
        override val device: Id,
        val auth: Id,
        override val prev: Id?,
        val key: KeyRef,
        override val signed: Boolean,
    ) : ArrivedHeader
}

/**
 * A header that comes with an entry, or that answers an ask,
 * with the `deviceAdd` of its `dev` where the giver sent one.
 */
data class ArrivedNamed(
    val header: ArrivedHeader,
    val deviceAdd: Statement? = null,
)

/**
 * One row of a bundle's `entries`.
 *
 * @property withPayload its payload came with it, and opened to the header's `hash`.
 * @property deviceAdd the `deviceAdd` of its `dev`, where the giver sent one.
 * @property named the headers that come with it.
 */
data class ArrivedEntry(
    val header: ArrivedHeader,
    val withPayload: Boolean,
    val deviceAdd: Statement? = null,
    val named: List<ArrivedNamed> = emptyList(),
)

/**
 * A bundle as the app read it from its bytes: every object
 * typed, in the bundle's order. Statements, the `deviceAdd` statements of its rows included,
 * are taken by [takeStatements] first; the rest by [takeBundle].
 *
 * @property removals for each signer, the removals the giver named.
 * @property payloads the entries whose payload came in `payloads`, matched to a header the
 * device holds by its `hash`.
 */
data class ArrivedBundle(
    val removals: Map<Id, List<Id>> = emptyMap(),
    val statements: List<Statement> = emptyList(),
    val entries: List<ArrivedEntry> = emptyList(),
    val payloads: List<Id> = emptyList(),
) {
    /** The statements of the bundle and the `deviceAdd` of each of its rows, each once, in order. */
    val allStatements: List<Statement>
        get() {
            val beside = entries.flatMap { row -> listOfNotNull(row.deviceAdd) + row.named.mapNotNull { it.deviceAdd } }
            return (statements + beside).distinctBy { it.id }
        }
}

// ---------------------------------------------------------------------------- the intake

/**
 * Whom an object the device would keep counts against, as the taking code established it by a
 * check, never by what the object says of itself.
 *
 * @property signer the person who verifiably signed it: a statement's signer once the rules
 * checked its signature; a header's writer, by its signature checked against the `deviceAdd` of
 * its `dev` that the device holds or that came beside it; a payload's, the writer of the header
 * the device holds. Null where that cannot be established yet.
 * @property namer for a header that came with an entry and has no [signer]: the verified writer of
 * the entry of the arrival that names it.
 * @property removalOfHost a `personRemove`, `deviceCut` or `revoke` whose signature by the host
 * checks: it is kept whatever the host's share says, and counted against it.
 */
data class Attribution(
    val signer: Id?,
    val namer: Id? = null,
    val removalOfHost: Boolean = false,
)

/**
 * The intake's hook in the taking code. The taking code asks it
 * once for each part of an arrival a giver hands, at the moment its fate is known: [keep] where
 * it would be kept, taken or made to wait; [notKept] where it is refused; [held] where the device
 * has it already. A part that came again after the occurrence that was judged is a copy, and is
 * not asked of it. In a private account nothing is asked. An [Intake] counts the bytes;
 * [Unlimited] admits everything and counts nothing.
 */
interface IntakeShare {
    /**
     * It counts (an [Intake] of a shareable account): each part of an arrival is judged at its
     * first occurrence, any later one is a copy ([IntakeAnswer.Copy]), and the answer names only
     * the parts it admitted ([ObjectTaken.parts]). With `false` the taking code answers as it
     * does without an intake, and names what it took or made to wait.
     */
    val counts: Boolean get() = false

    /**
     * [parts], one object or objects kept together, would be kept: `true` where they are, and
     * are counted as [by] says; `false`: they are put off ([IntakeAnswer.Deferred], or
     * [StatementsTaken.deferred]), not kept, and nobody is counted for them.
     */
    fun keep(
        parts: List<IntakeObject>,
        by: Attribution,
    ): Boolean = true

    /**
     * [parts] are refused: bytes that do not type, a signature that fails, a statement found
     * void on arrival, an object the rules refuse. They are not kept, and count against the
     * sender, unless [signer], the person who verifiably signed them, is the device's own and the
     * sender an active device of theirs.
     */
    fun notKept(
        parts: List<IntakeObject>,
        signer: Id?,
    ) = Unit

    /**
     * The device has [parts] already and does not store them again: a statement it holds or
     * recorded as void, a header or a payload it took. They count for nobody.
     */
    fun held(parts: List<IntakeObject>) = Unit

    /** Admit the new parts together with any extra copies and dependency ids this row stores. */
    fun keepWaiting(
        row: ArrivedObject,
        parts: List<IntakeObject>,
        by: Attribution,
        missing: Map<Id, List<Id>> = emptyMap(),
    ): Boolean = parts.isEmpty() || keep(parts, by)

    /** A statement still waiting for its signer at the end of an arrival. */
    fun keepWaitingStatement(id: Id): Boolean = keep(listOf(IntakeObject.Statement(id)), Attribution(null))

    /**
     * The `deviceAdd` [add], signed by [signer], is void on the device: only its id is recorded,
     * unless a header of its device keeps its bytes beside it. One the device holds keeps them
     * at once ([keep] follows); one this arrival brings keeps them when it is decided
     * ([keptBeside]). Either way they count with the entries. [held]: the device had recorded it
     * as void before, and its bytes count for nobody where no header keeps them.
     */
    fun voidDeviceAdd(
        add: Id,
        signer: Id,
        held: Boolean = false,
    ) = Unit

    /** The void `deviceAdd` [add] was kept with a header of this arrival: its bytes go with that header. */
    fun keptBeside(add: Id): Boolean = false

    /** A removal that [removalBy] signs, its signature checked, was put off: [shuts] answers for their writing now. */
    fun putOff(removalBy: Id) = Unit

    /**
     * `true` where what a device of [writer], established by a check, wrote is put off: a
     * removal of theirs that this arrival carried was put off, and the taking rule would ask for
     * it. A writer the device cannot tell is left to the ordinary rules.
     */
    fun shuts(writer: Id): Boolean = false

    companion object {
        /** Everything is admitted, and nothing counted. */
        val Unlimited: IntakeShare = object : IntakeShare {}
    }
}

// ---------------------------------------------------------------------------- answers

/** A device's answer to one object of a bundle. */
enum class IntakeAnswer {
    /** The header taken, and its payload where one came. */
    Take,

    /** Held already, and no payload taken. */
    Have,

    /** It held the header; now the payload too. */
    Payload,

    /** A payload it erased, taken again. */
    Refetch,

    /** It waits: see [ObjectTaken.waitsFor]. */
    Wait,

    /** Refused: it fails a rule, and is not kept. */
    Refuse,

    /** Of a covered chain, and no cut-off lets it in yet. */
    Outside,

    /** It holds no key `gen` names. It waits for one. */
    NoKey,

    /** The device has stopped, or the payload is of a collection it no longer reads. */
    Stopped,

    /** A private part's, from a giver that is not an active device of its own person. */
    NotOwn,

    /** The bundle names a removal the device neither holds nor found void. */
    WaitsForRemovals,

    /**
     * Put off by the intake: the share of whom it counts against is used up
     * today, or it goes with something put off. Not taken, not made to wait, not refused: it
     * stays with the giver.
     */
    Deferred,

    /**
     * Its header (or, for a payload, the payload) came earlier in the same arrival, and was
     * judged there: nothing of this copy is stored, and it counts for
     * nobody. Only where the intake counts ([IntakeShare.counts]).
     */
    Copy,
}

/** A part of an object the app stores: the header, its payload, the `deviceAdd` beside it. */
enum class StoredPart {
    Header,
    Payload,
    DeviceAdd,
}

/** What an object of a bundle is. */
enum class ObjectKind {
    /** A row of `entries`: a header as an entry of its chain. */
    Entry,

    /** A header that comes with an entry, or that answers an ask: kept by its id alone. */
    Named,

    /** A payload of `payloads`, for a header the device holds. */
    Payload,
}

/** How a header is held: as an entry of its chain, or by its id alone. */
enum class HeldAs {
    Entry,
    ById,
}

/** What an object waits for: when one of these arrives, the app judges it again ([takeBundle]). */
sealed interface WaitsFor {
    /** A removal the bundle named. */
    data class Removal(
        val signer: Id,
        val removal: Id,
    ) : WaitsFor

    /** Any statement taken: the `deviceAdd` of `dev`, the `auth`, a grant, a key, a person. */
    data object Statement : WaitsFor

    /** The header [id]: an entry's `prev` on a chain taken in order, or the header a payload is for. */
    data class Header(val id: Id) : WaitsFor

    /** A header of [chain]: what a cut-off shows inside grows from the named entries backwards. */
    data class Chain(val chain: ChainId) : WaitsFor

    /** The next pass: an erased payload offered again in a call that took a header. */
    data object Pass : WaitsFor
}

/**
 * The answer to one object.
 *
 * @property id the header's id; for a payload, its entry's.
 * @property heldAs how a header taken is held; null where none was taken.
 * @property payload a payload was taken: with a header taken, or for one held.
 * @property waitsFor what it waits for, where [answer] is [IntakeAnswer.Wait],
 * [IntakeAnswer.NoKey], [IntakeAnswer.Outside] or [IntakeAnswer.WaitsForRemovals].
 * @property parts what of it the app may store, and nothing else: for one taken, its header and
 * the payload taken with it; for a payload taken, the payload; for one that waits, the bytes its
 * row keeps: the header (for a payload, the payload), the payload, the `deviceAdd` beside it. A
 * part put off, refused or that was a copy is not named; for one that waits, none where all of it
 * is on the device already.
 */
data class ObjectTaken(
    val id: Id,
    val kind: ObjectKind,
    val answer: IntakeAnswer,
    val heldAs: HeldAs? = null,
    val payload: Boolean = false,
    val waitsFor: Set<WaitsFor> = emptySet(),
    val parts: Set<StoredPart> = emptySet(),
)

/**
 * What the statements of a bundle came to.
 *
 * @property answers each statement offered, by id, to its answer.
 * @property statements what the device holds of the statement kind now: the app writes the
 * difference, which [taken], [dropped], [keptBeside] and [foundVoid] list.
 * @property taken the statements it now keeps.
 * @property dropped the statements a `personRemove` made void, which it keeps no more.
 * @property keptBeside the void `deviceAdd` statements it now keeps beside a header.
 * @property foundVoid the statements it found void and does not keep.
 * @property waiting the statements that wait for their signer's `personAdd`, to be offered
 * again once a statement is taken (only statement dependencies can delay it).
 * @property deferred the statements the intake put off: not
 * kept, not made to wait, not in [answers] and not in [waiting]; they wait with the giver.
 * @property losses the losses, in the order the statements were taken: each
 * statement taken that stopped the device reading a collection, with what it held of the
 * statement kind just after it took it. The app fixes a kept copy of each collection of each,
 * as in `keep.fixCopy`, in the transaction that writes this, before it takes anything else.
 */
class StatementsTaken(
    val answers: Map<Id, StatementAnswer>,
    val statements: StatementsHeld,
    val taken: List<Statement>,
    val dropped: Set<Id>,
    val keptBeside: List<Statement>,
    val foundVoid: Set<Id>,
    val waiting: List<Statement>,
    val deferred: List<Statement> = emptyList(),
    val losses: List<Loss> = emptyList(),
) {
    /** The app runs a rebuild after this: a statement was taken, dropped or kept beside (`pass.PassChange`). */
    val rebuild: Boolean get() = taken.isNotEmpty() || dropped.isNotEmpty() || keptBeside.isNotEmpty()
}

/**
 * What the rest of a bundle came to.
 *
 * @property missing the removals the bundle names that the device neither holds nor found
 * void: while there is one, every object but the statements waits for them.
 * @property objects each entry, header and payload, with its answer.
 * @property keptBeside the void `deviceAdd` statements now kept beside a header taken here.
 * @property change what the app tells the pass: the headers and payloads taken.
 */
class BundleTaken(
    val missing: Map<Id, List<Id>>,
    val objects: List<ObjectTaken>,
    val keptBeside: List<Statement>,
    val change: PassChange,
) {
    /** A statement was kept beside a header: the app runs a rebuild instead of a pass. */
    val rebuild: Boolean get() = keptBeside.isNotEmpty()

    /** The objects that wait, which the app stores with the giver, the removals named and when they came. */
    val waiting: List<ObjectTaken>
        get() = objects.filter { it.waitsFor.isNotEmpty() }
}

// ---------------------------------------------------------------------------- statements

/**
 * Takes [statements] by the statements the device holds, as
 * [takeStatement] takes each, in turn; a statement that waits is offered again after each one
 * taken, so their order does not matter to what the device holds in the end. Statements are
 * judged before anything else of a bundle (statements first).
 *
 * **Losses** are found where each statement is taken, by `keep.lossBy`, with what
 * the device holds of the statement kind just after it: a `revoke` and a new `grant` in one call
 * is a loss and a copy, and a `purge` after the loss is not in that copy
 * ([StatementsTaken.losses]). A `grant` signed before the `revoke` counts before it, wherever
 * the arrival has it, and is no loss ([grantsFirst]).
 *
 * The whole value [GiveQuestions.statements] is read once, and for each `deviceAdd` found void
 * one header of its device ([GiveQuestions.anyHeaderOf]).
 *
 * **The intake**, but in a private account: each statement is asked of
 * [share] once its fate is known. One taken or kept beside a header counts against its signer,
 * whose signature the rules checked; a removal of the host's is kept whatever the share says.
 * One that still waits at the end counts against the sender, its signer not known yet. One the
 * share does not admit is not kept: it is put off ([StatementsTaken.deferred]), and what needed
 * it is judged without it; a removal put off, taken by the rules, shuts what its signer's
 * devices wrote ([IntakeShare.putOff]). One held already, or recorded as void before, counts for
 * nobody ([IntakeShare.held]). One refused counts against the sender; so does one found void
 * now, of which only the id is recorded, but a void `deviceAdd`, which a header of the arrival
 * may keep beside it ([IntakeShare.voidDeviceAdd]). One that waits at the end is written in a row
 * of the giver ([IntakeShare.keepWaitingStatement]).
 */
fun takeStatements(
    questions: GiveQuestions,
    statements: List<Statement>,
    share: IntakeShare = IntakeShare.Unlimited,
): StatementsTaken = takeStatements(questions, statements, share) {}

/**
 * [takeStatements], in one table it adds to ([StatementTable]): k statements into n held in
 * time that grows with k + n, but for those that may stop the device reading ([Losses]): each of
 * those works out two states and copies the statements held, so m of them cost O(m·(n + k)).
 * It tells [visited] what the table and the losses looked at, so that a test bounds the work.
 */
internal fun takeStatements(
    questions: GiveQuestions,
    statements: List<Statement>,
    share: IntakeShare,
    visited: (Long) -> Unit,
): StatementsTaken {
    val before = questions.statements()
    val counts = before.account.type.countsIntake
    // A void `deviceAdd` is kept beside a header of its device (`withHeadersBeside`).
    val table = StatementTable(before.asHoldings) { devices ->
        devices.mapNotNullTo(HashSet()) { questions.anyHeaderOf(it)?.header?.device }
    }
    val answers = LinkedHashMap<Id, StatementAnswer>()
    val deferred = mutableListOf<Statement>()
    table.visited += before.statements.size + before.keptBeside.size
    val losses = Losses(table, everyTake = !before.takenByRules())
    var pending = table.grantsFirst(statements.distinctBy { it.id })
    var progress = true
    while (progress) {
        progress = false
        val next = mutableListOf<Statement>()
        for (statement in pending) {
            val answer = table.judge(statement)
            if (counts && !decide(share, statement, answer, recorded = statement.id in before.foundVoid)) {
                deferred += statement
                answers -= statement.id
                continue
            }
            losses.hold(statement, answer)
            answers[statement.id] = answer
            if (answer == StatementAnswer.Wait) next += statement
            if (answer == StatementAnswer.Take || answer == StatementAnswer.Keep) progress = true
        }
        pending = next
    }
    // What still waits is made to wait on the device: kept, its signer not established yet.
    val waiting = pending.filter { statement ->
        val kept = !counts || decide(share, statement, StatementAnswer.Wait, recorded = false, atEnd = true)
        if (!kept) {
            deferred += statement
            answers -= statement.id
        }
        kept
    }
    val after = StatementsHeld.of(table.holdings())
    visited(table.visited)
    return StatementsTaken(
        answers = answers,
        statements = after,
        taken = after.statements.values.filter { it.id !in before.statements },
        dropped = before.statements.keys - after.statements.keys,
        keptBeside = after.keptBeside.values.filter { it.id !in before.keptBeside },
        foundVoid = after.foundVoid - before.foundVoid,
        waiting = waiting,
        deferred = deferred,
        losses = losses.found,
    )
}

/**
 * [statements] in the order [takeStatements] takes them: as they came, but each `grant` to the
 * device's person that the arrival brings goes before the first `revoke` in it of another grant
 * of theirs on that collection, held or come before it, that the same signer signed after it, by
 * `n`. So a level lowered by a `grant` and a `revoke` after it is no loss. A
 * grant signed after the `revoke` keeps its place, and the loss is one. A `revoke` of a grant the
 * device does not hold stops it reading nothing, and brings no grant forward.
 */
private fun StatementTable.grantsFirst(statements: List<Statement>): List<Statement> {
    val own = statements.filterIsInstance<Grant>().filter { it.person == person }
    if (own.isEmpty() || statements.none { it is Revoke }) return statements
    // Each grant leaves its queue once: the work grows with the arrival, not with its square.
    val queues = own.groupBy { it.by to it.collection }
        .mapValues { (_, grants) -> ArrayDeque(grants.sortedBy { it.base.n }) }
    val placed = LinkedHashMap<Id, Statement>()
    for (statement in statements) {
        if (statement is Revoke) {
            val revoked = (held(statement.grant) ?: placed[statement.grant]) as? Grant
            val queue = revoked?.takeIf { it.person == person }?.let { queues[statement.by to it.collection] }
            while (queue != null && queue.isNotEmpty() && queue.first().base.n < statement.base.n) {
                queue.removeAt(0).let { placed[it.id] = it }
            }
        }
        placed[statement.id] = statement
    }
    return placed.values.toList()
}

/**
 * `true` where every statement these hold, or keep beside a header, is of a signer and a kind
 * the rules take (`account.judgeStatement`): the host's, or a guest's `deviceAdd` or
 * `deviceRemove`. A device holds only what it took by the rules, so only holdings made by hand
 * fail it.
 */
private fun StatementsHeld.takenByRules(): Boolean {
    val host = account.host
    val taken = { statement: Statement ->
        statement.by == host || statement is DeviceAdd || statement is DeviceRemove
    }
    return statements.values.all(taken) && keptBeside.values.all(taken)
}

/**
 * The losses of [takeStatements], found where each statement is taken, by
 * `keep.lossBy` with the states of what the device holds just before and just after it. Those
 * states are worked out only for a statement that may stop the device reading a collection
 * ([mayStopReading]), or for every `Take` with [everyTake]; the one before is kept from the
 * statement before while the device holds the same statements.
 *
 * @param everyTake the device holds a statement the rules do not take ([takenByRules]), on
 * which [mayStopReading] does not hold: every `Take` works out the states, as for each before.
 */
private class Losses(
    private val table: StatementTable,
    private val everyTake: Boolean,
) {
    val found = mutableListOf<Loss>()

    /** The state of what [table] holds now, where worked out since it last changed. */
    private var state: AccountState? = null

    /** The device answered [answer] to [statement], which [table] then holds. */
    fun hold(
        statement: Statement,
        answer: StatementAnswer,
    ) {
        if (answer != StatementAnswer.Take || (!everyTake && !mayStopReading(statement))) {
            if (table.hold(statement, answer)) state = null
            return
        }
        val before = table.holdings()
        val beforeState = state ?: stateOf(StatementsHeld.of(before))
        table.hold(statement, answer)
        val after = StatementsHeld.of(table.holdings())
        state = stateOf(after)
        lossBy(before, beforeState, statement.id, after)?.let(found::add)
    }

    private fun stateOf(held: StatementsHeld): AccountState {
        table.visited += held.statements.size + held.keptBeside.size
        return held.state
    }

    /**
     * `false` only where taking [statement], which the rules answered `Take`, cannot stop the
     * device reading a collection it reads now (`keep.reads`): its state after reads every
     * collection the state before does. The device reads none while it does not hold its own
     * `deviceAdd`. Otherwise only these take from what it reads: a `deviceCut` or a
     * `deviceRemove` of the device, a `personRemove` of its person or of the person whose
     * `deviceAdd` made the device, a `revoke` of a grant to its person, and a
     * `collectionDelete` on a guest's device. A device of the host's stops reading nothing by a
     * `collectionDelete`: an active one fixes no copy (`keep.lossBy`), and one that is not
     * active reads nothing. Every other kind only adds a person, a device, a collection, a
     * grant, or nothing `reads` looks at. A new kind fails to compile here until it is placed.
     *
     * The premise: the device holds only what the rules take ([takenByRules]), the host's
     * statements and of a guest only a `deviceAdd` or a `deviceRemove`. So a grant is the
     * host's, and a `personRemove` makes void only `deviceAdd` and `deviceRemove` statements of
     * the person it names, which change only that person's devices. A device that holds
     * another, made by hand, is not gated: every `Take` works out the states ([everyTake]).
     */
    private fun mayStopReading(statement: Statement): Boolean {
        val device = table.device
        val own = device?.let(table::held) as? DeviceAdd ?: return false
        return when (statement) {
            is DeviceCut -> statement.device == device

            is DeviceRemove -> statement.device == device

            is PersonRemove -> statement.person == table.person || statement.person == own.by

            is Revoke -> (table.held(statement.grant) as? Grant)?.person == table.person

            is CollectionDelete -> table.person != table.account.host

            is Genesis, is Settings, is PersonAdd, is Rename, is Create, is Grant,
            is Rekey, is Purge, is DeviceAdd, is CutPage,
            -> false
        }
    }
}

/**
 * The intake's decision for [statement], answered [answer]: `false` where it would be kept and
 * [share] puts it off. One that waits is decided [atEnd] of the call, once it can no longer be
 * taken in it: made to wait, its signer not established yet, in a row of the giver. One held, or
 * found void that the device had [recorded] as void before, counts for nobody. A removal taken by
 * the rules and put off shuts what its signer's devices wrote ([IntakeShare.putOff]); one found
 * void, refused or waiting sets nothing.
 */
@Suppress("CyclomaticComplexMethod") // One branch for each answer of the rules.
private fun decide(
    share: IntakeShare,
    statement: Statement,
    answer: StatementAnswer,
    recorded: Boolean,
    atEnd: Boolean = false,
): Boolean {
    val obj = listOf(IntakeObject.Statement(statement.id))
    // Taken, kept beside, found void: the rules checked its signature. Held: they did then.
    // Refused, or waiting: nobody is known to have signed it.
    val signer = statement.by.takeIf { answer != StatementAnswer.Refuse && answer != StatementAnswer.Wait }
    val removal = statement.removal()
    return when (answer) {
        StatementAnswer.Wait -> !atEnd || share.keepWaitingStatement(statement.id)

        StatementAnswer.Have -> true.also { share.held(obj) }

        StatementAnswer.Refuse -> true.also { share.notKept(obj, signer) }

        // Only its id is kept: the bytes are the sender's, but those a header keeps beside it, or
        // nobody's where the device had recorded it as void.
        StatementAnswer.Void -> true.also {
            when {
                statement is DeviceAdd -> share.voidDeviceAdd(statement.id, statement.by, held = recorded)
                recorded -> share.held(obj)
                else -> share.notKept(obj, signer)
            }
        }

        StatementAnswer.Take -> share.keep(obj, Attribution(signer, removalOfHost = removal == true))
            .also { if (!it && removal != null) share.putOff(statement.by) }

        // Void, and kept beside a header the device holds: as bytes beside it, with the entries.
        StatementAnswer.Keep -> {
            share.voidDeviceAdd(statement.id, statement.by, held = recorded)
            share.keep(obj, Attribution(signer))
        }
    }
}

/**
 * [held] with one header of each device whose `deviceAdd` taking [statement] may find void:
 * the statement's own, and for a `personRemove` each `deviceAdd` of its person. Only whether
 * one is held is read ([takeStatement] keeps a void `deviceAdd` beside a header of its device).
 */
fun withHeadersBeside(
    questions: GiveQuestions,
    held: Holdings,
    statement: Statement,
): Holdings {
    val devices = when (statement) {
        is DeviceAdd -> listOf(statement.id)
        is PersonRemove -> held.statements.values.filter { it is DeviceAdd && it.by == statement.person }.map { it.id }
        else -> emptyList()
    }
    val headers = devices.mapNotNull { questions.anyHeaderOf(it)?.header }
    return if (headers.isEmpty()) held else held.copy(headers = headers.associateBy { it.id })
}

// ---------------------------------------------------------------------------- the rest

/**
 * Takes what [bundle] holds but its statements, from [giver], a device id, after
 * [takeStatements] took its statements and the app wrote what that gave (and rebuilt, where it
 * asked to): an arrival, a session's bundle or what the app joined of it with what waits from
 * the same giver.
 *
 * - **The taking rule.** Nothing is taken while the device neither holds nor has found void
 *   each removal the bundle names; a removal by a person whose `personRemove` it holds is void
 *   there. Then every object waits for the removals it lacks.
 * - **A private part** is taken only from a giver that is, by the device's state now, an
 *   active device of its own person; no header of it by id.
 * - Each entry as `takeEntry` takes it, each header that comes with one as a header by id,
 *   and each payload for a header the device holds. What one taking lets in is offered again,
 *   until nothing more is taken: the bundle's order does not change the outcome.
 * - **What comes with an entry** includes only headers reachable through its `replaces`
 *   links within the bundle's rows for that entry. Any other header is refused, unless the
 *   device asked this giver for it, and counts as refused ([IntakeAnswer.Refuse], in its place).
 * - A header in [asked], one the device asked this giver for, is taken as an entry of its
 *   chain, or else kept by its id.
 * - **The intake**, but in a private account: each part of the
 *   arrival is asked of [share] once, when its fate is known. One that would be kept, taken or
 *   made to wait, counts against the person who verifiably signed it ([Attribution]); one the
 *   share does not admit is not kept, not made to wait, and answers [IntakeAnswer.Deferred].
 *   One the device holds already counts for nobody ([IntakeShare.held]); one refused, against
 *   the sender ([IntakeShare.notKept]). Where a removal of this arrival was put off
 *   ([IntakeShare.shuts]), what a device of its signer established by a check wrote is put off
 *   too. Where the share counts ([IntakeShare.counts]), a part is judged where it first comes in
 *   the bundle, rows refused in their place included, and a later copy of it answers
 *   [IntakeAnswer.Copy] and counts for nobody; each answer names the parts the app may store
 *   ([ObjectTaken.parts]).
 *
 * What waits is judged again, once something it waits for arrives, by [takeObjects].
 *
 * It reads the statements as a whole value, and headers by id: each object's own, its `prev`,
 * and on a covered chain the headers back from a named entry. An erased payload asks for its
 * item's winners and alternatives ([resolveFields]).
 */
fun takeBundle(
    questions: GiveQuestions,
    giver: Id,
    bundle: ArrivedBundle,
    share: IntakeShare = IntakeShare.Unlimited,
    asked: Set<Id> = emptySet(),
): BundleTaken = takeAll(
    questions = questions,
    giver = giver,
    removals = bundle.removals,
    offered = objectsOf(bundle, asked),
    deviceAdds = bundle.allStatements.filterIsInstance<DeviceAdd>(),
    share = share,
)

/**
 * Of [removals], each signer's that the device of [questions] neither holds nor found void: what
 * the objects of a bundle that names them wait for ([BundleTaken.missing]). A removal by a person
 * whose `personRemove` the device holds is void there.
 */
fun missingRemovals(
    questions: GiveQuestions,
    removals: Map<Id, List<Id>>,
): Map<Id, List<Id>> {
    if (removals.isEmpty()) return emptyMap()
    return questions.statements().missingRemovals(removals)
}

private fun StatementsHeld.missingRemovals(removals: Map<Id, List<Id>>): Map<Id, List<Id>> = buildMap {
    for ((signer, ids) in removals) {
        if (signer != account.host && signer in state.removedPeople) continue
        val missing = ids.filterNot(::knowsStatement)
        if (missing.isNotEmpty()) put(signer, missing)
    }
}

/**
 * `true` where [giver] may not hand the payload of the header [entry] that the device of
 * [questions] holds: it is of a private part, and [giver] is not an active device of the device's
 * own person. [takeBundle] answers such a payload [IntakeAnswer.NotOwn], whether or not this build
 * can read it: the app asks this before it leaves out a payload that waits, so that a giver's
 * check this build can make comes first.
 */
fun isPayloadNotOwn(
    questions: GiveQuestions,
    giver: Id,
    entry: Id,
): Boolean {
    val header = questions.header(entry)?.header ?: return false
    return questions.statements().isNotOwn(header, giver)
}

private fun StatementsHeld.isNotOwn(
    header: EntryHeader,
    giver: Id,
): Boolean = asHoldings.privatePartOfHeader(header) != null && !state.isActiveDeviceOf(giver, person)

/**
 * Judges again [objects], what waited of what one giver handed over with [removals] named, as
 * the app stored it, by the state as it is now: the form apart from an arrival's, where nothing
 * is counted and nothing is put off (what waits counted when it arrived). Each answer names what
 * the app keeps of it ([ObjectTaken.parts]). A `deviceAdd` of [deviceAdds] that is void is kept
 * beside a header of its device that the device holds now.
 */
fun takeObjects(
    questions: GiveQuestions,
    giver: Id,
    removals: Map<Id, List<Id>>,
    objects: List<ArrivedObject>,
    deviceAdds: List<DeviceAdd> = emptyList(),
): BundleTaken = takeAll(questions, giver, removals, objects.map { Offered(it) }, deviceAdds, IntakeShare.Unlimited)

/**
 * One object of an arrival, in its place: [comes] is `false` for a header its row brought that
 * its entry does not name, refused in its place; [namer] is the entry of the arrival that names
 * a header that came with it, as checked here and never as anyone says.
 */
private class Offered(
    val obj: ArrivedObject,
    val comes: Boolean = true,
    val namer: ArrivedHeader? = null,
)

/** [takeBundle] and [takeObjects]: [offered], with their places, from [giver]. */
@Suppress("LongParameterList") // What came, from whom, and the intake's share.
private fun takeAll(
    questions: GiveQuestions,
    giver: Id,
    removals: Map<Id, List<Id>>,
    offered: List<Offered>,
    deviceAdds: List<DeviceAdd>,
    share: IntakeShare,
): BundleTaken {
    val judge = ByIndex(questions, giver, share, deviceAdds, offered)
    offered.indices.filterNot { offered[it].comes }.forEach(judge::refusedInPlace)
    val judged = offered.indices.filter { offered[it].comes }
    val missing = judge.statements.missingRemovals(removals)
    if (missing.isNotEmpty()) {
        val waits = missing.flatMap { (signer, ids) -> ids.map { WaitsFor.Removal(signer, it) } }.toSet()
        val answers = judged.associateWith { judge.named(it, judge.waitsForRemovals(it, waits, missing)) }
        return BundleTaken(
            missing = missing,
            objects = offered.indices.map { answers[it] ?: judge.refused(it) },
            keptBeside = emptyList(),
            change = PassChange.None,
        )
    }
    val answers = judgeAll(judge, judged)
    return BundleTaken(
        missing = emptyMap(),
        objects = offered.indices.map { answers[it] ?: judge.refused(it) },
        keptBeside = deviceAdds.distinctBy { it.id }.filter(judge::keepsBeside),
        change = PassChange(headers = judge.takenHeaders, payloads = judge.takenPayloads),
    )
}

/**
 * Offers each object of [indices] once, and again each one that waits where something taken can
 * let it in: the entries after a header taken, the `prev` of one, a payload or a second copy of
 * it. Then, while anything more is taken, every object that waits. The order the objects came in
 * does not change the outcome, and a bundle in the order a giver sends it is offered once.
 *
 * The intake: an object whose answer is final is settled when it is given; one that still waits
 * at the end is decided then, once ([ByIndex.settle]).
 */
private fun judgeAll(
    judge: ByIndex,
    indices: List<Int>,
): Map<Int, ObjectTaken> {
    val objects = judge.objects
    val answers = HashMap<Int, ObjectTaken>()
    val byPrev = indices.groupBy { objects[it].header?.prev }
    val byId = indices.groupBy { objects[it].id }
    val work = indices.toMutableList()
    val offer = { index: Int ->
        val answer = judge.offer(index)
        answers[index] = if (answer.answer.isRetried() || answer.answer == IntakeAnswer.Refetch) {
            answer
        } else {
            judge.settle(index, answer)
        }
        answer
    }
    var next = 0
    var progress = true
    while (progress) {
        while (next < work.size) {
            val index = work[next++]
            // An object woken twice is judged again once: an answer that is final stays.
            if (answers[index]?.answer?.isRetried() == false) continue
            val answer = offer(index)
            if (answer.heldAs != null || answer.payload) {
                val prev = objects[index].header?.prev
                val woken = byPrev[answer.id].orEmpty() + byId[prev].orEmpty() + byId[answer.id].orEmpty()
                work += woken.filter { answers[it]?.answer?.isRetried() == true }
            }
        }
        val before = judge.takenCount
        indices
            .filter { answers[it]?.answer?.isRetried() == true }
            .forEach { offer(it) }
        progress = judge.takenCount != before
    }
    // What still waits is made to wait on the device: decided now, in the order it came.
    indices
        .filter { answers[it]?.answer?.isRetried() == true }
        .forEach { answers[it] = judge.settle(it, answers.getValue(it)) }
    // An erased payload taken again before a header of this call was taken was decided on the
    // state before it: where any header was taken, it waits for the pass.
    indices.filter { answers[it]?.answer == IntakeAnswer.Refetch }
        .forEach { answers[it] = judge.finishRefetch(it, answers.getValue(it)) }
    return indices.associateWith { judge.named(it, answers.getValue(it)) }
}

private fun IntakeAnswer.isRetried(): Boolean =
    this == IntakeAnswer.Wait || this == IntakeAnswer.Outside || this == IntakeAnswer.NoKey

/** An answer that refuses the object whole: what of it came counts against the sender, held or not. */
private fun IntakeAnswer.isRefusal(): Boolean = this == IntakeAnswer.Refuse || this == IntakeAnswer.NotOwn

/**
 * One object a giver handed over: a row of `entries` ([ObjectKind.Entry]), a header that came
 * with one or answers an ask ([ObjectKind.Named]), or a payload ([ObjectKind.Payload], with no
 * [header]: the entry is [id]). What waits is stored as these, with its giver and the removals
 * its bundle named.
 *
 * @property asked an entry the device asked this giver for: taken as an entry of its chain,
 * or else kept by its id.
 * @property beside the statement that came beside it in its row, where any: the `deviceAdd` of
 * its `dev` as a giver sends it.
 */
data class ArrivedObject(
    val kind: ObjectKind,
    val header: ArrivedHeader?,
    val id: Id,
    val withPayload: Boolean,
    val asked: Boolean = false,
    val beside: Statement? = null,
) {
    /** Metered intake charges and keeps only this header's own add. An unlimited wait keeps any companion. */
    internal val ownBeside: DeviceAdd?
        get() = (beside as? DeviceAdd)?.takeIf { it.id == header?.device }

    companion object {
        fun entry(
            header: ArrivedHeader,
            withPayload: Boolean,
            asked: Boolean = false,
            beside: Statement? = null,
        ) = ArrivedObject(ObjectKind.Entry, header, header.id, withPayload, asked, beside)

        fun named(
            header: ArrivedHeader,
            beside: Statement? = null,
        ) = ArrivedObject(ObjectKind.Named, header, header.id, withPayload = false, beside = beside)

        fun payload(entry: Id) = ArrivedObject(ObjectKind.Payload, null, entry, withPayload = true)
    }
}

/**
 * The objects of [bundle] in its order, each in its place: a header its row does not name is
 * refused there; a header that came with an entry that names it has that entry as its namer.
 */
private fun objectsOf(
    bundle: ArrivedBundle,
    asked: Set<Id>,
): List<Offered> {
    val namedByEntry = bundle.entries.groupBy { it.header.id }.mapValues { (_, rows) -> namedBy(rows) }
    val rows = bundle.entries.flatMap { row ->
        val named = namedByEntry.getValue(row.header.id)
        val entry = ArrivedObject.entry(row.header, row.withPayload, row.header.id in asked, row.deviceAdd)
        listOf(Offered(entry)) + row.named.map {
            val names = it.header.id in named
            Offered(
                obj = ArrivedObject.named(it.header, it.deviceAdd),
                comes = names || it.header.id in asked,
                namer = row.header.takeIf { names },
            )
        }
    }
    return rows + bundle.payloads.map { Offered(ArrivedObject.payload(it)) }
}

/**
 * What the entry of [rows], the rows of one entry in a bundle, names: the ids in its `replaces`,
 * and in the `replaces` of each header of those rows so reached, in turn. A giver sends an entry
 * in several rows where one would not fit a part. A header the device could not open names
 * nothing it can read: an entry it could not open brings nothing.
 */
internal fun namedBy(rows: List<ArrivedEntry>): Set<Id> {
    fun replacesOf(header: ArrivedHeader): List<Id> =
        (header as? ArrivedHeader.Opened)?.header?.change?.replaces?.sorted().orEmpty()

    val entry = rows.first().header
    val byId = rows.flatMap { it.named }.groupBy { it.header.id }
    val reached = HashSet<Id>()
    val todo = replacesOf(entry).toMutableList()
    var next = 0
    while (next < todo.size) {
        val id = todo[next++]
        if (id == entry.id || !reached.add(id)) continue
        byId[id].orEmpty().forEach { todo += replacesOf(it.header) }
    }
    return reached
}

/**
 * The entry and delivery rules over what [questions] answer, with what this call took on top:
 * nothing is written until the app writes the outcome. Objects are named by their place in the
 * arrival.
 */
@Suppress("TooManyFunctions") // One function for each kind of object, the lookups by index, and the intake.
private class ByIndex(
    private val questions: GiveQuestions,
    private val giver: Id,
    private val share: IntakeShare,
    deviceAdds: List<DeviceAdd>,
    private val offered: List<Offered>,
) {
    val statements = questions.statements()
    private val holdings = statements.asHoldings
    private val state = statements.state
    private val keys = statements.keys
    private val rules = HeaderRules(holdings, state, keys)
    private val entries = EntryIntake(holdings, state, keys, rules.cutOffs, ::held, ::counts)
    private val read = HashMap<Id, HeldHeader?>()
    private val taken = LinkedHashMap<Id, EntryHeader>()
    private val wholeTaken = HashMap<Id, Boolean>()
    private val payloads = LinkedHashSet<Id>()

    /** The intake is asked: not in a private account. */
    private val asks = holdings.account.type.countsIntake

    /** It counts: each part is judged where it first comes, and the answers name what was admitted. */
    private val strict = asks && share.counts
    private val arrivedAdds = deviceAdds.associateBy { it.id }
    private val checkedAdds = HashMap<Id, Boolean>()

    /** Of each place, whether its object is a copy of one that came before it; and whether its payload is. */
    private val copy = BooleanArray(offered.size)
    private val payloadCopy = BooleanArray(offered.size)

    /** Each object as it is judged: a payload that came before it in the arrival is not judged with it again. */
    val objects: List<ArrivedObject>

    /** Where the intake counts, the place each part first came in. */
    private val first = HashMap<IntakeObject, Int>()

    init {
        if (strict) {
            offered.forEachIndexed { index, one -> partsOf(one.obj).forEach { part -> first.getOrPut(part) { index } } }
        }
        objects = offered.mapIndexed { index, one ->
            val obj = one.obj
            if (!strict) return@mapIndexed obj
            copy[index] = first.getValue(mainPart(obj)) < index
            payloadCopy[index] = obj.kind == ObjectKind.Entry && obj.withPayload &&
                first.getValue(IntakeObject.Payload(obj.id)) < index
            if (payloadCopy[index]) obj.copy(withPayload = false) else obj
        }
    }

    /** What the intake decided of an object while it was judged, by its place: parts kept, parts put off. */
    private val decided = HashMap<Int, Pair<List<IntakeObject>, List<IntakeObject>>>()

    /** What the answer of each place names, where the intake counts and it waits. */
    private val rowParts = HashMap<Int, Set<StoredPart>>()
    private var current = -1

    val takenCount: Int get() = taken.size + payloads.size
    val takenHeaders: Set<Id> get() = taken.keys
    val takenPayloads: Set<Id> get() = payloads

    /**
     * A void `deviceAdd` is kept beside a header of its device that the device holds,
     * where the intake keeps it: with its header, where one of this arrival keeps it.
     */
    fun keepsBeside(add: DeviceAdd): Boolean = !holdings.holdsStatement(add.id) &&
        judgeStatement(add, holdings) == StatementAnswer.Void &&
        (taken.values.any { it.device == add.id } || questions.anyHeaderOf(add.id) != null) &&
        (!asks || share.keep(listOf(IntakeObject.Statement(add.id)), Attribution(signer = add.by)))

    /** [offered] is of a private part, and the giver is not an active device of the device's own person. */
    private fun isNotOwn(offered: ArrivedObject): Boolean {
        val header = offered.header?.let(::typed) ?: held(offered.id) ?: return false
        return statements.isNotOwn(header, giver)
    }

    /** Decide the payload once its destination is known. A waiting entry also copies its header. */
    fun finishRefetch(
        index: Int,
        refetch: ObjectTaken,
    ): ObjectTaken {
        current = index
        if (taken.isNotEmpty()) {
            payloads -= refetch.id
            val wait = ObjectTaken(refetch.id, refetch.kind, IntakeAnswer.Wait, waitsFor = setOf(WaitsFor.Pass))
            return settle(index, wait)
        }
        return if (putsOffPayload(checkNotNull(held(refetch.id)))) {
            payloads -= refetch.id
            ObjectTaken(refetch.id, refetch.kind, IntakeAnswer.Deferred)
        } else {
            settle(index, refetch)
        }
    }

    /** The object at [index], judged by itself: a copy of one before it is not judged again. */
    fun offer(index: Int): ObjectTaken {
        current = index
        val offered = objects[index]
        return when {
            copy[index] -> ObjectTaken(offered.id, offered.kind, IntakeAnswer.Copy)
            offered.kind == ObjectKind.Payload -> payload(offered.id)
            else -> header(offered)
        }
    }

    /** The answer of the object at [index], refused in its place. */
    fun refused(index: Int): ObjectTaken = offered[index].obj.let { ObjectTaken(it.id, it.kind, IntakeAnswer.Refuse) }

    /** [answer], of the object at [index], with the parts the app may store of it. */
    fun named(
        index: Int,
        answer: ObjectTaken,
    ): ObjectTaken {
        val parts = if (strict) rowParts[index] ?: admitted(answer) else unlimitedParts(objects[index], answer)
        return if (parts.isEmpty()) answer else answer.copy(parts = parts)
    }

    // ------------------------------------------------------------------------ the intake

    /**
     * The intake for the object at [index], answered [taken], once: its parts that were not
     * decided while it was judged. Of one that waits, those not held are made to wait, and are
     * kept where the share admits them, else it is [IntakeAnswer.Deferred]; of one whose answer is
     * final, they are not kept: those the device holds count for nobody, the rest are refused. A
     * copy, and a payload that came before with the same entry, count for nobody.
     */
    @Suppress("ReturnCount") // Nothing counts, a copy, or what was not decided while it was judged.
    fun settle(
        index: Int,
        taken: ObjectTaken,
    ): ObjectTaken {
        if (!asks || taken.answer == IntakeAnswer.Copy) return taken
        val (kept, putOff) = decided[index] ?: (emptyList<IntakeObject>() to emptyList())
        val rest = partsOf(objects[index]) - kept.toSet() - putOff.toSet()
        return if (taken.answer.isRetried()) {
            waits(index, taken, rest)
        } else {
            taken.also { notKept(index, rest, refused = taken.answer.isRefusal()) }
        }
    }

    /**
     * [parts] of the object at [index] are not kept: all of them refused where its answer is a
     * refusal, else those the device holds count for nobody and the rest are refused.
     */
    private fun notKept(
        index: Int,
        parts: List<IntakeObject>,
        refused: Boolean,
    ) {
        val (held, rest) = if (refused) emptyList<IntakeObject>() to parts else parts.partition(::isHeld)
        if (held.isNotEmpty()) share.held(held)
        if (rest.isNotEmpty()) share.notKept(rest, signerOf(index))
    }

    /** [rest] of the object at [index], which waits: made to wait where the share admits it, else put off. */
    private fun waits(
        index: Int,
        taken: ObjectTaken,
        rest: List<IntakeObject>,
    ): ObjectTaken {
        // A payload that waits for the pass, of a header held: the header came again.
        val again = rest.filter { it is IntakeObject.Header && held(it.id) != null }
        if (again.isNotEmpty()) share.held(again)
        val fresh = rest - again.toSet()
        if (fresh.isNotEmpty() && !share.keepWaiting(objects[index], fresh, attributionOf(index))) {
            return ObjectTaken(taken.id, taken.kind, IntakeAnswer.Deferred)
        }
        if (strict) rowParts[index] = rowOf(index, fresh)
        return taken
    }

    /**
     * What the row of the object at [index] that waits keeps, of [fresh], its parts the intake
     * admitted or that wait on the device already: nothing where all of it is held already.
     */
    private fun rowOf(
        index: Int,
        fresh: List<IntakeObject>,
    ): Set<StoredPart> {
        if (fresh.isEmpty()) return emptySet()
        val offered = objects[index]
        val add = offered.ownBeside?.takeIf { share.keptBeside(it.id) }
        val payload = IntakeObject.Payload(offered.id).takeIf { it in fresh }
        return setOfNotNull(
            mainOf(offered),
            StoredPart.Payload.takeIf { payload != null },
            StoredPart.DeviceAdd.takeIf { add != null },
        )
    }

    /** A header a row brought that its entry does not name, at [index]: refused in its place, or a copy. */
    fun refusedInPlace(index: Int) {
        if (!asks) return
        val parts = partsOf(offered[index].obj)
        val judged = if (strict) parts.filter { first.getValue(it) == index } else parts
        if (judged.isNotEmpty()) share.notKept(judged, signerOf(index))
    }

    /**
     * The object at [index], of a bundle that names a removal the device lacks: it waits for
     * them, or is put off. What of it the device holds already counts for nobody, and is not
     * asked of the writer's share.
     */
    @Suppress("ReturnCount") // A copy, not its own person's, put off, or made to wait.
    fun waitsForRemovals(
        index: Int,
        waits: Set<WaitsFor>,
        missing: Map<Id, List<Id>>,
    ): ObjectTaken {
        current = index
        val offered = objects[index]
        if (copy[index]) return ObjectTaken(offered.id, offered.kind, IntakeAnswer.Copy)
        val parts = partsOf(offered)
        if (isNotOwn(offered)) {
            if (asks) share.notKept(parts, signerOf(index))
            return ObjectTaken(offered.id, offered.kind, IntakeAnswer.NotOwn)
        }
        val deferred = ObjectTaken(offered.id, offered.kind, IntakeAnswer.Deferred)
        if (asks) {
            val writer = signerOf(index)
            if (writer != null && share.shuts(writer)) return deferred
            val held = parts.filter(::isHeld)
            if (held.isNotEmpty()) share.held(held)
            val fresh = parts - held.toSet()
            if (fresh.isNotEmpty() && !share.keepWaiting(offered, fresh, attributionOf(index), missing)) return deferred
            if (strict) rowParts[index] = rowOf(index, fresh)
        }
        return ObjectTaken(offered.id, offered.kind, IntakeAnswer.WaitsForRemovals, waitsFor = waits)
    }

    /** [part] is held on the device: a header, as an entry or by id; a payload, as a value. */
    private fun isHeld(part: IntakeObject): Boolean = when (part) {
        is IntakeObject.Header -> held(part.id) != null
        is IntakeObject.Payload -> payloadState(part.entry) == PayloadState.Held
        else -> false
    }

    private fun partsOf(offered: ArrivedObject): List<IntakeObject> = when (offered.kind) {
        ObjectKind.Payload -> listOf(IntakeObject.Payload(offered.id))

        ObjectKind.Entry, ObjectKind.Named -> listOfNotNull(
            IntakeObject.Header(offered.id),
            IntakeObject.Payload(offered.id).takeIf { offered.withPayload },
        )
    }

    /** The part an object is a copy by: its header, or for a payload, the payload. */
    private fun mainPart(offered: ArrivedObject): IntakeObject = when (offered.kind) {
        ObjectKind.Payload -> IntakeObject.Payload(offered.id)
        ObjectKind.Entry, ObjectKind.Named -> IntakeObject.Header(offered.id)
    }

    private fun mainOf(offered: ArrivedObject): StoredPart =
        if (offered.kind == ObjectKind.Payload) StoredPart.Payload else StoredPart.Header

    /** What the app may store of [answer], where the intake counts: what was taken. */
    private fun admitted(answer: ObjectTaken): Set<StoredPart> = when {
        answer.heldAs != null -> setOfNotNull(StoredPart.Header, StoredPart.Payload.takeIf { answer.payload })
        answer.payload -> setOf(StoredPart.Payload)
        else -> emptySet()
    }

    /** What the app stores of [answer] where nothing counts: what was taken, or all of one that waits. */
    private fun unlimitedParts(
        offered: ArrivedObject,
        answer: ObjectTaken,
    ): Set<StoredPart> = when {
        answer.waitsFor.isNotEmpty() -> setOfNotNull(
            mainOf(offered),
            StoredPart.Payload.takeIf { offered.withPayload },
            StoredPart.DeviceAdd.takeIf { offered.beside != null && offered.kind != ObjectKind.Payload },
        )

        else -> admitted(answer)
    }

    /**
     * Whom the object at [index], kept, counts against: its header's verified writer, or the
     * entry's of the arrival that names it; a payload's, the writer of the header the device holds.
     */
    private fun attributionOf(index: Int): Attribution {
        val offered = objects[index]
        val header = offered.header?.let(::typed)
        if (header == null || held(header.id) != null) return Attribution(signer = held(offered.id)?.let(::writerOf))
        val namer = this.offered[index].namer?.let(::typed)?.let(::writerOf)
        return Attribution(signer = writerOf(header), namer = namer)
    }

    /** The person who verifiably signed the object at [index], for what is not kept of it (rule 6). */
    private fun signerOf(index: Int): Id? {
        val offered = this.offered[index].obj
        return (offered.header?.let(::typed) ?: held(offered.id))?.let(::writerOf)
    }

    /**
     * The verified writer of [header]: its signature checked against the `deviceAdd` of its
     * `dev` the device holds, or that came in this arrival and whose own signatures the rules
     * check.
     */
    private fun writerOf(header: EntryHeader): Id? = if (!header.signed) {
        null
    } else {
        ((holdings.statement(header.device) as? DeviceAdd) ?: arrivedAdds[header.device]?.takeIf(::checks))?.by
    }

    /** The rules check the signatures of [add], which came in this arrival: it is taken, or found void. */
    private fun checks(add: DeviceAdd): Boolean = checkedAdds.getOrPut(add.id) {
        val verdict = judgeStatement(add, holdings)
        verdict == StatementAnswer.Take || verdict == StatementAnswer.Void
    }

    /** Asked of the share while judging: [parts] are kept, or put off. */
    private fun keeps(
        parts: List<IntakeObject>,
        by: Attribution,
    ): Boolean {
        val kept = !asks || share.keep(parts, by)
        val (before, putOff) = decided[current] ?: (emptyList<IntakeObject>() to emptyList())
        decided[current] = if (kept) (before + parts) to putOff else before to (putOff + parts)
        return kept
    }

    /** [parts] are put off without being asked: a removal of [writer], established by a check, was put off (rule 9). */
    private fun shut(
        parts: List<IntakeObject>,
        writer: Id?,
    ): Boolean {
        if (!asks || writer == null || !share.shuts(writer)) return false
        val (before, putOff) = decided[current] ?: (emptyList<IntakeObject>() to emptyList())
        decided[current] = before to (putOff + parts)
        return true
    }

    // ------------------------------------------------------------------------ headers

    private fun header(offered: ArrivedObject): ObjectTaken {
        val arrived = checkNotNull(offered.header)
        val header = typed(arrived)
        val kind = offered.kind
        return when {
            statements.isNotOwn(header, giver) ->
                ObjectTaken(header.id, kind, IntakeAnswer.NotOwn)

            !state.isActive(holdings.device) -> ObjectTaken(header.id, kind, IntakeAnswer.Stopped)

            held(header.id) != null -> heldHeader(header, kind, offered.withPayload)

            shut(partsOf(offered), writerOf(header)) -> ObjectTaken(header.id, kind, IntakeAnswer.Deferred)

            else -> judgeNew(header, offered)
        }
    }

    /** A header the device does not hold, as an entry of its chain or by id (`takeEntry`'s rule). */
    private fun judgeNew(
        header: EntryHeader,
        offered: ArrivedObject,
    ): ObjectTaken {
        val kind = offered.kind
        val entry = if (kind == ObjectKind.Entry) {
            entries.judge(header)
        } else {
            null
        }
        // A requested entry that cannot be taken in its chain may still be kept by id.
        val answer = entry?.takeUnless { offered.asked && it != EntryAnswer.Take }
            ?: judgeHeaderById(header, holdings, state, keys)
        val heldAs = if (entry == EntryAnswer.Take) HeldAs.Entry else HeldAs.ById
        return when {
            offered.header is ArrivedHeader.Unopened && answer == EntryAnswer.Take -> refuse(header.id, kind)
            answer == EntryAnswer.Take -> take(header, heldAs, kind, offered)
            else -> ObjectTaken(header.id, kind, answer.toIntake(), waitsFor = waitsFor(header, answer))
        }
    }

    private fun refuse(
        id: Id,
        kind: ObjectKind,
    ) = ObjectTaken(id, kind, IntakeAnswer.Refuse)

    private fun take(
        header: EntryHeader,
        heldAs: HeldAs,
        kind: ObjectKind,
        offered: ArrivedObject,
    ): ObjectTaken {
        val withPayload = offered.withPayload && heldAs == HeldAs.Entry && header.change.set.isNotEmpty()
        val parts = listOfNotNull(
            IntakeObject.Header(header.id),
            IntakeObject.Payload(header.id).takeIf { withPayload },
        )
        // The header and its payload are kept together, against its verified writer, or else, for
        // one that came with an entry, against that entry's.
        if (!keeps(parts, attributionOf(current))) {
            return ObjectTaken(header.id, kind, IntakeAnswer.Deferred)
        }
        taken[header.id] = header
        if (heldAs == HeldAs.Entry) entries.took(header)
        if (withPayload) payloads += header.id
        return ObjectTaken(header.id, kind, IntakeAnswer.Take, heldAs = heldAs, payload = withPayload)
    }

    /** A header the device holds: its payload, if one came (`takeEntry`'s rule for a held header). */
    private fun heldHeader(
        offered: EntryHeader,
        kind: ObjectKind,
        withPayload: Boolean,
    ): ObjectTaken = payloadOf(checkNotNull(held(offered.id)), kind, withPayload)

    private fun payload(id: Id): ObjectTaken {
        val header = held(id)
        return when {
            // Its header unknown, its writer cannot be told: it waits by the ordinary rules.
            header == null ->
                ObjectTaken(id, ObjectKind.Payload, IntakeAnswer.Wait, waitsFor = setOf(WaitsFor.Header(id)))

            statements.isNotOwn(header, giver) ->
                ObjectTaken(id, ObjectKind.Payload, IntakeAnswer.NotOwn)

            !state.isActive(holdings.device) -> ObjectTaken(id, ObjectKind.Payload, IntakeAnswer.Stopped)

            else -> payloadOf(header, ObjectKind.Payload, withPayload = true)
        }
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount") // Each answer of the rules for a payload, and the intake's.
    private fun payloadOf(
        header: EntryHeader,
        kind: ObjectKind,
        withPayload: Boolean,
    ): ObjectTaken {
        val id = header.id
        val now = payloadState(id)
        val item = ItemKey(holdings.collectionOf(header), header.change.item)
        if (withPayload && now == PayloadState.Erased && taken.isNotEmpty()) {
            // Its writer's removal put off: it does not wait on the device either (rule 9).
            if (shut(listOf(IntakeObject.Payload(id)), writerOf(header))) {
                return ObjectTaken(id, kind, IntakeAnswer.Deferred)
            }
            // A header was taken in this call, which can change any item's winner through a chain
            // that became whole: whether the entry wins again is the next pass's.
            return ObjectTaken(id, kind, IntakeAnswer.Wait, waitsFor = setOf(WaitsFor.Pass))
        }
        val wanted = withPayload && header.change.set.isNotEmpty() && now != PayloadState.Held &&
            (now != PayloadState.Erased || winsAgain(header, item)) && holdings.statement(header.device) is DeviceAdd
        return when {
            !wanted -> ObjectTaken(id, kind, IntakeAnswer.Have)

            !mayRead(holdings.collectionOf(header), holdings, state, keys) ->
                ObjectTaken(id, kind, IntakeAnswer.Stopped)

            now == PayloadState.Erased -> {
                if (shut(listOf(IntakeObject.Payload(id)), writerOf(header))) {
                    return ObjectTaken(id, kind, IntakeAnswer.Deferred)
                }
                payloads += id
                ObjectTaken(id, kind, IntakeAnswer.Refetch, payload = true)
            }

            putsOffPayload(header) -> ObjectTaken(id, kind, IntakeAnswer.Deferred)

            else -> {
                payloads += id
                ObjectTaken(id, kind, IntakeAnswer.Payload, payload = true)
            }
        }
    }

    /** The payload of [header], held, would be taken: the intake puts it off, against the header's writer. */
    private fun putsOffPayload(header: EntryHeader): Boolean {
        val parts = listOf(IntakeObject.Payload(header.id))
        val writer = writerOf(header)
        return shut(parts, writer) || !keeps(parts, Attribution(signer = writer))
    }

    /** An erased payload is taken again only if its entry wins a field it sets or is also there. */
    private fun winsAgain(
        header: EntryHeader,
        item: ItemKey,
    ): Boolean {
        val fields = resolveFields(questions, item)
        return header.change.set.any { path ->
            val field = fields[path]
            field != null && (field.winner == header.id || header.id in field.alsoThere)
        }
    }

    private fun payloadState(id: Id): PayloadState = when (id) {
        in payloads -> PayloadState.Held
        else -> questions.payload(id)
    }

    // ------------------------------------------------------------------------ lookups

    fun held(id: Id): EntryHeader? = taken[id] ?: heldFact(id)?.header

    private fun heldFact(id: Id): HeldHeader? =
        if (id in read) read[id] else questions.header(id).also { read[id] = it }

    /** The header [id], held, counts: by its kept facts, or, for one taken here, as a pass would judge it. */
    private fun counts(id: Id): Boolean {
        val header = taken[id] ?: return heldFact(id)?.facts?.verdict == EntryVerdict.Counts
        return rules.isReadable(header) && rules.verdict(header, isWhole(header), rules.insides(::readable)) ==
            EntryVerdict.Counts
    }

    private fun readable(id: Id): EntryHeader? {
        val header = taken[id] ?: return heldFact(id)?.takeIf { it.facts?.readable == true }?.header
        return header.takeIf(rules::isReadable)
    }

    /** Rule 3 for a header taken here, one step from the entry before it (`pass`'s way). */
    private fun isWhole(header: EntryHeader): Boolean = wholeTaken.getOrPut(header.id) {
        val previous = header.prev?.let(::readable)
        val previousIsWhole = previous != null &&
            (taken[previous.id]?.let(::isWhole) ?: (heldFact(previous.id)?.facts?.whole == true))
        isWholeAfter(header, previous, previousIsWhole, rules::isValid)
    }

    private fun waitsFor(
        header: EntryHeader,
        answer: EntryAnswer,
    ): Set<WaitsFor> = when (answer) {
        EntryAnswer.NoKey -> setOf(WaitsFor.Statement)

        EntryAnswer.Outside -> setOf(WaitsFor.Chain(header.chain), WaitsFor.Statement)

        EntryAnswer.Wait ->
            setOfNotNull(WaitsFor.Statement, WaitsFor.Chain(header.chain), header.prev?.let(WaitsFor::Header))

        EntryAnswer.Take, EntryAnswer.Have, EntryAnswer.Payload, EntryAnswer.Refetch,
        EntryAnswer.Refuse, EntryAnswer.Stopped,
        -> emptySet()
    }

    private fun typed(arrived: ArrivedHeader): EntryHeader = when (arrived) {
        is ArrivedHeader.Opened -> arrived.header

        is ArrivedHeader.Unopened -> EntryHeader(
            id = arrived.id,
            device = arrived.device,
            auth = arrived.auth,
            prev = arrived.prev,
            key = arrived.key,
            signed = arrived.signed,
            change = Change(arrived.id, 0uL, emptySet<FieldPath>(), emptySet(), emptySet()),
        )
    }
}

private fun EntryAnswer.toIntake(): IntakeAnswer = when (this) {
    EntryAnswer.Take -> IntakeAnswer.Take
    EntryAnswer.Have -> IntakeAnswer.Have
    EntryAnswer.Payload -> IntakeAnswer.Payload
    EntryAnswer.Refetch -> IntakeAnswer.Refetch
    EntryAnswer.Wait -> IntakeAnswer.Wait
    EntryAnswer.Refuse -> IntakeAnswer.Refuse
    EntryAnswer.Outside -> IntakeAnswer.Outside
    EntryAnswer.NoKey -> IntakeAnswer.NoKey
    EntryAnswer.Stopped -> IntakeAnswer.Stopped
}
