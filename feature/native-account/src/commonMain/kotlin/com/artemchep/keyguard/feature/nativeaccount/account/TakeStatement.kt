package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.CutScope
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.Taken

/**
 * Offers [statement] to a device. A statement that fails rule 4 is not
 * kept, but for a `deviceAdd` beside a header of its device. Taking a
 * `personRemove` lets go of what it made void, with the same exception.
 */
fun takeStatement(
    holdings: Holdings,
    statement: Statement,
): Taken<StatementAnswer> {
    if (holdings.holdsStatement(statement.id)) return Taken(StatementAnswer.Have, holdings)
    return when (val answer = judgeStatement(statement, holdings)) {
        StatementAnswer.Take -> Taken(answer, take(holdings, statement))
        StatementAnswer.Void -> foundVoid(holdings, statement)
        else -> Taken(answer, holdings)
    }
}

private fun take(
    holdings: Holdings,
    statement: Statement,
): Holdings {
    val taken = holdings.copy(statements = holdings.statements + (statement.id to statement))
    val target = when {
        statement is PersonRemove -> statement.person
        statement is CutPage && statement.scope == CutScope.Person -> statement.target
        else -> return taken
    }
    val lists = RemovalLists(taken.statements.values, taken.host)
    val madeVoid = taken.statements.values
        .filter { it.by == target && lists.voids(it) }
    return madeVoid.fold(taken) { held, void ->
        held.copy(statements = held.statements - void.id).recordVoid(void)
    }
}

private fun foundVoid(
    holdings: Holdings,
    statement: Statement,
): Taken<StatementAnswer> {
    val recorded = holdings.recordVoid(statement)
    val answer = if (statement.id in recorded.keptBeside) StatementAnswer.Keep else StatementAnswer.Void
    return Taken(answer, recorded)
}

/** Records [statement] as found void, and keeps it if it is a `deviceAdd` beside a header of its device. */
private fun Holdings.recordVoid(statement: Statement): Holdings {
    val beside = statement is DeviceAdd && headers.values.any { it.device == statement.id }
    return copy(
        foundVoid = foundVoid + statement.id,
        keptBeside = if (beside) keptBeside + (statement.id to statement) else keptBeside,
    )
}

/**
 * Takes statements one after the other, as [takeStatement] takes each into what a device holds,
 * from [start]: the same answers and the same holdings, in one table it adds to.
 * [takeStatement] makes a new table for each statement it takes, and reads every statement for
 * rule 4, which a list of thousands makes quadratic: a pairing replays one of up to 16,384
 * statements before it can refuse it, and a new device's install takes every statement of the
 * account (`give.takeStatements`).
 *
 * Rule 4 is kept as it goes: for each person removed, the ids that every `personRemove` of
 * them lists in `last`. A statement of theirs is void unless it is a `deviceAdd` among them,
 * which is what [RemovalLists] answers; a new `personRemove` narrows them, and lets go of the
 * statements of that person it holds that it makes void, as [takeStatement] does. A void
 * `deviceAdd` is kept beside a header of its device: [besideOf] answers, of the
 * devices it is given, those the device holds a header of. Pairing holds no header.
 *
 * It reads [start] until it first changes it, and makes its indexes when first needed. Nothing
 * it changes later changes what [holdings] handed out: a part is copied where it changes after it
 * was handed out, and handed out as it is where it did not change. So a call that takes nothing
 * copies nothing, and the holdings around a statement copy only what that statement changes.
 *
 * [visited] counts the statements it was offered and the ids it looked at for rule 4, for an
 * index and for a copy, so that a test bounds the work.
 */
