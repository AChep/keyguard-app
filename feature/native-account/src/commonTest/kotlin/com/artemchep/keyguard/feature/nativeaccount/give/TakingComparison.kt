package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * TEST ONLY: the first difference between what [takeStatements] and [takeStatementsReference] give
 * for [statements], each with a share of its own from [share]; null where there is none. Every
 * field of [StatementsTaken] is compared, the order of each list, map and set included, the
 * losses with what each holds; and, where the shares record what they were asked
 * ([RecordingShare]), the questions asked of them, in order.
 */
internal fun takingDifference(
    questions: GiveQuestions,
    statements: List<Statement>,
    share: () -> IntakeShare = { IntakeShare.Unlimited },
): String? {
    val beforeShare = share()
    val nowShare = share()
    val expected = takeStatementsReference(questions, statements, beforeShare)
    val actual = takeStatements(questions, statements, nowShare)
    return takingDifference(expected, actual)
        ?: (beforeShare as? RecordingShare)?.calls?.let { calls ->
            val now = (nowShare as RecordingShare).calls
            if (calls == now) null else "the intake was asked $now, before $calls"
        }
}

/** TEST ONLY: the first field in which [actual] differs from [expected], or null. */
internal fun takingDifference(
    expected: StatementsTaken,
    actual: StatementsTaken,
): String? {
    val before = expected.parts()
    val now = actual.parts()
    return before.keys.firstOrNull { before[it] != now[it] }?.let { "$it: ${now[it]}, before ${before[it]}" }
}

private fun StatementsTaken.parts(): Map<String, Any?> = linkedMapOf(
    "answers" to answers.entries.map { it.key to it.value },
    "statements" to statements.parts(),
    "taken" to taken,
    "dropped" to dropped.toList(),
    "keptBeside" to keptBeside,
    "foundVoid" to foundVoid.toList(),
    "waiting" to waiting,
    "deferred" to deferred,
    "losses" to losses.map { listOf(it.statement, it.collections.toList(), it.statements.parts()) },
    "rebuild" to rebuild,
)

/** Every field, each map and set as the list of its entries in order. */
private fun StatementsHeld.parts(): List<Any?> = listOf(
    account,
    person,
    device,
    statements.entries.map { it.key to it.value },
    keptBeside.entries.map { it.key to it.value },
    foundVoid.toList(),
)

/**
 * TEST ONLY: an intake share that writes down every question it is asked, in order, and admits
 * what [admit] says of the n-th question that can be refused (from 0): the same answers to the
 * same questions.
 */
internal class RecordingShare(private val admit: (Int) -> Boolean) : IntakeShare {
    val calls = mutableListOf<String>()

    private var asked = 0

    override fun keep(
        parts: List<IntakeObject>,
        by: Attribution,
    ): Boolean = admit(asked++).also { calls += "keep $parts $by: $it" }

    override fun notKept(
        parts: List<IntakeObject>,
        signer: Id?,
    ) {
        calls += "not kept $parts $signer"
    }

    override fun held(parts: List<IntakeObject>) {
        calls += "held $parts"
    }

    override fun keepWaitingStatement(id: Id): Boolean = admit(asked++).also { calls += "waiting $id: $it" }

    override fun voidDeviceAdd(
        add: Id,
        signer: Id,
        held: Boolean,
    ) {
        calls += "void deviceAdd $add $signer $held"
    }

    override fun keptBeside(add: Id): Boolean = false.also { calls += "kept beside $add" }

    override fun putOff(removalBy: Id) {
        calls += "put off $removalBy"
    }

    override fun shuts(writer: Id): Boolean = false.also { calls += "shuts $writer" }
}
