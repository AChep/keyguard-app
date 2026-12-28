package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.pass.TestCollection
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * [takeStatements] takes statements in one table it adds to, and works out the account's state
 * only for a statement that may stop the device reading a collection. Compare it against
 * [takeStatementsReference] in every field, the losses and the intake's questions
 * included, over random histories delivered whole, shuffled, in part and in turn, and from
 * holdings made by hand that no rule would take; its work grows with the statements, not with
 * their square, and copies nothing that did not change; and it asks for a header only of a
 * device whose `deviceAdd` it finds void.
 */
class TakeStatementsTableTest {
    @Test
    fun `batch and sequential intake agree for whole shuffled partial and interleaved histories`() {
        val seen = Seen()
        for (seed in 0 until HISTORIES) {
            for (type in listOf(AccountType.Shareable, AccountType.Private)) {
                val history = RandomHistory(Random(seed * 2 + type.ordinal), type)
                compare(history, "$type history $seed", seed, seen)
            }
        }
        // What the histories reached, so that the comparison is of something.
        println("Seen: answers ${seen.answers}, losses by ${seen.lossKinds}, ${seen.counts}")
        assertEquals(StatementAnswer.entries.toSet(), seen.answers, "answers")
        assertEquals(LOSS_KINDS, seen.lossKinds, "the kinds that stopped the device reading")
        assertTrue(seen.counts.values.all { it > 0 }, "${seen.counts}")
    }

    @Test
    fun `an install looks at each statement a bounded number of times`() {
        val big = BigHistory(guestCount = 200, collectionCount = 400, grantsEach = 10, revokes = 500)
        val statements = big.statements + big.device
        var visited = 0L
        val taken = takeStatements(big.questions(null), statements, IntakeShare.Unlimited) { visited = it }
        assertTrue(big.device.id in taken.statements.statements)
        println("An install: visited $visited for ${statements.size} statements")
        assertTrue(visited <= 4L * statements.size, "visited $visited for ${statements.size} statements")
    }

    @Test
    fun `an arrival looks at the whole only for a statement that may stop the device`() {
        val big = BigHistory(guestCount = 200, collectionCount = 400, grantsEach = 10, revokes = 500)
        val held = takeStatements(big.questions(null), big.statements + big.device).statements
        // 2,000 statements that add, and a revoke of each of the device's grants on a collection of its own.
        val account = big.account
        val adds = (0 until ADDED).map { index ->
            when (index % 4) {
                0 -> account.create().create

                1 -> account.deviceAdd(big.guests[index % big.guests.size])

                2 -> {
                    val collection = big.collections[index % big.collections.size]
                    account.grant(collection, big.guests[1 + index % 7], GrantLevel.View)
                }

                else -> Rekey(account.base(account.id()), KeysPart.Empty)
            }
        }
        val own = big.ownGrants.take(STOPS)
        val statements = adds + own.map { account.revoke(it, emptyMap()) }
        var visited = 0L
        val taken = takeStatements(big.questions(held), statements, IntakeShare.Unlimited) { visited = it }
        assertEquals(STOPS, taken.losses.size, "each revoke stops the device reading its collection")
        val n = held.statements.size + statements.size
        val bound = 4L * n + STOPS * 6L * n
        println("An arrival: visited $visited, bound $bound, ${held.statements.size} held, ${statements.size} offered")
        assertTrue(visited <= bound, "visited $visited, bound $bound, ${held.statements.size} held")
        assertEquals(null, takingDifference(big.questions(held), statements))
    }

