package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.keep.Loss
import com.artemchep.keyguard.feature.nativeaccount.keep.lossBy
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * Reference for [takeStatements]. Apply one statement at a time with [takeStatement],
 * copying each map and comparing the state before and after each accepted statement.
 */
internal fun takeStatementsReference(
    questions: GiveQuestions,
    statements: List<Statement>,
    share: IntakeShare = IntakeShare.Unlimited,
): StatementsTaken {
    val before = questions.statements()
    val counts = before.account.type.countsIntake
    var held = before.asHoldings
    val answers = LinkedHashMap<Id, StatementAnswer>()
    val deferred = mutableListOf<Statement>()
    val losses = ReferenceLosses()
    var pending = statements.distinctBy { it.id }
    var progress = true
    while (progress) {
        progress = false
        val next = mutableListOf<Statement>()
        for (statement in pending) {
            val taken = takeStatement(withHeadersBeside(questions, held, statement), statement)
            if (counts && !allowIntake(share, statement, taken.answer, recorded = statement.id in before.foundVoid)) {
                deferred += statement
                answers -= statement.id
                continue
            }
            val now = taken.holdings.copy(headers = emptyMap())
            losses.taken(held, statement, taken.answer, now)
            held = now
            answers[statement.id] = taken.answer
            if (taken.answer == StatementAnswer.Wait) next += statement
            if (taken.answer == StatementAnswer.Take || taken.answer == StatementAnswer.Keep) progress = true
        }
        pending = next
    }
    // What still waits is made to wait on the device: kept, its signer not established yet.
    val waiting = pending.filter { statement ->
        val kept = !counts || allowIntake(share, statement, StatementAnswer.Wait, recorded = false, atEnd = true)
        if (!kept) {
            deferred += statement
            answers -= statement.id
        }
        kept
    }
    val after = StatementsHeld.of(held)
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

/** TEST ONLY: the losses of [takeStatementsReference], with a state before and after each statement taken. */
private class ReferenceLosses {
    val found = mutableListOf<Loss>()

    private var state: AccountState? = null

    fun taken(
        before: Holdings,
        statement: Statement,
        answer: StatementAnswer,
        after: Holdings,
    ) {
        state = when {
            answer == StatementAnswer.Take -> {
                val taken = StatementsHeld.of(after)
                val beforeState = state ?: AccountState.of(before)
                lossBy(before, beforeState, statement.id, taken)?.let(found::add)
                taken.state
            }

            after.statements === before.statements && after.keptBeside === before.keptBeside -> state

            else -> null
        }
    }
}

/** TEST ONLY: the intake's decision of [takeStatementsReference]. */
@Suppress("CyclomaticComplexMethod") // One branch for each answer of the rules.
private fun allowIntake(
    share: IntakeShare,
    statement: Statement,
    answer: StatementAnswer,
    recorded: Boolean,
    atEnd: Boolean = false,
): Boolean {
    val obj = listOf(IntakeObject.Statement(statement.id))
    val signer = statement.by.takeIf { answer != StatementAnswer.Refuse && answer != StatementAnswer.Wait }
    val removal = statement.removal()
    return when (answer) {
        StatementAnswer.Wait -> !atEnd || share.keepWaitingStatement(statement.id)

        StatementAnswer.Have -> true.also { share.held(obj) }

        StatementAnswer.Refuse -> true.also { share.notKept(obj, signer) }

        StatementAnswer.Void -> true.also {
            when {
                statement is DeviceAdd -> share.voidDeviceAdd(statement.id, statement.by, held = recorded)
                recorded -> share.held(obj)
                else -> share.notKept(obj, signer)
            }
        }

        StatementAnswer.Take -> share.keep(obj, Attribution(signer, removalOfHost = removal == true))
            .also { if (!it && removal != null) share.putOff(statement.by) }

        StatementAnswer.Keep -> {
            share.voidDeviceAdd(statement.id, statement.by, held = recorded)
            share.keep(obj, Attribution(signer))
        }
    }
}
