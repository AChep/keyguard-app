package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.StatementRow
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Generated histories of one account: several signers, several devices that each sign on their
 * own tips, partial delivery in any order, a `personRemove` that makes a person's later
 * statements void where it is held, a restored device, a clone, and `prev` cut short. For every
 * ordered pair of devices a session hands every statement the peer lacks, and of each signer
 * whose row was proven ([GiverState.provenHeld]) exactly those it lacks.
 */
class StatementDeltaHistoriesTest {
    @Test
    fun `a session hands every statement the peer lacks and no more where the rows prove it`() {
        var exact = 0
        var whole = 0
        for (seed in 0 until HISTORIES) {
            val history = History(Random(seed))
            repeat(STEPS) { history.step() }
            history.check(seed) { proven -> if (proven) exact++ else whole++ }
        }
        println("Measured: $exact ordered pairs with every differing row proven, $whole with a row declined")
        // Both kinds of comparison happen: with every differing row proven, and with one declined.
        assertTrue(exact > 0 && whole > 0, "$exact pairs proven, $whole with a row declined.")
    }

    private companion object {
        const val HISTORIES = 40
        const val STEPS = 60
    }
}

/** What each device of one generated account counts and found void, step by step. */
private class History(private val random: Random) {
    private val account = TestAccount(AccountType.Shareable)
    private val guests = List(GUESTS) { account.personAdd() }
    private val devices = List(DEVICES) { account.deviceAdd(account.host) }
    private val signers = listOf(account.host) + guests.map { it.id }

    /** Per device, what it counts beside the `genesis`. */
    private val counted = devices.associate { device ->
        device.id to (guests + devices).associateByTo(LinkedHashMap<Id, Statement>()) { it.id }
    }
    private val void = devices.associate { it.id to HashSet<Id>() }
    private val past = devices.associate { it.id to ArrayList<Pair<Map<Id, Statement>, Set<Id>>>() }

    /** The `personRemove` of each person removed, signed once. */
    private val removals = HashMap<Id, PersonRemove>()

    fun step() {
        val device = devices.random(random).id
        past.getValue(device) += HashMap(counted.getValue(device)) to HashSet(void.getValue(device))
        when (random.nextInt(PERCENT)) {
            in 0 until SIGN -> sign(device, signers.random(random))

            in SIGN until DELIVER -> deliver(devices.random(random).id, device)

            in DELIVER until RESTORE -> past.getValue(device).random(random).let { set(device, it.first, it.second) }

            in RESTORE until CLONE -> devices.random(random).id.let { other ->
                set(device, counted.getValue(other), void.getValue(other))
            }

            in CLONE until REMOVE_PERSON -> removePerson(device)

            else -> removeDevice(device)
        }
    }

    private fun set(
        device: Id,
        held: Map<Id, Statement>,
        found: Set<Id>,
    ) {
        val into = counted.getValue(device)
        val copy = HashMap(held)
        into.clear()
        into.putAll(copy)
        void.getValue(device).apply {
            val was = HashSet(found)
            clear()
            addAll(was)
        }
    }

    /** The tips [device] counts of [signer]; one is left out now and then: `prev` cut short. */
    private fun tips(
        device: Id,
        signer: Id,
    ): Set<Id> {
        val mine = counted.getValue(device).values.filter { it.by == signer }
        val named = mine.flatMapTo(HashSet()) { it.base.prev }
        val tips = mine.map { it.id }.filter { it !in named }
        return (if (random.nextInt(CUT_ONE_IN) == 0) tips.drop(1) else tips).toSet()
    }

    private fun sign(
        device: Id,
        signer: Id,
    ) {
        // A device that holds a person's removal signs nothing more of theirs.
        if (removals[signer]?.id in counted.getValue(device)) return
        val add = account.deviceAdd(signer)
        take(device, add.copy(base = add.base.copy(prev = tips(device, signer))))
    }

    private fun removeDevice(device: Id) {
        val held = counted.getValue(device).values.filterIsInstance<DeviceAdd>().filter { it.by != account.host }
        if (held.isEmpty()) return sign(device, account.host)
        val target = held.random(random)
        val signer = checkNotNull(target.by)
        if (removals[signer]?.id in counted.getValue(device)) return
        val removal = account.deviceRemove(target, lost = false)
        take(device, removal.copy(base = removal.base.copy(prev = tips(device, signer))))
    }

    private fun removePerson(device: Id) {
        val person = guests.map { it.id }.filter { it !in removals }.randomOrNull(random) ?: return
        val last = counted.getValue(device).values
            .filter { it is DeviceAdd && it.by == person }
            .mapTo(HashSet()) { it.id }
        val removal = account.personRemove(person, last)
        val signed = removal.copy(base = removal.base.copy(prev = tips(device, account.host)))
        removals[person] = signed
        take(device, signed)
    }