    @Test
    fun `void ids recorded before are not copied where nothing changes them`() {
        // An active guest device, two grants on each of 100 collections, a revoke of one of each: none is a loss.
        val account = TestAccount(AccountType.Shareable)
        val guest = account.personAdd()
        val device = account.deviceAdd(guest.id)
        val collections = (0 until COLLECTIONS).map { account.create() }
        val grants = collections.map { collection -> List(2) { account.grant(collection, guest.id, GrantLevel.View) } }
        val history = listOf(account.genesis, guest, device) + collections.map { it.create } + grants.flatten()
        val nothing = StatementsHeld(account.account, guest.id, device.id, emptyMap(), emptyMap(), emptySet())
        val held = takeStatementsReference(MemoryGiveQuestions(nothing.asHoldings, emptyMap()), history).statements
        val voids = (0 until VOID_IDS).mapTo(LinkedHashSet()) { account.id() }
        val deliveries = listOf(
            "a revoke on each collection" to grants.map { account.revoke(it.first(), emptyMap()) },
            "every statement held again" to held.statements.values.toList(),
        )
        for ((name, offered) in deliveries) {
            val visited = listOf(held, held.copy(foundVoid = held.foundVoid + voids)).map { start ->
                val questions = MemoryGiveQuestions(start.asHoldings, emptyMap())
                assertEquals(null, takingDifference(questions, offered), name)
                var visited = 0L
                val taken = takeStatements(questions, offered, IntakeShare.Unlimited) { visited = it }
                assertEquals(emptyList(), taken.losses, name)
                visited
            }
            val (without, with) = visited
            println("$name: visited $without, with $VOID_IDS void ids $with")
            // Less than one copy of them: none of these statements changes what was found void.
            assertTrue(with - without < VOID_IDS, "$name: visited $without, with $VOID_IDS void ids $with")
        }
    }

    @Test
    fun `a delete looks at the whole only on a guest's device`() {
        for (hostDevice in listOf(true, false)) {
            val big = BigHistory(
                guestCount = 200,
                collectionCount = 400,
                grantsEach = 10,
                revokes = 500,
                hostDevice = hostDevice,
            )
            val held = takeStatements(big.questions(null), big.statements + big.device).statements
            // On the host's device, a delete of each of 100 collections; on the guest's, of 10 it reads.
            val read = big.ownGrants.take(STOPS).mapTo(HashSet()) { it.collection }
            val deletes = big.collections.filter { hostDevice || it.id in read }
                .take(DELETES)
                .map { big.account.collectionDelete(it) }
            var visited = 0L
            val taken = takeStatements(big.questions(held), deletes, IntakeShare.Unlimited) { visited = it }
            val n = held.statements.size + deletes.size
            val (losses, bound) = if (hostDevice) 0 to 4L * n else STOPS to 4L * n + STOPS * 6L * n
            val name = if (hostDevice) "the host's device" else "a guest's device"
            println("Deletes on $name: visited $visited, bound $bound, ${held.statements.size} held, $n in all")
            assertEquals(losses, taken.losses.size, name)
            assertTrue(visited <= bound, "$name: visited $visited, bound $bound")
            assertEquals(null, takingDifference(big.questions(held), deletes), name)
        }
    }

    @Test
    fun `batch and sequential intake agree even for invalid holdings`() {
        val account = TestAccount(AccountType.Shareable)
        val a = account.personAdd()
        val b = account.personAdd()
        val c = account.personAdd()
        val device = account.deviceAdd(a.id)
        val collection = account.create()
        // Held by hand, as no rule takes them: A's only grant, and a removal of C, both signed by B.
        val grant = account.grant(collection, a.id, GrantLevel.Edit).let { it.copy(base = account.base(it.id, b.id)) }
        val removal = account.personRemove(c.id).let { it.copy(base = account.base(it.id, b.id)) }
        val start = listOf(account.genesis, a, b, c, device, collection.create, grant, removal)
        val held = StatementsHeld(account.account, a.id, device.id, start.associateBy { it.id }, emptyMap(), emptySet())
        val questions = MemoryGiveQuestions(held.asHoldings, emptyMap())
        // The host removes B, which lets go of both; then C adds a device.
        val added = account.deviceAdd(c.id)
        val offered = listOf(account.personRemove(b.id), added)
        val before = takeStatementsReference(questions, offered)
        assertEquals(listOf(collection.id), before.losses.flatMap { it.collections }, "A stops reading")
        assertEquals(StatementAnswer.Take, before.answers[added.id], "C is not removed any more")
        assertEquals(null, takingDifference(questions, offered))
    }