internal class StatementTable(
    start: Holdings,
    private val besideOf: (devices: List<Id>) -> Set<Id> = { emptySet() },
) {
    /** A table of what the device of [person] holds from nothing, with no header. */
    constructor(
        account: Account,
        person: Id,
    ) : this(
        Holdings(
            account = account,
            person = person,
            device = null,
            statements = emptyMap(),
            keptBeside = emptyMap(),
            headers = emptyMap(),
            payloads = emptySet(),
            erased = emptySet(),
            foundVoid = emptySet(),
        ),
    )

    val account: Account = start.account

    val person: Id = start.person

    val device: Id? = start.device

    private val statements = CopyOnWrite(start.statements, ::copyStatements)
    private val keptBeside = CopyOnWrite(start.keptBeside, ::copyStatements)
    private val foundVoid = CopyOnWrite(start.foundVoid) { ids ->
        visited += ids.size
        LinkedHashSet(ids)
    }

    /** The ids of the statements held, by their signer: made when a `personRemove` is first taken. */
    private var heldBy: HashMap<Id, MutableSet<Id>>? = null

    /** Rule 4 over the statements held: made when first asked. */
    private var lists: RemovalLists? = null

    var visited: Long = 0L

    /** The statement [id], if the device keeps it: not one kept beside a header. */
    fun held(id: Id): Statement? = statements.now[id]

    /** Offers [statement], as [takeStatement] does. */
    fun take(statement: Statement): StatementAnswer = judge(statement).also { hold(statement, it) }

    /** The answer to [statement] by what the table holds now, as [takeStatement] gives it. Nothing changes. */
    fun judge(statement: Statement): StatementAnswer {
        visited += 1
        val held = statements.now
        if (statement.id in held || statement.id in keptBeside.now) return StatementAnswer.Have
        val answer = judgeStatement(statement, account, held) { lists().voids(it) }
        val beside = answer == StatementAnswer.Void && statement is DeviceAdd &&
            statement.id in besideOf(listOf(statement.id))
        return if (beside) StatementAnswer.Keep else answer
    }

    /**
     * Holds what [answer], which [judge] gave [statement] just now, makes of it. `true` where the
     * statements it keeps or keeps beside a header changed, and so may the account's state.
     */
    fun hold(
        statement: Statement,
        answer: StatementAnswer,
    ): Boolean {
        when (answer) {
            StatementAnswer.Take -> keep(statement)
            StatementAnswer.Void -> foundVoid.change() += statement.id
            StatementAnswer.Keep -> recordVoid(statement, beside = true)
            StatementAnswer.Have, StatementAnswer.Refuse, StatementAnswer.Wait -> return false
        }
        return answer != StatementAnswer.Void
    }

    /** What the device holds now, with no header, which nothing the table does later changes. */
    fun holdings(): Holdings = Holdings(
        account = account,
        person = person,
        device = device,
        statements = statements.handOut(),
        keptBeside = keptBeside.handOut(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = foundVoid.handOut(),
    )

    private fun keep(statement: Statement) {
        statements.change()[statement.id] = statement
        heldBy?.getOrPut(statement.by) { LinkedHashSet() }?.add(statement.id)
        when {
            statement is PersonRemove -> {
                if (statement.pages != null) lists = null
                letGoOf(statement)
            }

            statement is CutPage && statement.scope == CutScope.Person -> {
                // A page can finish an earlier removal. Replay rule 4 before discarding any device.
                lists = null
                val removal = statements.now.values.filterIsInstance<PersonRemove>()
                    .firstOrNull { it.person == statement.target && it.pages != null }
                if (removal != null) letGoOf(removal)
            }
        }
    }

    /** Narrows rule 4 by [removal], and lets go of the statements of its person it makes void. */
    private fun letGoOf(removal: PersonRemove) {
        lists?.let { visited += it.add(removal) }
        val lists = lists()
        // What this removal makes void: the person's statements it does not keep, in the order held.
        val byPerson = heldBy()[removal.person] ?: return
        visited += byPerson.size
        val void = byPerson.filter { lists.voids(statements.now.getValue(it)) }
        // Of the void `deviceAdd` statements, those a header of its device keeps beside it.
        val adds = void.filter { statements.now[it] is DeviceAdd }
        val beside = if (adds.isEmpty()) emptySet() else besideOf(adds)
        var removals = false
        void.forEach { id ->
            val made = statements.change().remove(id)
            byPerson -= id
            if (made is PersonRemove) removals = true
            if (made != null) recordVoid(made, beside = made is DeviceAdd && id in beside)
        }
        // Only in holdings made by hand, as the rules take no guest's `personRemove`: rule 4 is
        // read again without the removals let go of.
        if (removals) this.lists = null
    }

    private fun recordVoid(
        statement: Statement,
        beside: Boolean,
    ) {
        foundVoid.change() += statement.id
        if (beside) keptBeside.change()[statement.id] = statement
    }

    private fun lists(): RemovalLists = lists ?: RemovalLists(statements.now.values, account.host).also {
        visited += statements.now.size
        lists = it
    }

    private fun heldBy(): HashMap<Id, MutableSet<Id>> = heldBy ?: HashMap<Id, MutableSet<Id>>().also { index ->
        statements.now.values.forEach { index.getOrPut(it.by) { LinkedHashSet() } += it.id }
        visited += statements.now.size
        heldBy = index
    }

    private fun copyStatements(source: Map<Id, Statement>): MutableMap<Id, Statement> {
        visited += source.size
        return LinkedHashMap(source)
    }

    /**
     * [start] until the first change, then a copy of it, in the same order, that changes in place
     * until it is handed out ([handOut]); the next change copies it again.
     */
    private class CopyOnWrite<T : Any, M : T>(
        start: T,
        private val copy: (T) -> M,
    ) {
        var now: T = start
            private set

        /** [now], where it is a copy the table made and has not handed out. */
        private var own: M? = null

        fun change(): M = own ?: copy(now).also {
            own = it
            now = it
        }

        /** [now], which the table does not change again. */
        fun handOut(): T {
            own = null
            return now
        }
    }
}
