package com.artemchep.keyguard.provider.nativeaccount.history

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.StatementsTaken
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.give.withHeadersBeside
import com.artemchep.keyguard.feature.nativeaccount.keep.Loss
import com.artemchep.keyguard.feature.nativeaccount.keep.lossBy
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Compare batch intake with [takeOneByOne] on host, guest and stopped devices.
 * Use real store queries and compare every result field, including lost access.
 * Cover initial installation, partial delivery and shuffled statements. When lowering
 * access, apply the new `grant` before its `revoke` and verify the same final holdings.
 */
class NativeTakeStatementsHistoryTest {
    @Test
    fun `a generated history is taken as one by one on the host's and the guest's devices and on devices it stops`() {
        val dir = createTempDirectory("native-take-history").toFile()
        val work = createTempDirectory("native-take-history-work").toFile()
        try {
            val manifest = NativeHistoryFixtures.build(dir, TARGET, MIX, log = {})
            val fixture = NativeHistoryFixture(dir, manifest)
            val seen = mutableMapOf<String, Int>()
            // One device at a time, each closed before the next opens.
            val compared = fixture.openHost(work).closing { compare(it, seen) } +
                fixture.openGuest(work).closing { compare(it, seen) }
            println("$compared deliveries compared, seen $seen")
            assertTrue(compared >= DELIVERIES * 2, "$compared deliveries compared")
            assertTrue((seen["losses"] ?: 0) > 0, "Some delivery stops a device reading: $seen")
        } finally {
            work.deleteRecursively()
            dir.deleteRecursively()
        }
    }

    /**
     * Compares each delivery of what [device] holds, to it and to other devices of the history
     * with the store's questions: a device the history removes, and a device of a person whose
     * grant it revokes, each of which stops reading. The number compared.
     */
    private fun compare(
        device: SyncDevice,
        seen: MutableMap<String, Int>,
    ): Int = device.locked {
        val store = device.store()
        val held = store.statements()
        val all = held.statements.values.toList()
        val adds = all.filterIsInstance<DeviceAdd>()
        val removed = all.filterIsInstance<DeviceRemove>().map { it.device }.toSet()
        val revoked = all.filterIsInstance<Revoke>()
            .mapNotNull { (held.statements[it.grant] as? Grant)?.person }
            .toSet()
        val others = adds.filter { it.id in removed }.take(OTHERS) + adds.filter { it.by in revoked }.take(OTHERS)
        val devices = listOf(held.person to held.device) + others.map { it.by to it.id }
        var compared = 0
        for ((person, own) in devices) {
            val nothing = StatementsHeld(held.account, person, own, emptyMap(), emptyMap(), emptySet())
            for (seed in 0 until SEEDS) {
                val random = Random(seed)
                val cut = random.nextInt(all.size + 1)
                val shuffled = all.shuffled(random)
                val prefix = takeOneByOne(store.holding(nothing), shuffled.take(cut)).statements
                val rest = shuffled.drop(cut).filter { random.nextInt(DROP) != 0 } + shuffled.take(cut).take(2)
                val deliveries = listOf(
                    Delivery("an install", nothing, all.filter { it.id != own } + all.filter { it.id == own }),
                    Delivery("shuffled", nothing, shuffled),
                    Delivery("in part, $cut held", prefix, rest.shuffled(random)),
                )
                for (delivery in deliveries) {
                    val questions = store.holding(delivery.held)
                    val expected = takeOneByOne(questions, grantsFirst(delivery.held, delivery.offered))
                    val difference = difference(expected, takeStatements(questions, delivery.offered))
                    if (difference != null) fail("$device as $own, seed $seed, ${delivery.name}: $difference")
                    val asItCame = takeOneByOne(questions, delivery.offered)
                    assertEquals(asItCame.statements.statements, expected.statements.statements, delivery.name)
                    seen["moved"] = (seen["moved"] ?: 0) +
                        if (asItCame.answers.keys.toList() == expected.answers.keys.toList()) 0 else 1
                    expected.answers.values.forEach { seen[it.name] = (seen[it.name] ?: 0) + 1 }
                    seen["losses"] = (seen["losses"] ?: 0) + expected.losses.size
                    compared++
                }
            }
        }
        println("$device: ${all.size} statements held, ${devices.size} devices, $compared deliveries compared")
        compared
    }

    private class Delivery(
        val name: String,
        val held: StatementsHeld,
        val offered: List<Statement>,
    )