    @Test
    fun `a header is asked of each void deviceAdd alone`() {
        val account = TestAccount(AccountType.Shareable)
        val a = account.personAdd()
        val b = account.personAdd()
        val collection = account.create()
        val (a1, a2, a3) = List(3) { account.deviceAdd(a.id) }
        val (b1, b2) = List(2) { account.deviceAdd(b.id) }
        val (b3, b4) = List(2) { account.deviceAdd(b.id) }
        val start = listOf(account.genesis, a, b, collection.create, a1, a2, a3, account.deviceRemove(a3, false), b1)
        val held = StatementsHeld(
            account.account,
            account.host,
            account.deviceAdd(account.host).id,
            start.associateBy { it.id },
            emptyMap(),
            emptySet(),
        )
        val headers = listOf(a1, b3).map { account.entry(it, collection, account.id()) }
        val questions = MemoryGiveQuestions(held.asHoldings.copy(headers = headers.associateBy { it.id }), emptyMap())
        // A removal of A that keeps a2, a device of the host's, a device of B's, a removal of B, two more of B's.
        val offered = listOf(account.personRemove(a.id, setOf(a2.id)), account.deviceAdd(account.host), b2) +
            listOf(account.personRemove(b.id), b3, b4)
        val asked = mutableListOf<Id>()
        val counting = object : GiveQuestions by questions {
            override fun anyHeaderOf(device: Id): HeldHeader? = questions.anyHeaderOf(device).also { asked += device }
        }
        val taken = takeStatements(counting, offered)
        assertEquals(listOf(a1.id, a3.id, b1.id, b2.id, b3.id, b4.id), asked, "the devices asked for a header")
        assertEquals(listOf(a1.id, b3.id), taken.keptBeside.map { it.id }, "kept beside a header")
        assertEquals(null, takingDifference(questions, offered))
    }

    /** Compares each delivery of [history], under each share, and adds the reference results to [seen]. */
    private fun compare(
        history: RandomHistory,
        name: String,
        seed: Int,
        seen: Seen,
    ) {
        val shares = listOf<Pair<String, () -> IntakeShare>>(
            "unlimited" to { IntakeShare.Unlimited },
            "limited" to { RecordingShare { (it + seed) % LIMIT != 0 } },
        )
        for ((deliveryName, delivery) in deliveries(history, Random(seed))) {
            for ((shareName, share) in shares) {
                val questions = history.questions(delivery.held)
                val difference = takingDifference(questions, delivery.offered, share)
                if (difference != null) fail("$name, $deliveryName, $shareName share: $difference")
                seen.add(takeStatementsReference(questions, delivery.offered, share()), history)
            }
        }
    }

    // ------------------------------------------------------------------------ deliveries

    /** What a device holds before, and what it is offered. */
    private class Delivery(
        val held: StatementsHeld,
        val offered: List<Statement>,
    )

    /**
     * The deliveries of [history]: whole in the order signed with the device's own `deviceAdd`
     * last, as an install has it; shuffled; a part held and a part offered, with copies; and in
     * three turns, each held after the one before.
     */
    private fun deliveries(
        history: RandomHistory,
        random: Random,
    ): List<Pair<String, Delivery>> {
        val all = history.statements
        val empty = history.held(emptyList())
        val install = all.filter { it.id != history.device.id } + history.device
        val cut = random.nextInt(all.size + 1)
        val prefix = history.held(all.take(cut).shuffled(random))
        val rest = all.drop(cut).filter { random.nextInt(DROP) != 0 }
        val again = all.take(cut).filter { random.nextInt(DROP) == 0 }
        val part = (rest + again + rest.take(2)).shuffled(random)
        val turns = all.shuffled(random).chunked(all.size / 3 + 1)
        val inTurns = turns.runningFold(empty) { held, turn -> history.taken(held, turn) }
        return listOf(
            "an install" to Delivery(empty, install),
            "shuffled" to Delivery(empty, all.shuffled(random)),
            "in part, $cut held" to Delivery(prefix, part),
        ) + turns.mapIndexed { index, turn -> "turn $index" to Delivery(inTurns[index], turn) }
    }

    /** What the histories reached. */
    private class Seen {
        val answers = mutableSetOf<StatementAnswer>()
        val lossKinds = mutableSetOf<String>()
        val counts = mutableMapOf("losses" to 0, "dropped" to 0, "kept beside" to 0, "waiting" to 0, "deferred" to 0)