    /** [from] hands [to] about half of what [to] lacks, in any order. */
    private fun deliver(
        from: Id,
        to: Id,
    ) {
        counted.getValue(from).values
            .filter { it.id !in counted.getValue(to) && it.id !in void.getValue(to) }
            .shuffled(random)
            .filter { random.nextBoolean() }
            .forEach { take(to, it) }
    }

    /** [device] takes [statement]: a person's statement outside its removal's `last` is void there. */
    private fun take(
        device: Id,
        statement: Statement,
    ) {
        val held = counted.getValue(device)
        val found = void.getValue(device)
        val removal = removals[statement.by]?.takeIf { it.id in held }
        when {
            removal != null && statement.id !in removal.last -> found += statement.id

            statement is PersonRemove -> {
                held[statement.id] = statement
                val gone = held.values.filter { it.by == statement.person && it.id !in statement.last }.map { it.id }
                gone.forEach { held.remove(it) }
                found += gone
            }

            else -> held[statement.id] = statement
        }
    }

    private fun questions(device: DeviceAdd) = MemoryGiveQuestions.of(
        account.holdings(account.host, device, counted.getValue(device.id).values.toList(), emptyList())
            .copy(foundVoid = void.getValue(device.id).toSet()),
    )

    /**
     * Every ordered pair: what a session hands holds what the peer lacks, held by the giver, each
     * once; and of each signer whose row is proven, the proof being the peer's set, exactly that.
     * [counted] learns, of each pair whose rows differ, whether every differing row was proven.
     */
    fun check(
        seed: Int,
        counted: (Boolean) -> Unit,
    ) {
        val questions = devices.associate { it.id to questions(it) }
        for (giver in devices) {
            for (peer in devices) {
                if (giver != peer) checkPair("seed $seed", questions, giver, peer, counted)
            }
        }
    }

    /** [check] of what [giver] hands [peer], each answered by its [questions]. */
    private fun checkPair(
        seed: String,
        questions: Map<Id, GiveQuestions>,
        giver: DeviceAdd,
        peer: DeviceAdd,
        counted: (Boolean) -> Unit,
    ) {
        val where = "$seed, ${devices.indexOf(giver)} to ${devices.indexOf(peer)}"
        val mine = questions.getValue(giver.id)
        val theirs = questions.getValue(peer.id)
        val held = theirs.statements().statements
        val ends = endsToward(theirs, giver.id)
        val handed = handOver(mine, peer.id, ends).statements
        val lacked = mine.statements().statements.keys - held.keys
        assertEquals(handed.size, handed.toSet().size, "$where: a statement twice")
        assertTrue(handed.toSet().containsAll(lacked), "$where: ${lacked - handed.toSet()} not handed")
        assertTrue(mine.statements().statements.keys.containsAll(handed), "$where: one not held")
        val bySigner = mine.statements().statements
        val exact = exactSigners(mine.giverState(), ends.statements, held, where)
        exact.forEach { signer ->
            val of = { ids: Collection<Id> -> ids.filterTo(HashSet()) { bySigner.getValue(it).by == signer } }
            assertEquals(of(lacked), of(handed), "$where: not what the peer lacks of $signer")
        }
        val rows = mine.giverState().statementRows
        val differ = (rows.keys + ends.statements.keys).filter { rows[it] != ends.statements[it] }
        if (differ.isNotEmpty()) counted(exact.containsAll(differ))
    }

    /**
     * The signers whose statements a session hands exactly as the peer lacks them: their rows of
     * [rows] and of the giver's are equal, or the peer's is proven, or one side has none (then the
     * whole list is what it lacks). A proof is the peer's set.
     */
    private fun exactSigners(
        giver: GiverState,
        rows: Map<Id, StatementRow>,
        theirs: Map<Id, Statement>,
        where: String,
    ): Set<Id> {
        val mine = giver.statementRows
        return (mine.keys + rows.keys).filterTo(HashSet()) { signer ->
            val row = rows[signer]
            val proof = row?.takeIf { signer in mine && mine[signer] != it }?.let { giver.provenHeld(signer, it) }
            if (proof != null) {
                val held = theirs.values.filter { it.by == signer }.mapTo(HashSet()) { it.id }
                assertEquals(held, proof, "$where: a proof of $signer that is not the peer's set")
            }
            mine[signer] == row || proof != null || row == null || signer !in mine
        }
    }

    private companion object {
        const val GUESTS = 2
        const val DEVICES = 4
        const val CUT_ONE_IN = 6
        const val PERCENT = 100
        const val SIGN = 40
        const val DELIVER = 75
        const val RESTORE = 82
        const val CLONE = 88
        const val REMOVE_PERSON = 92
    }
}