    /** [block] with this device; then, whatever it did, its driver closed and its blob directory removed. */
    private fun <T> SyncDevice.closing(block: (SyncDevice) -> T): T = try {
        block(this)
    } finally {
        driver.close()
        blobRoot.toFile().deleteRecursively()
    }

    /** The store's questions, but the statements: those of [held]. */
    private fun GiveQuestions.holding(held: StatementsHeld): GiveQuestions = object : GiveQuestions by this {
        override fun statements(): StatementsHeld = held
    }

    /**
     * TEST ONLY: [offered] with each `grant` to the person of [held] right before the first
     * `revoke` of another grant of theirs on that collection, held or come before it, that the
     * same signer signed after it: found `revoke` by `revoke`.
     */
    private fun grantsFirst(
        held: StatementsHeld,
        offered: List<Statement>,
    ): List<Statement> {
        val order = offered.distinctBy { it.id }.toMutableList()
        var at = 0
        while (at < order.size) {
            val statement = order[at]
            val revoked = (statement as? Revoke)?.let { revoke ->
                held.statements[revoke.grant] ?: order.take(at).find { it.id == revoke.grant }
            } as? Grant
            if (revoked != null && revoked.person == held.person) {
                val first = order.drop(at + 1).filterIsInstance<Grant>()
                    .filter { it.person == revoked.person && it.collection == revoked.collection }
                    .filter { it.by == statement.by && it.base.n < statement.base.n }
                    .sortedBy { it.base.n }
                order.removeAll(first)
                order.addAll(at, first)
                at += first.size
            }
            at++
        }
        return order
    }

    /**
     * Reference for unlimited intake. Apply each statement with `takeStatement` and
     * compute the resulting loss with `lossBy` using the states before and after it.
     */
    private fun takeOneByOne(
        questions: GiveQuestions,
        statements: List<Statement>,
    ): StatementsTaken {
        val before = questions.statements()
        var held = Holdings(
            account = before.account,
            person = before.person,
            device = before.device,
            statements = before.statements,
            keptBeside = before.keptBeside,
            headers = emptyMap(),
            payloads = emptySet(),
            erased = emptySet(),
            foundVoid = before.foundVoid,
        )
        val answers = LinkedHashMap<Id, StatementAnswer>()
        val losses = mutableListOf<Loss>()
        var pending = statements.distinctBy { it.id }
        var progress = true
        while (progress) {
            progress = false
            val next = mutableListOf<Statement>()
            for (statement in pending) {
                val taken = takeStatement(withHeadersBeside(questions, held, statement), statement)
                val now = taken.holdings.copy(headers = emptyMap())
                if (taken.answer == StatementAnswer.Take) {
                    lossBy(StatementsHeld.of(held), statement, StatementsHeld.of(now))?.let(losses::add)
                }
                held = now
                answers[statement.id] = taken.answer
                if (taken.answer == StatementAnswer.Wait) next += statement
                if (taken.answer == StatementAnswer.Take || taken.answer == StatementAnswer.Keep) progress = true
            }
            pending = next
        }
        val after = StatementsHeld.of(held)
        return StatementsTaken(
            answers = answers,
            statements = after,
            taken = after.statements.values.filter { it.id !in before.statements },
            dropped = before.statements.keys - after.statements.keys,
            keptBeside = after.keptBeside.values.filter { it.id !in before.keptBeside },
            foundVoid = after.foundVoid - before.foundVoid,
            waiting = pending,
            losses = losses,
        )
    }

    /** The first field in which [actual] differs from [expected], the order of each included; or null. */
    private fun difference(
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
    )

    private fun StatementsHeld.parts(): List<Any?> = listOf(
        account,
        person,
        device,
        statements.entries.map { it.key to it.value },
        keptBeside.entries.map { it.key to it.value },
        foundVoid.toList(),
    )

    private companion object {
        const val TARGET = 2L * 1_048_576
        const val SEEDS = 4
        const val DELIVERIES = SEEDS * 3
        const val DROP = 4
        const val OTHERS = 3

        /** Few people and collections, so that every kind comes within 2 MiB (`NativeHistoryGeneratorTest`). */
        val MIX = NativeHistoryMix(
            people = 8,
            devicesPerPerson = 4,
            collections = 10,
            grantsPerPerson = 2..6,
            guestDevices = 3,
            guestGrants = 4,
            keptPeople = 4,
            removalLimit = 14_000,
        )
    }
}