        fun add(
            taken: StatementsTaken,
            history: RandomHistory,
        ) {
            answers += taken.answers.values
            taken.losses.forEach { lossKinds += history.kindOf(it.statement) }
            count("losses", taken.losses.size)
            count("dropped", taken.dropped.size)
            count("kept beside", taken.keptBeside.size)
            count("waiting", taken.waiting.size)
            count("deferred", taken.deferred.size)
        }

        private fun count(
            what: String,
            more: Int,
        ) {
            counts[what] = counts.getValue(what) + more
        }
    }

    // ------------------------------------------------------------------------ histories

    /**
     * A random history of one account of [type], in the order signed, and the device that takes
     * it: of the host or of a guest. Guests, their devices, collections and grants; then revokes,
     * removals of persons that keep some of their devices, removals and cuts of devices, the
     * device's own among them, deleted collections, purges, settings, rekeys and renames, and
     * statements the rules refuse. Some devices have a header, which keeps a void `deviceAdd`
     * beside it.
     */
    private class RandomHistory(
        private val random: Random,
        type: AccountType,
    ) {
        val account = TestAccount(type)
        private val shareable = type == AccountType.Shareable
        val statements = mutableListOf<Statement>(account.genesis)
        private val headers = mutableListOf<EntryHeader>()
        private val guests = mutableListOf<Id>()
        private val devices = mutableListOf<DeviceAdd>()
        private val collections = mutableListOf<TestCollection>()
        private val grants = mutableListOf<Grant>()
        val person: Id
        val device: DeviceAdd

        init {
            repeat(1 + random.nextInt(2)) { addDevice(account.host) }
            repeat(2 + random.nextInt(3)) { create() }
            if (shareable) repeat(2 + random.nextInt(3)) { addPerson() }
            person = if (!shareable || random.nextInt(3) == 0) account.host else guests.random(random)
            device = addDevice(person)
            if (person != account.host) collections.forEach { grant(it, person) }
            repeat(EVENTS_MIN + random.nextInt(EVENTS_MORE)) { event() }
        }

        fun kindOf(id: Id): String = statements.first { it.id == id }::class.simpleName.orEmpty()

        /** What the device holds after taking [statements] from an empty state. */
        fun held(statements: List<Statement>): StatementsHeld = taken(nothing(), statements)

        fun taken(
            held: StatementsHeld,
            statements: List<Statement>,
        ): StatementsHeld = takeStatementsReference(questions(held), statements).statements

        /** The questions of a device that holds [held] and the history's headers, with no facts. */
        fun questions(held: StatementsHeld): GiveQuestions = MemoryGiveQuestions(
            Holdings(
                account = account.account,
                person = person,
                device = device.id,
                statements = held.statements,
                keptBeside = held.keptBeside,
                headers = headers.associateBy { it.id },
                payloads = emptySet(),
                erased = emptySet(),
                foundVoid = held.foundVoid,
            ),
            emptyMap(),
        )

        private fun nothing() = StatementsHeld(account.account, person, device.id, emptyMap(), emptyMap(), emptySet())

        @Suppress("CyclomaticComplexMethod") // One branch for each kind of event.
        private fun event() {
            val guest = guests.randomOrNull(random)
            when (random.nextInt(EVENT_KINDS)) {
                0 -> if (guest != null) grant(collections.random(random), guest)

                1 -> grants.randomOrNull(random)?.let { add(account.revoke(it, emptyMap())) }

                2 -> grants.filter { it.person == person }.randomOrNull(random)
                    ?.let { add(account.revoke(it, emptyMap())) }

                3 -> removePerson(if (random.nextInt(3) == 0 && person != account.host) person else guest)

                4 -> devices.randomOrNull(random)?.let { add(account.deviceRemove(it, lost = random.nextBoolean())) }

                5 -> add(account.deviceCut(devices.random(random)))

                6 -> add(if (random.nextBoolean()) account.deviceCut(device) else account.deviceRemove(device, false))

                7 -> add(account.collectionDelete(collections.random(random)))

                8 -> add(account.settings((1 + random.nextInt(2)).toULong()))

                9 -> add(account.purge(collections.random(random), account.id()))

                10 -> create()

                11 -> if (shareable) addPerson()

                12 -> addDevice(if (guest != null && random.nextBoolean()) guest else account.host)

                13 -> add(Rekey(account.base(account.id()), KeysPart.Empty))

                14 -> add(Rename(account.base(account.id())))

                15 -> add(DeviceAdd(account.base(account.id(), by = guest ?: account.host), false, null, null, null))

                else -> add(account.personRemove(account.host))
            }
        }

        private fun add(statement: Statement) {
            statements += statement
        }

        private fun create() {
            collections += account.create().also { add(it.create) }
        }

        private fun grant(
            collection: TestCollection,
            to: Id,
        ) {
            val level = if (random.nextBoolean()) GrantLevel.View else GrantLevel.Edit
            grants += account.grant(collection, to, level).also(::add)
        }

        private fun addPerson() {
            val added = account.personAdd()
            add(added)
            guests += added.id
            repeat(1 + random.nextInt(3)) { addDevice(added.id) }
        }

        private fun addDevice(by: Id): DeviceAdd = account.deviceAdd(by).also { added ->
            add(added)
            devices += added
            if (random.nextInt(3) == 0) {
                headers += account.entry(added, collections.firstOrNull() ?: account.create(), account.id())
            }
        }

        /** A removal of [removed] that keeps some of their devices; then a device of theirs after it. */
        private fun removePerson(removed: Id?) {
            if (removed == null) return
            val theirs = devices.filter { it.by == removed }
            add(account.personRemove(removed, theirs.filter { random.nextBoolean() }.mapTo(HashSet()) { it.id }))
            if (random.nextBoolean()) addDevice(removed)
        }
    }

    /**
     * A long history: [guests] persons of two devices each, [collections] collections, grants of
     * [grantsEach] collections to each guest, and [revokes] of them; the device of the first guest
     * takes it, or with [hostDevice] a device of the host, its own `deviceAdd` [device] signed last.
     */
    private class BigHistory(
        guestCount: Int,
        collectionCount: Int,
        grantsEach: Int,
        revokes: Int,
        hostDevice: Boolean = false,
    ) {
        val account = TestAccount(AccountType.Shareable)
        val statements = mutableListOf<Statement>(account.genesis)
        val guests = (0 until guestCount).map { account.personAdd().also { statements += it }.id }
        val collections = (0 until collectionCount).map { account.create().also { statements += it.create } }
        private val grants = guests.flatMapIndexed { index, guest ->
            statements += account.deviceAdd(guest)
            statements += account.deviceAdd(guest)
            (0 until grantsEach).map { collections[(index * grantsEach + it) % collectionCount] }
                .map { account.grant(it, guest, GrantLevel.Edit).also { grant -> statements += grant } }
        }
        val person = if (hostDevice) account.host else this.guests.first()
        val device = account.deviceAdd(person)

        /** The device's grants, each on a collection no other grant to it names. */
        val ownGrants = grants.filter { it.person == person }.distinctBy { it.collection }

        init {
            grants.filter { it.person != person }.take(revokes).forEach { statements += account.revoke(it, emptyMap()) }
        }

        fun questions(held: StatementsHeld?): GiveQuestions = MemoryGiveQuestions(
            Holdings(
                account = account.account,
                person = person,
                device = device.id,
                statements = held?.statements.orEmpty(),
                keptBeside = held?.keptBeside.orEmpty(),
                headers = emptyMap(),
                payloads = emptySet(),
                erased = emptySet(),
                foundVoid = held?.foundVoid.orEmpty(),
            ),
            emptyMap(),
        )
    }

    private companion object {
        const val HISTORIES = 150
        const val LIMIT = 4
        const val DROP = 4
        const val EVENTS_MIN = 15
        const val EVENTS_MORE = 30
        const val EVENT_KINDS = 17
        const val ADDED = 2_000
        const val STOPS = 10
        const val DELETES = 100
        const val COLLECTIONS = 100
        const val VOID_IDS = 50_000

        /** Each kind that may stop the device reading (`Losses.mayStopReading` of [takeStatements]). */
        val LOSS_KINDS = setOf("Revoke", "PersonRemove", "DeviceRemove", "DeviceCut", "CollectionDelete")
    }
}
