package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecordFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes as codecBytes

/**
 * The intake, rule by rule, with a host, two guests and their
 * devices. The Python model does not model it: these tests are the check. In every test of whom
 * an object counts against, the sender is of another person than that one.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each rule and each fault, and the world they share.
class IntakeTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val ann = account.personAdd()
    private val ben = account.personAdd()
    private val annGrant = account.grant(collection, ann.id, GrantLevel.Edit)
    private val benGrant = account.grant(collection, ben.id, GrantLevel.Edit)
    private val hostOne = account.deviceAdd(account.host)
    private val hostTwo = account.deviceAdd(account.host)
    private val annOne = account.deviceAdd(ann.id)
    private val annTwo = account.deviceAdd(ann.id)
    private val benOne = account.deviceAdd(ben.id)
    private val base: List<Statement> =
        listOf(collection.create, ann, ben, annGrant, benGrant, hostOne, hostTwo, annOne, annTwo, benOne)

    private fun holdings(
        device: DeviceAdd,
        statements: List<Statement> = base,
        headers: List<EntryHeader> = emptyList(),
    ): Holdings = account.holdings(device.by, device, statements, headers)

    private fun questions(of: Holdings) = MemoryGiveQuestions.of(of)

    /** [holdings] that hold [header] without its payload. */
    private fun withoutPayload(
        holdings: Holdings,
        header: EntryHeader,
    ): Holdings = holdings.copy(payloads = holdings.payloads - header.id)

    private fun entryOf(
        device: DeviceAdd,
        prev: EntryHeader? = null,
        replaces: Set<EntryHeader> = emptySet(),
    ): EntryHeader {
        val auth = when (device.by) {
            ann.id -> annGrant.id
            ben.id -> benGrant.id
            else -> collection.id
        }
        return account.entry(device, collection, account.id(), prev = prev, replaces = replaces, auth = auth)
    }

    private fun row(
        header: EntryHeader,
        named: List<EntryHeader> = emptyList(),
        deviceAdd: Statement? = null,
    ) = ArrivedEntry(
        header = ArrivedHeader.Opened(header),
        withPayload = true,
        deviceAdd = deviceAdd,
        named = named.map { ArrivedNamed(ArrivedHeader.Opened(it)) },
    )

    /** Every header 100 bytes, every payload 1,000, every statement 50. */
    private fun sizes(bundle: ArrivedBundle) = ArrivedSizes(
        statements = bundle.allStatements.associate { it.id to 50L },
        headers = (bundle.entries.map { it.header.id } + bundle.entries.flatMap { it.named }.map { it.header.id })
            .associateWith { 100L },
        payloads = (bundle.entries.map { it.header.id } + bundle.payloads).associateWith { 1_000L },
    )

    private fun used(
        person: Id,
        kind: IntakeKind,
        bytes: Long,
    ) = IntakeUsed(listOf(IntakeCharge(person, kind, bytes)))

    private class Arrival(
        val intake: Intake,
        val statements: StatementsTaken,
        val bundle: BundleTaken,
    ) {
        fun charge(
            person: Id,
            kind: IntakeKind,
        ): Long = intake.charges.filter { it.person == person && it.kind == kind }.sumOf { it.bytes }

        fun answer(id: Id): IntakeAnswer = bundle.objects.single { it.id == id }.answer
    }

    /** One arrival from [giver] on [receiver], as the app runs it: the intake, the statements, the rest. */
    @Suppress("LongParameterList") // The arrival, and what the intake is made with.
    private fun arrive(
        receiver: Holdings,
        giver: DeviceAdd,
        bundle: ArrivedBundle,
        limits: IntakeLimits = IntakeLimits(),
        used: IntakeUsed = IntakeUsed.None,
        waiting: Set<IntakeObject> = emptySet(),
        waitingRow: (ObjectKind, Id) -> WaitingRow? = { _, _ -> null },
    ): Arrival {
        val intake = Intake(
            questions(receiver),
            giver.id,
            bundle,
            sizes(bundle),
            used,
            limits,
            waiting,
            waitingRow = waitingRow,
        )
        return arrive(receiver, giver, bundle, intake)
    }

    private fun arrive(
        receiver: Holdings,
        giver: DeviceAdd,
        bundle: ArrivedBundle,
        share: IntakeShare,
    ): Arrival {
        val statements = takeStatements(questions(receiver), bundle.allStatements, share)
        val held = statements.statements
        val after = receiver.copy(
            statements = held.statements,
            keptBeside = held.keptBeside,
            foundVoid = held.foundVoid,
        )
        val taken = takeBundle(questions(after), giver.id, bundle, share)
        val intake = share as? Intake ?: Intake(questions(receiver), giver.id)
        return Arrival(intake, statements, taken)
    }

    /** A share that counts the calls made to it, and admits everything. */
    private class CountingShare : IntakeShare {
        var calls = 0

        override fun keep(
            parts: List<IntakeObject>,
            by: Attribution,
        ): Boolean {
            calls++
            return true
        }

        override fun notKept(
            parts: List<IntakeObject>,
            signer: Id?,
        ) {
            calls++
        }

        override fun putOff(removalBy: Id) {
            calls++
        }

        override fun shuts(writer: Id): Boolean {
            calls++
            return false
        }
    }

    /** What a grant of the host's says, signed by [signer] instead. */
    private fun forged(
        grant: Grant,
        signer: Id,
    ): Grant = grant.copy(base = grant.base.copy(personSigned = signer == grant.by))

    // ------------------------------------------------------------------------ rule 1

    @Test
    fun `a requested entry checked once for a deferred removal may still be taken by id`() {
        val next = entryOf(annOne, prev = entryOf(annOne))
        val bundle = ArrivedBundle(entries = listOf(row(next)))
        val receiver = questions(holdings(hostOne))
        assertEquals(IntakeAnswer.Wait, takeBundle(receiver, benOne.id, bundle).objects.single().answer)
        val share = object : IntakeShare {
            var checks = 0

            override fun shuts(writer: Id): Boolean {
                checks++
                return false
            }
        }
        val result = takeBundle(receiver, benOne.id, bundle, share, asked = setOf(next.id)).objects.single()
        assertEquals(ObjectKind.Entry, result.kind)
        assertEquals(HeldAs.ById, result.heldAs)
        assertEquals(setOf(StoredPart.Header), result.parts)
        assertEquals(1, share.checks)
    }

    @Test
    fun `unlimited and metered intake agree on new parts and distinguish copies already held`() {
        val receiver = holdings(hostOne)
        val first = entryOf(annOne)
        val next = entryOf(annOne, prev = first)
        val removal = mapOf(account.host to listOf(account.id()))
        val waiting = ArrivedBundle(removals = removal, entries = listOf(row(first)))
        val cases = listOf(
            ArrivedBundle(entries = listOf(row(first))),
            ArrivedBundle(entries = listOf(row(next))),
            ArrivedBundle(payloads = listOf(first.id)),
            waiting,
        )
        for (bundle in cases) {
            val unlimited = arrive(receiver, benOne, bundle, IntakeShare.Unlimited).bundle
            val metered = arrive(receiver, benOne, bundle).bundle
            assertEquals(unlimited.objects, metered.objects)
            assertEquals(unlimited.missing, metered.missing)
            assertTrue(unlimited.objects.single().parts.isNotEmpty())
        }

        // An already held deviceAdd can stay beside an unlimited wait. Metered intake omits it.
        val beside = waiting.copy(entries = listOf(row(first, deviceAdd = annOne)))
        val withAdd = arrive(receiver, benOne, beside, IntakeShare.Unlimited).bundle.objects.single()
        val withoutAdd = arrive(receiver, benOne, beside).bundle.objects.single()
        assertEquals(setOf(StoredPart.Header, StoredPart.Payload), withoutAdd.parts)
        assertEquals(withoutAdd.copy(parts = withoutAdd.parts + StoredPart.DeviceAdd), withAdd)

        // An unlimited wait retains even a companion that is not this header's deviceAdd.
        val grant = account.grant(collection, ann.id, GrantLevel.Edit)
        val foreign = waiting.copy(entries = listOf(row(first, deviceAdd = grant)))
        val unmeteredRow = arrive(receiver, benOne, foreign, IntakeShare.Unlimited).bundle.objects.single()
        assertTrue(StoredPart.DeviceAdd in unmeteredRow.parts)
        assertFalse(StoredPart.DeviceAdd in arrive(receiver, benOne, foreign).bundle.objects.single().parts)

        // A waiting copy of an object already held consumes no row under metered intake.
        val held = holdings(hostOne, headers = listOf(first))
        val unlimited = arrive(held, benOne, waiting, IntakeShare.Unlimited).bundle.objects.single()
        val metered = arrive(held, benOne, waiting).bundle.objects.single()
        assertEquals(setOf(StoredPart.Header, StoredPart.Payload), unlimited.parts)
        assertEquals(unlimited.copy(parts = emptySet()), metered)
    }

    @Test
    fun `rule 1 in a private account no hook is called and nothing counts`() {
        val private = TestAccount(AccountType.Private)
        val created = private.create()
        val one = private.deviceAdd(private.host)
        val two = private.deviceAdd(private.host)
        val three = private.deviceAdd(private.host)
        val held = private.entry(two, created, private.id())
        val receiver = private.holdings(private.host, one, listOf(created.create, one, two), listOf(held))
        val refused = private.personAdd()
        val bundle = ArrivedBundle(
            statements = listOf(three, refused),
            entries = listOf(row(private.entry(two, created, private.id())), row(held)),
        )
        val counting = CountingShare()
        val counted = arrive(receiver, two, bundle, counting)
        assertEquals(0, counting.calls)
        assertEquals(StatementAnswer.Refuse, counted.statements.answers[refused.id])
        assertEquals(listOf(IntakeAnswer.Take, IntakeAnswer.Have), counted.bundle.objects.map { it.answer })
        // An intake that admits nothing counts nothing, and puts nothing off.
        val none = arrive(receiver, two, bundle, IntakeLimits(0, 0, 0, 0, 0))
        assertTrue(none.intake.charges.isEmpty())
        assertEquals(counted.bundle.objects, none.bundle.objects)
        // An asker the private account does not know, of nobody's person: nothing counts either.
        assertTrue(none.intake.answer(private.id(), Long.MAX_VALUE))
        assertTrue(none.intake.blobRange(private.id(), Long.MAX_VALUE))
        assertTrue(none.intake.charges.isEmpty())
        // The same counting share is called in a shareable account.
        val shareable = CountingShare()
        arrive(holdings(hostOne), benOne, ArrivedBundle(entries = listOf(row(entryOf(annOne)))), shareable)
        assertTrue(shareable.calls > 0)
    }

    // ------------------------------------------------------------------------ rule 2

    @Test
    fun `rule 2 statements count against their signer once checked the host's too`() {
        val annThree = account.deviceAdd(ann.id)
        val grant = account.grant(collection, ben.id, GrantLevel.View)
        val arrival = arrive(holdings(hostOne), benOne, ArrivedBundle(statements = listOf(annThree, grant)))
        assertEquals(StatementAnswer.Take, arrival.statements.answers[annThree.id])
        assertEquals(50L, arrival.charge(ann.id, IntakeKind.Statements))
        assertEquals(50L, arrival.charge(account.host, IntakeKind.Statements))
        assertEquals(0L, arrival.charge(ben.id, IntakeKind.Statements))
    }

    @Test
    fun `rule 2 a statement that waits for its signer counts against the sender`() {
        val carl = account.personAdd()
        val carlOne = account.deviceAdd(carl.id)
        val bundle = ArrivedBundle(statements = listOf(carlOne))
        val arrival = arrive(holdings(hostOne), benOne, bundle)
        assertEquals(listOf<Statement>(carlOne), arrival.statements.waiting)
        assertEquals(listOf(IntakeCharge(ben.id, IntakeKind.Statements, 50)), arrival.intake.charges)
        // The sender's share used up: it is put off, and does not wait.
        val bens = used(ben.id, IntakeKind.Statements, STATEMENTS_PER_DAY)
        val full = arrive(holdings(hostOne), benOne, bundle, used = bens)
        assertTrue(full.statements.waiting.isEmpty())
        assertEquals(listOf<Statement>(carlOne), full.statements.deferred)
        assertFalse(carlOne.id in full.statements.answers)
        assertTrue(full.intake.charges.isEmpty())
    }

    @Test
    fun `rule 2 an entry counts against its verified writer the header's bytes and the payload's`() {
        val arrival = arrive(holdings(hostOne), benOne, ArrivedBundle(entries = listOf(row(entryOf(annOne)))))
        assertEquals(IntakeAnswer.Take, arrival.bundle.objects.single().answer)
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 1_100)), arrival.intake.charges)
    }

    @Test
    fun `rule 2 a header that comes with an entry counts against its writer or against the entry's`() {
        // A device of the host that the receiver does not know, and one it does.
        val stranger = account.deviceAdd(account.host)
        val unknown = entryOf(stranger)
        val hosts = entryOf(hostTwo)
        val naming = entryOf(annOne, replaces = setOf(unknown, hosts))
        val bundle = ArrivedBundle(entries = listOf(row(naming, listOf(unknown, hosts))))
        val arrival = arrive(holdings(hostOne), benOne, bundle)
        assertTrue(arrival.bundle.objects.all { it.answer == IntakeAnswer.Take })
        assertEquals(1_200L, arrival.charge(ann.id, IntakeKind.Entries))
        assertEquals(100L, arrival.charge(account.host, IntakeKind.Entries))
        assertEquals(0L, arrival.charge(ben.id, IntakeKind.Entries))
    }

    @Test
    fun `rule 2 a header whose deviceAdd the device does not hold counts against the sender`() {
        val stranger = account.deviceAdd(account.host)
        val entry = entryOf(stranger)
        val arrival = arrive(holdings(hostOne), benOne, ArrivedBundle(entries = listOf(row(entry))))
        assertEquals(IntakeAnswer.Wait, arrival.bundle.objects.single().answer)
        assertEquals(listOf(IntakeCharge(ben.id, IntakeKind.Entries, 1_100)), arrival.intake.charges)
    }

    @Test
    fun `rule 2 the deviceAdd beside a header counts as a statement the header as an entry put off together`() {
        val annThree = account.deviceAdd(ann.id)
        val entry = entryOf(annThree)
        val bundle = ArrivedBundle(entries = listOf(row(entry, deviceAdd = annThree)))
        val taken = arrive(holdings(hostOne), benOne, bundle)
        assertEquals(StatementAnswer.Take, taken.statements.answers[annThree.id])
        assertEquals(IntakeAnswer.Take, taken.bundle.objects.single().answer)
        assertEquals(
            setOf(IntakeCharge(ann.id, IntakeKind.Statements, 50), IntakeCharge(ann.id, IntakeKind.Entries, 1_100)),
            taken.intake.charges.toSet(),
        )
        // A share of 49 bytes of statements, or of 1,099 of entries: neither is kept, neither is
        // refused, nobody is counted.
        listOf(IntakeLimits(statements = 49), IntakeLimits(entries = 1_099)).forEach { limits ->
            val off = arrive(holdings(hostOne), benOne, bundle, limits)
            assertEquals(listOf<Statement>(annThree), off.statements.deferred)
            assertFalse(annThree.id in off.statements.answers)
            assertEquals(IntakeAnswer.Deferred, off.bundle.objects.single().answer)
            assertTrue(off.bundle.waiting.isEmpty())
            assertTrue(off.intake.charges.isEmpty())
        }
    }

    @Test
    fun `rule 2 a guest past its 1 MiB of statements adds no device beside a header that day`() {
        val annThree = account.deviceAdd(ann.id)
        val bundle = ArrivedBundle(entries = listOf(row(entryOf(annThree), deviceAdd = annThree)))
        // Ann's statements of the day leave 49 bytes; her share of entries is untouched.
        val today = used(ann.id, IntakeKind.Statements, STATEMENTS_PER_DAY - 49)
        val off = arrive(holdings(hostOne), benOne, bundle, used = today)
        assertEquals(listOf<Statement>(annThree), off.statements.deferred)
        assertEquals(IntakeAnswer.Deferred, off.bundle.objects.single().answer)
        assertTrue(off.intake.charges.isEmpty())
        assertTrue(off.intake.senderSpent.isEmpty())
        // The next day it is taken, against her statements.
        val next = arrive(holdings(hostOne), benOne, bundle)
        assertEquals(StatementAnswer.Take, next.statements.answers[annThree.id])
        assertEquals(50L, next.charge(ann.id, IntakeKind.Statements))
        // Within one arrival the count runs on: room for two, the third and its header wait a day.
        val adds = List(3) { account.deviceAdd(ann.id) }
        val many = ArrivedBundle(entries = adds.map { row(entryOf(it), deviceAdd = it) })
        val two = arrive(holdings(hostOne), benOne, many, IntakeLimits(statements = 100))
        assertEquals(listOf<Statement>(adds[2]), two.statements.deferred)
        assertEquals(
            listOf(IntakeAnswer.Take, IntakeAnswer.Take, IntakeAnswer.Deferred),
            two.bundle.objects.map { it.answer },
        )
        assertEquals(100L, two.charge(ann.id, IntakeKind.Statements))
        assertEquals(2_200L, two.charge(ann.id, IntakeKind.Entries))
    }

    @Test
    fun `rule 2 a name record counts against the host and a box against its person as the records check`() {
        val records = checkedRecords()
        val intake = Intake(questions(holdings(annOne)), benOne.id)
        val kept = intake.records(records.names, records.boxes)
        assertEquals(listOf(records.name), kept.kept.map { it.bytes })
        assertEquals(listOf(records.box), kept.keptBoxes.map { it.bytes })
        // The forged box and the stray name, refused by the checks, are the sender's.
        assertEquals(
            setOf(
                IntakeCharge(account.host, IntakeKind.Statements, records.name.size.toLong()),
                IntakeCharge(records.person, IntakeKind.Statements, records.box.size.toLong()),
                IntakeCharge(ben.id, IntakeKind.Statements, (records.stray.size + records.forged.size).toLong()),
            ),
            intake.charges.toSet(),
        )
        // Over the share: put off, not kept, nobody counted for them.
        val full = Intake(questions(holdings(annOne)), benOne.id, limits = IntakeLimits(hostStatements = 10))
        val none = full.records(records.names.filter { it.answer == RecordAnswer.Keep }, records.boxes.take(0))
        assertTrue(none.kept.isEmpty())
        assertFalse(full.vaultIcon(RecordAnswer.Keep, 100))
        assertFalse(full.vaultIcon(RecordAnswer.Have, 100))
        assertTrue(full.charges.isEmpty())
    }

    /** What `TakeRecords` answers of a name record, a stray one, a box and a forged one. */
    private class CheckedRecords(
        val names: List<NameTaken>,
        val boxes: List<BoxTaken>,
        val name: PublicBytes,
        val stray: PublicBytes,
        val box: PublicBytes,
        val forged: PublicBytes,
        val person: Id,
    )

    /** Records made and checked by the format's code: each answer is the checks', not the test's. */
    private fun checkedRecords(held: Boolean = false): CheckedRecords {
        val fixture = CodecFixture()
        val nameCodec = NameRecords(fixture.primitives)
        val kit = RecoveryKit(fixture.primitives)
        val name = nameCodec.write(NameRecordFields(PublicBytes(codecBytes(1, 16)), "Me"))
        val nameId = nameCodec.read(name).ok().id
        val genesis = fixture.statements.read(
            fixture.statements.write(
                StatementFields(
                    StatementCommon(null, null, 1u, emptyList()),
                    GenesisFields(
                        type = AccountType.Shareable,
                        signKey = fixture.personSignKey,
                        sealKey = fixture.sealing.publicKey,
                        name = nameId,
                        version = 1u,
                        kit = kit.commitment(codecBytes(7, 32)),
                        pqSignKey = fixture.personPqSignKey,
                    ),
                ),
                fixture.person,
            ),
        ).ok()
        val stray = nameCodec.write(NameRecordFields(PublicBytes(codecBytes(2, 16)), "Someone"))
        val secrets = { PersonSecrets(fixture.personSeed.copyOf(), fixture.sealingSecret.copyOf()) }
        val box = kit.writeBox(genesis.id, genesis.id, codecBytes(7, 32), secrets(), fixture.person)
        val forged = kit.writeBox(
            genesis.id,
            genesis.id,
            codecBytes(7, 32),
            secrets(),
            fixture.crypto.personKey(fixture.primitives, fixture.deviceSeed),
        )
        val take = TakeRecords(fixture.primitives)
        val names = take.names(listOf(PublicBytes(name), PublicBytes(stray)), listOf(genesis)) { held && it == nameId }
        val boxes = take.boxes(listOf(PublicBytes(forged), PublicBytes(box)), genesis.id, listOf(genesis)) { held }
        return CheckedRecords(
            names = names,
            boxes = boxes,
            name = PublicBytes(name),
            stray = PublicBytes(stray),
            box = PublicBytes(box),
            forged = PublicBytes(forged),
            person = genesis.id,
        )
    }

    @Test
    fun `a forwarded host grant fits through eight MiB while a guest still has one MiB`() {
        val grant = account.grant(collection, ann.id, GrantLevel.Edit)
        val add = account.deviceAdd(ben.id)
        val receiver = holdings(annOne)
        val kind = IntakeKind.Statements
        val bundle = ArrivedBundle(statements = listOf(grant, add))
        val mib = 1L shl 20

        // Each statement in this fixture costs 50 bytes. Ben forwards both.
        fun receive(remaining: Long) = arrive(
            receiver,
            benOne,
            bundle,
            used = IntakeUsed(
                listOf(
                    IntakeCharge(account.host, kind, 8 * mib - remaining),
                    IntakeCharge(ben.id, kind, mib - remaining),
                ),
            ),
        )
        val exact = receive(50)
        assertEquals(StatementAnswer.Take, exact.statements.answers[grant.id])
        assertEquals(StatementAnswer.Take, exact.statements.answers[add.id])
        assertEquals(50L, exact.charge(account.host, kind))
        assertEquals(50L, exact.charge(ben.id, kind))
        val short = receive(49)
        assertEquals(setOf<Statement>(grant, add), short.statements.deferred.toSet())
        assertTrue(short.intake.charges.isEmpty())
    }

    @Test
    fun `the sender is spent at its own statement limit`() {
        val kind = IntakeKind.Statements
        for ((giver, limit) in listOf(hostOne to (8L shl 20), benOne to (1L shl 20))) {
            val intake = Intake(questions(holdings(annOne)), giver.id)
            intake.thrownAway(kind, limit - 1)
            assertTrue(intake.senderSpent.isEmpty())
            assertEquals(1L, intake.left(giver.by, kind))
            intake.thrownAway(kind, 1)
            assertEquals(setOf(kind), intake.senderSpent)
            assertEquals(0L, intake.left(giver.by, kind))
        }
    }

    // ------------------------------------------------------------------------ rule 3

    @Test
    fun `rule 3 what is over its share is put off and what needed it is asked of its own share`() {
        val grant = account.grant(collection, ann.id, GrantLevel.Edit)
        val underGrant = account.entry(annOne, collection, account.id(), auth = grant.id)
        val plain = entryOf(annOne)
        val bundle = ArrivedBundle(statements = listOf(grant), entries = listOf(row(underGrant), row(plain)))
        val hosts = used(account.host, IntakeKind.Statements, HOST_STATEMENTS_PER_DAY)
        val arrival = arrive(holdings(hostOne), benOne, bundle, used = hosts)
        assertEquals(listOf<Statement>(grant), arrival.statements.deferred)
        val (waits, taken) = arrival.bundle.objects
        assertEquals(IntakeAnswer.Wait, waits.answer)
        assertTrue(waits.waitsFor.isNotEmpty())
        assertEquals(IntakeAnswer.Take, taken.answer)
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 2_200)), arrival.intake.charges)
        // Ann's share too: the entry that would wait is put off, and is not handed to the app to store.
        val both = IntakeUsed(
            listOf(
                IntakeCharge(account.host, IntakeKind.Statements, HOST_STATEMENTS_PER_DAY),
                IntakeCharge(ann.id, IntakeKind.Entries, ENTRIES_PER_DAY - 1_100),
            ),
        )
        val off = arrive(holdings(hostOne), benOne, bundle, used = both)
        assertEquals(listOf(IntakeAnswer.Deferred, IntakeAnswer.Take), off.bundle.objects.map { it.answer })
        assertTrue(off.bundle.waiting.isEmpty())
    }

    @Test
    fun `rule 3 a payload for a header the device holds is put off over its writer's share`() {
        val anns = entryOf(annOne)
        val receiver = withoutPayload(holdings(hostOne, headers = listOf(anns)), anns)
        val full = used(ann.id, IntakeKind.Entries, ENTRIES_PER_DAY)
        // Alone, and in a row with its header again.
        val alone = arrive(receiver, benOne, ArrivedBundle(payloads = listOf(anns.id)), used = full)
        assertEquals(IntakeAnswer.Deferred, alone.bundle.objects.single().answer)
        assertTrue(alone.intake.charges.isEmpty())
        val inRow = arrive(receiver, benOne, ArrivedBundle(entries = listOf(row(anns))), used = full)
        assertEquals(ObjectTaken(anns.id, ObjectKind.Entry, IntakeAnswer.Deferred), inRow.bundle.objects.single())
        // Its header, held already, counts for nobody.
        assertTrue(inRow.intake.charges.isEmpty())
        // With room, taken and counted against Ann.
        val taken = arrive(receiver, benOne, ArrivedBundle(payloads = listOf(anns.id)))
        assertEquals(IntakeAnswer.Payload, taken.bundle.objects.single().answer)
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 1_000)), taken.intake.charges)
    }

    // ------------------------------------------------------------------------ rule 4

    @Test
    fun `rule 4 what waits is counted when it is kept and not again when judged again`() {
        val one = entryOf(annOne)
        val two = entryOf(annOne, prev = one, replaces = setOf(one))
        val receiver = holdings(hostOne)
        val first = arrive(receiver, benOne, ArrivedBundle(entries = listOf(row(two))))
        assertEquals(IntakeAnswer.Wait, first.bundle.objects.single().answer)
        assertEquals(setOf(StoredPart.Header, StoredPart.Payload), first.bundle.objects.single().parts)
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 1_100)), first.intake.charges)
        // The earlier one arrives; what waited is judged again with no arrival: the form that counts nothing.
        val now = holdings(hostOne, headers = listOf(one))
        val waited = listOf(ArrivedObject.entry(ArrivedHeader.Opened(two), withPayload = true))
        val taken = takeObjects(questions(now), benOne.id, emptyMap(), waited)
        assertEquals(IntakeAnswer.Take, taken.objects.single().answer)
        assertEquals(setOf(StoredPart.Header, StoredPart.Payload), taken.objects.single().parts)
    }

    // ------------------------------------------------------------------------ rule 5

    @Test
    fun `rule 5 what is refused counts against the sender's person by its kind what is held for nobody`() {
        val held = entryOf(annOne)
        val receiver = holdings(hostOne, headers = listOf(held))
        val stray = entryOf(annOne)
        val entry = entryOf(annTwo)
        // Ben's device hands Ann's header again, and one Ann's entry does not name: refused.
        val bundle = ArrivedBundle(entries = listOf(row(held), row(entry, listOf(stray))))
        val arrival = arrive(receiver, benOne, bundle)
        assertEquals(IntakeAnswer.Have, arrival.answer(held.id))
        assertEquals(IntakeAnswer.Refuse, arrival.answer(stray.id))
        assertEquals(100L, arrival.charge(ben.id, IntakeKind.Entries))
        assertEquals(1_100L, arrival.charge(ann.id, IntakeKind.Entries))
        // Statements: one refused (a removal of the host), one held already.
        val removal = PersonRemove(account.base(account.id()), account.host, emptySet(), emptyMap(), KeysPart.Empty)
        val statements = arrive(holdings(hostOne), benOne, ArrivedBundle(statements = listOf(removal, annOne)))
        assertEquals(StatementAnswer.Refuse, statements.statements.answers[removal.id])
        assertEquals(StatementAnswer.Have, statements.statements.answers[annOne.id])
        assertEquals(listOf(IntakeCharge(ben.id, IntakeKind.Statements, 50)), statements.intake.charges)
    }

    @Test
    fun `rule 5 a sender whose person the device cannot tell counts as a share of its own`() {
        val held = entryOf(annOne)
        val stranger = account.deviceAdd(ben.id)
        val stray = entryOf(annOne)
        val bundle = ArrivedBundle(entries = listOf(row(held, listOf(stray))))
        val arrival = arrive(holdings(hostOne, headers = listOf(held)), stranger, bundle)
        assertNull(arrival.intake.sender.person)
        assertEquals(listOf(IntakeCharge(stranger.id, IntakeKind.Entries, 100)), arrival.intake.charges)
    }

    @Test
    fun `rule 5 the answer says when the sender's own share is used up by what it refused`() {
        val held = entryOf(annOne)
        val receiver = holdings(hostOne, headers = listOf(held))
        val stray = entryOf(annOne)
        val refused = ArrivedBundle(entries = listOf(row(held, listOf(stray))))
        val spent = arrive(receiver, benOne, refused, IntakeLimits(entries = 100))
        assertEquals(setOf(IntakeKind.Entries), spent.intake.senderSpent)
        assertTrue(arrive(receiver, benOne, refused).intake.senderSpent.isEmpty())
        // What the device holds already never uses it up, with a share of nothing.
        val again = arrive(receiver, benOne, ArrivedBundle(entries = listOf(row(held))), IntakeLimits(0, 0, 0, 0, 0))
        assertTrue(again.intake.charges.isEmpty())
        assertTrue(again.intake.senderSpent.isEmpty())
    }

    @Test
    fun `rule 5 a record held already counts for nothing however often it comes`() {
        val intake = Intake(questions(holdings(annOne)), benOne.id)
        val name = NameTaken(PublicBytes(ByteArray(40)), account.id(), ann.id, RecordAnswer.Have)
        val box = BoxTaken(PublicBytes(ByteArray(300)), ann.id, RecordAnswer.Have)
        repeat(3) { intake.records(listOf(name, name), listOf(box, box)) }
        assertTrue(intake.charges.isEmpty())
        // One that does not read is refused, and counts against the sender.
        intake.records(listOf(NameTaken(PublicBytes(ByteArray(7)), null, null, RecordAnswer.Refuse)))
        assertEquals(listOf(IntakeCharge(ben.id, IntakeKind.Statements, 7)), intake.charges)
    }

    // ------------------------------------------------------------------------ rule 6

    @Test
    fun `rule 6 from an active own device nothing its person signed counts all else does`() {
        val annThree = account.deviceAdd(ann.id)
        val grant = account.grant(collection, ben.id, GrantLevel.View)
        val bensHeld = entryOf(benOne)
        val annsHeld = entryOf(annOne)
        val own = entryOf(annTwo)
        val bens = entryOf(benOne)
        val bundle = ArrivedBundle(
            statements = listOf(annThree, grant),
            entries = listOf(row(own), row(bens), row(bensHeld), row(annsHeld)),
        )
        val active = arrive(holdings(annOne, headers = listOf(bensHeld, annsHeld)), annTwo, bundle)
        assertEquals(0L, active.charge(ann.id, IntakeKind.Statements))
        assertEquals(50L, active.charge(account.host, IntakeKind.Statements))
        assertEquals(1_100L, active.charge(ben.id, IntakeKind.Entries))
        // The headers handed again count for nobody; her own counts for nothing.
        assertEquals(0L, active.charge(ann.id, IntakeKind.Entries))
        // The same device, removed: what Ann signed counts against her too.
        val removed = base + account.deviceRemove(annTwo, lost = false)
        val notActive = arrive(holdings(annOne, removed, listOf(bensHeld, annsHeld)), annTwo, bundle)
        assertFalse(notActive.intake.sender.own)
        assertEquals(50L, notActive.charge(ann.id, IntakeKind.Statements))
        assertEquals(1_100L, notActive.charge(ann.id, IntakeKind.Entries))
        assertEquals(1_100L, notActive.charge(ben.id, IntakeKind.Entries))
        assertEquals(active.bundle.objects, notActive.bundle.objects)
    }

    // ------------------------------------------------------------------------ rule 7

    @Test
    fun `rule 7 the sender is established before the arrival's statements are taken`() {
        val held = entryOf(annOne)
        val stray = entryOf(annOne)
        val removal = PersonRemove(account.base(account.id()), ben.id, emptySet(), emptyMap(), KeysPart.Empty)
        val bundle = ArrivedBundle(statements = listOf(removal), entries = listOf(row(held, listOf(stray))))
        val arrival = arrive(holdings(annTwo, headers = listOf(held)), benOne, bundle)
        assertEquals(StatementAnswer.Take, arrival.statements.answers[removal.id])
        assertFalse(benOne.id in arrival.statements.statements.statements)
        assertEquals(ben.id, arrival.intake.sender.person)
        // The header refused counts against Ben, whose device sent it, not against nobody.
        assertEquals(100L, arrival.charge(ben.id, IntakeKind.Entries))
        assertEquals(50L, arrival.charge(account.host, IntakeKind.Statements))
    }

    // ------------------------------------------------------------------------ rules 8 and 9

    @Test
    fun `rule 8 a removal of the host's is kept with the host's share used up and counted`() {
        val cut = DeviceCut(account.base(account.id()), annTwo.id, emptyMap())
        val revoke = account.revoke(benGrant, emptyMap())
        val removal = PersonRemove(account.base(account.id()), ben.id, emptySet(), emptyMap(), KeysPart.Empty)
        val grant = account.grant(collection, ann.id, GrantLevel.View)
        val guests = account.deviceRemove(annTwo, lost = false)
        val bundle = ArrivedBundle(statements = listOf(cut, revoke, removal, grant, guests))
        val full = IntakeUsed(
            listOf(
                IntakeCharge(account.host, IntakeKind.Statements, HOST_STATEMENTS_PER_DAY),
                IntakeCharge(ann.id, IntakeKind.Statements, STATEMENTS_PER_DAY),
            ),
        )
        val arrival = arrive(holdings(hostOne), benOne, bundle, used = full)
        listOf(cut, revoke, removal).forEach { assertEquals(StatementAnswer.Take, arrival.statements.answers[it.id]) }
        // A guest's deviceRemove goes by its own share, as the host's other statements do.
        assertEquals(listOf<Statement>(grant, guests), arrival.statements.deferred)
        assertEquals(listOf(IntakeCharge(account.host, IntakeKind.Statements, 150)), arrival.intake.charges)
    }

    @Test
    fun `rule 9 a removal put off shuts what its signer's devices wrote whatever the bundle names`() {
        val bensHeld = entryOf(benOne)
        val receiver = withoutPayload(holdings(hostOne, headers = listOf(bensHeld)), bensHeld)
        val removal = account.deviceRemove(benOne, lost = false)
        val bens = entryOf(benOne)
        val anns = entryOf(annOne)
        val unknown = entryOf(account.deviceAdd(account.host))
        val bundle = ArrivedBundle(
            statements = listOf(removal),
            entries = listOf(row(bens), row(anns), row(unknown)),
            payloads = listOf(bensHeld.id),
        )
        val arrival = arrive(receiver, hostTwo, bundle, used = used(ben.id, IntakeKind.Statements, STATEMENTS_PER_DAY))
        assertEquals(listOf<Statement>(removal), arrival.statements.deferred)
        assertEquals(IntakeAnswer.Deferred, arrival.answer(bens.id))
        assertEquals(IntakeAnswer.Take, arrival.answer(anns.id))
        // A writer the device cannot tell is left to the ordinary rules: it waits for its deviceAdd.
        assertEquals(IntakeAnswer.Wait, arrival.answer(unknown.id))
        assertEquals(IntakeAnswer.Deferred, arrival.answer(bensHeld.id))
        assertEquals(listOf(unknown.id), arrival.bundle.waiting.map { it.id })
        assertEquals(
            setOf(
                IntakeCharge(ann.id, IntakeKind.Entries, 1_100),
                IntakeCharge(account.host, IntakeKind.Entries, 1_100),
            ),
            arrival.intake.charges.toSet(),
        )
        // Without it put off, the same arrival takes Ben's entry and payload.
        val unshut = arrive(receiver, hostTwo, bundle)
        assertEquals(IntakeAnswer.Take, unshut.answer(bens.id))
        assertEquals(IntakeAnswer.Payload, unshut.answer(bensHeld.id))
    }

    // ------------------------------------------------------------------------ rule 10

    @Test
    fun `rule 10 answers count against the asker's person apart and an unknown asker is its own share`() {
        val limits = IntakeLimits(answers = 100, blobRanges = 1_000)
        val intake = Intake(questions(holdings(hostOne)), annOne.id, limits = limits)
        assertTrue(intake.answer(annOne.id, 50))
        assertFalse(intake.answer(annTwo.id, 60))
        // Answered no more that day, whatever is asked for: the rest of the share is used.
        assertFalse(intake.answer(annOne.id, 1))
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Answers, 100)), intake.charges)
        assertTrue(intake.answer(benOne.id, 100))
        assertTrue(intake.answer(hostTwo.id, Long.MAX_VALUE))
        assertNull(answersAgainst(StatementsHeld.of(holdings(hostOne)), hostTwo.id))
        // A device the receiver does not know is not exempt: it is a share of its own.
        val stranger = account.id()
        assertEquals(stranger, answersAgainst(StatementsHeld.of(holdings(hostOne)), stranger))
        assertTrue(intake.answer(stranger, 100))
        assertFalse(intake.answer(stranger, 1))
        // Ranges of a blob, range by range, against a limit of their own.
        assertTrue(intake.blobRange(benOne.id, 600))
        assertFalse(intake.blobRange(benOne.id, 600))
        assertTrue(intake.blobRange(benOne.id, 400))
        assertEquals(1_000L, intake.charges.single { it.kind == IntakeKind.BlobRanges }.bytes)
        assertEquals(268_435_456L, IntakeLimits().blobRanges)
    }

    // ------------------------------------------------------------------------ rule 11

    @Test
    fun `rule 11 a blob counts against the writer of an entry that counts and is read whatever the order`() {
        val anns = entryOf(annOne)
        val bens = entryOf(benOne)
        val blob = account.id()
        val receiver = holdings(hostOne, headers = listOf(anns, bens))
        val counts = HeaderFacts(readable = true, whole = true, verdict = EntryVerdict.Counts)
        val void = HeaderFacts(readable = true, whole = true, verdict = EntryVerdict.Void)
        val both = listOf(HeldHeader(anns, counts), HeldHeader(bens, counts))
        assertEquals(minOf(ann.id, ben.id), blobPerson(listed(receiver, blob, both), blob, 5_000uL))
        assertEquals(minOf(ann.id, ben.id), blobPerson(listed(receiver, blob, both.reversed()), blob, 5_000uL))
        // A void entry lists it for nobody.
        val lower = if (ann.id < ben.id) anns else bens
        val higher = if (ann.id < ben.id) bens else anns
        val voidLower = listOf(HeldHeader(lower, void), HeldHeader(higher, counts))
        val payer = blobPerson(listed(receiver, blob, voidLower), blob, 5_000uL)
        assertEquals(maxOf(ann.id, ben.id), payer)
        // An entry of a collection the device no longer reads lists it for nobody.
        val revoked = holdings(benOne, base + account.revoke(benGrant, emptyMap()), listOf(anns))
        assertNull(blobPerson(listed(revoked, blob, listOf(HeldHeader(anns, counts))), blob, 5_000uL))
        // None: fetched for nobody's share.
        val intake = Intake(questions(receiver), benOne.id)
        assertEquals(BlobIntake.NotListed, intake.blob(listed(receiver, blob, emptyList()), blob, 5_000))
        assertTrue(intake.charges.isEmpty())
    }

    @Test
    fun `rule 11 a blob is admitted whole or not at all`() {
        val anns = entryOf(annOne)
        val blob = account.id()
        val receiver = holdings(hostOne, headers = listOf(anns))
        val listing = listed(receiver, blob, listOf(HeldHeader(anns, HeaderFacts(true, true, EntryVerdict.Counts))))
        val intake = Intake(questions(receiver), benOne.id)
        assertEquals(BlobIntake.Fetch, intake.blob(listing, blob, 5_000))
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 5_000)), intake.charges)
        val full = Intake(questions(receiver), benOne.id, limits = IntakeLimits(entries = 4_999))
        assertEquals(BlobIntake.Deferred, full.blob(listing, blob, 5_000))
        assertTrue(full.charges.isEmpty())
        // From an active device of Ann's own, on a device of hers, it counts for nothing.
        val own = holdings(annOne, headers = listOf(anns))
        val ownListing = listed(own, blob, listOf(HeldHeader(anns, HeaderFacts(true, true, EntryVerdict.Counts))))
        val fromOwn = Intake(questions(own), annTwo.id, limits = IntakeLimits(entries = 1))
        assertEquals(BlobIntake.Fetch, fromOwn.blob(ownListing, blob, 5_000))
        assertTrue(fromOwn.charges.isEmpty())
    }

    @Test
    fun `only a writer listing the requested size can pay for growth`() {
        val small = entryOf(annOne)
        val large = entryOf(benOne)
        val blob = account.id()
        val receiver = holdings(hostOne, headers = listOf(small, large))
        val facts = HeaderFacts(readable = true, whole = true, verdict = EntryVerdict.Counts)
        val listing = object : GiveQuestions by questions(receiver) {
            override fun listing(
                blob: Id,
                size: ULong?,
            ): List<HeldHeader> = when (size) {
                16uL -> listOf(HeldHeader(small, facts))
                64uL -> listOf(HeldHeader(large, facts))
                null -> listOf(HeldHeader(small, facts), HeldHeader(large, facts))
                else -> emptyList()
            }
        }
        val intake = Intake(listing, annOne.id, limits = IntakeLimits(entries = 48))
        assertEquals(BlobIntake.Fetch, intake.blob(listing, blob, 16))
        assertEquals(BlobIntake.NotListed, intake.blob(listing, blob, 48, paid = 16))
        assertEquals(BlobIntake.Fetch, intake.blob(listing, blob, 64, paid = 16))
        assertEquals(
            listOf(IntakeCharge(ann.id, IntakeKind.Entries, 16), IntakeCharge(ben.id, IntakeKind.Entries, 48)),
            intake.charges,
        )
    }

    private fun listed(
        holdings: Holdings,
        listed: Id,
        listing: List<HeldHeader>,
    ): GiveQuestions {
        val base = questions(holdings)
        return object : GiveQuestions by base {
            override fun listing(
                blob: Id,
                size: ULong?,
            ): List<HeldHeader> = if (blob == listed && size == 5_000uL) listing else emptyList()
        }
    }

    // ------------------------------------------------------------------------ rule 12

    @Test
    fun `rule 12 sizes are above zero and given amounts and limits not below zero sums saturate`() {
        assertFailsWith<IllegalArgumentException> { ArrivedSizes(headers = mapOf(account.id() to 0L)) }
        assertFailsWith<IllegalArgumentException> { ArrivedSizes(payloads = mapOf(account.id() to -1L)) }
        assertFailsWith<IllegalArgumentException> { IntakeLimits(entries = -1) }
        assertFailsWith<IllegalArgumentException> { IntakeLimits(hostStatements = -1) }
        assertFailsWith<IllegalArgumentException> { used(ann.id, IntakeKind.Entries, -1) }
        val intake = Intake(questions(holdings(hostOne)), benOne.id)
        assertFailsWith<IllegalArgumentException> { intake.answer(annOne.id, 0) }
        // A size missing is the caller's fault: it fails, and is not counted as zero.
        val entry = entryOf(annOne)
        val bundle = ArrivedBundle(entries = listOf(row(entry)))
        val receiver = questions(holdings(hostOne))
        val missing = Intake(receiver, benOne.id, bundle, ArrivedSizes(headers = mapOf(entry.id to 1L)))
        assertFailsWith<IllegalArgumentException> { takeBundle(receiver, benOne.id, bundle, missing) }
    }

    @Test
    fun `rule 12 sizes at the limit of the number type`() {
        val entry = entryOf(annOne)
        val bundle = ArrivedBundle(entries = listOf(row(entry)))
        val huge = ArrivedSizes(
            headers = mapOf(entry.id to Long.MAX_VALUE),
            payloads = mapOf(entry.id to Long.MAX_VALUE),
        )
        val receiver = questions(holdings(hostOne))
        // Their sum saturates: over any share but one of the largest.
        val over = Intake(receiver, benOne.id, bundle, huge)
        assertEquals(IntakeAnswer.Deferred, takeBundle(receiver, benOne.id, bundle, over).objects.single().answer)
        assertTrue(over.charges.isEmpty())
        val widest = IntakeLimits(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE)
        val fits = Intake(receiver, benOne.id, bundle, huge, limits = widest)
        assertEquals(IntakeAnswer.Take, takeBundle(receiver, benOne.id, bundle, fits).objects.single().answer)
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, Long.MAX_VALUE)), fits.charges)
        assertEquals(0L, fits.left(ann.id, IntakeKind.Entries))
        // Two headers refused: the sender's sum saturates and does not wrap.
        val held = holdings(hostOne, headers = listOf(entry))
        val strays = listOf(entryOf(annOne), entryOf(annOne))
        val twice = ArrivedBundle(entries = listOf(row(entry, strays)))
        val hugeStrays = huge.copy(headers = huge.headers + strays.associate { it.id to Long.MAX_VALUE })
        val dup = Intake(questions(held), benOne.id, twice, hugeStrays)
        takeBundle(questions(held), benOne.id, twice, dup)
        assertEquals(listOf(IntakeCharge(ben.id, IntakeKind.Entries, Long.MAX_VALUE)), dup.charges)
        assertEquals(setOf(IntakeKind.Entries), dup.senderSpent)
        // Used amounts that saturate, and a limit of zero.
        val usedUp = IntakeUsed(
            listOf(
                IntakeCharge(ann.id, IntakeKind.Entries, Long.MAX_VALUE),
                IntakeCharge(ann.id, IntakeKind.Entries, 5),
            ),
        )
        val saturated = Intake(questions(held), benOne.id, used = usedUp, limits = widest)
        assertEquals(0L, saturated.left(ann.id, IntakeKind.Entries))
        val zero = arrive(holdings(hostOne), benOne, bundle, IntakeLimits(entries = 0))
        assertEquals(IntakeAnswer.Deferred, zero.bundle.objects.single().answer)
        val exact = arrive(holdings(hostOne), benOne, bundle, IntakeLimits(entries = 1_100))
        assertEquals(IntakeAnswer.Take, exact.bundle.objects.single().answer)
    }

    // ------------------------------------------------------------------------ rule 13

    /** What a test of rule 13 compares: every answer of the taking code, as text. */
    private fun answersOf(arrival: Arrival): String {
        val statements = arrival.statements
        val bundle = arrival.bundle
        return listOf(
            "s=" + statements.answers.values.joinToString(","),
            "w=" + statements.waiting.size,
            "d=" + statements.deferred.size,
            "t=" + statements.taken.size + "/" + statements.dropped.size + "/" + statements.keptBeside.size + "/" +
                statements.foundVoid.size,
            "o=" + bundle.objects.joinToString(",") {
                "${it.kind}:${it.answer}:${it.heldAs}:${it.payload}:${it.waitsFor.size}"
            },
            "m=" + bundle.missing.values.sumOf { it.size },
            "c=" + bundle.change.headers.size + "/" + bundle.change.payloads.size,
            "k=" + bundle.keptBeside.size,
        ).joinToString(" ")
    }

    /** The arrivals rule 13 is pinned on: each kind of answer of the taking code. */
    private fun pinnedArrivals(share: (Holdings, DeviceAdd, ArrivedBundle) -> IntakeShare): List<String> {
        val pinned = TestAccount(AccountType.Shareable)
        val family = pinned.create()
        val anna = pinned.personAdd()
        val bert = pinned.personAdd()
        val dan = pinned.personAdd()
        val annaGrant = pinned.grant(family, anna.id, GrantLevel.Edit)
        val bertGrant = pinned.grant(family, bert.id, GrantLevel.Edit)
        val danGrant = pinned.grant(family, dan.id, GrantLevel.Edit)
        val hostA = pinned.deviceAdd(pinned.host)
        val hostB = pinned.deviceAdd(pinned.host)
        val annaA = pinned.deviceAdd(anna.id)
        val annaB = pinned.deviceAdd(anna.id)
        val bertA = pinned.deviceAdd(bert.id)
        val danA = pinned.deviceAdd(dan.id)
        val statements = listOf(
            family.create, anna, bert, dan, annaGrant, bertGrant, danGrant, hostA, hostB, annaA, annaB, bertA, danA,
        )
        fun entry(
            device: DeviceAdd,
            prev: EntryHeader? = null,
            replaces: Set<EntryHeader> = emptySet(),
        ): EntryHeader {
            val auth = when (device.by) {
                anna.id -> annaGrant.id
                bert.id -> bertGrant.id
                dan.id -> danGrant.id
                else -> family.id
            }
            return pinned.entry(device, family, pinned.id(), prev = prev, replaces = replaces, auth = auth)
        }
        val one = entry(annaA)
        val two = entry(annaA, prev = one, replaces = setOf(one))
        val annaC = pinned.deviceAdd(anna.id)
        val stranger = pinned.deviceAdd(pinned.host)
        val bertsHeld = entry(bertA)
        val stray = entry(bertA)
        val carl = pinned.personAdd()
        val carlA = pinned.deviceAdd(carl.id)
        val forgedGrant = forged(pinned.grant(family, bert.id, GrantLevel.View), bert.id)
        val danRemoved = PersonRemove(pinned.base(pinned.id()), dan.id, emptySet(), emptyMap(), KeysPart.Empty)
        val danB = pinned.deviceAdd(dan.id)
        val named = entry(hostB)
        val naming = entry(annaB, replaces = setOf(named))
        val bundles = listOf(
            ArrivedBundle(
                statements = listOf(pinned.deviceRemove(bertA, lost = false), carlA, forgedGrant, annaA),
                entries = listOf(
                    row(two),
                    row(one, listOf(stray)),
                    row(entry(annaC), deviceAdd = annaC),
                    row(naming, listOf(named)),
                    row(two),
                ),
                payloads = listOf(bertsHeld.id, one.id),
            ),
            ArrivedBundle(
                removals = mapOf(pinned.host to listOf(pinned.id())),
                entries = listOf(row(entry(stranger)), row(bertsHeld)),
                payloads = listOf(bertsHeld.id),
            ),
            ArrivedBundle(entries = listOf(row(bertsHeld), row(entry(stranger)), row(bertsHeld))),
            ArrivedBundle(statements = listOf(danRemoved), entries = listOf(row(entry(danB), deviceAdd = danB))),
        )
        val receiver = pinned.holdings(pinned.host, hostA, statements, listOf(bertsHeld)).let {
            it.copy(payloads = it.payloads - bertsHeld.id)
        }
        return listOf(hostB, bertA, annaB).flatMap { giver ->
            bundles.map { bundle -> answersOf(arrive(receiver, giver, bundle, share(receiver, giver, bundle))) }
        }
    }

    @Test
    fun `rule 13 pinned the answers written down before the intake`() {
        val widest = IntakeLimits(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE)
        val unlimited = pinnedArrivals { _, _, _ -> IntakeShare.Unlimited }
        val counted = pinnedArrivals { receiver, giver, bundle ->
            Intake(questions(receiver), giver.id, bundle, sizes(bundle), limits = widest)
        }
        // Written down from the taking code as it answered before the intake was built.
        val pinned = listOf(
            "s=Take,Wait,Refuse,Have,Take w=1 d=0 t=2/0/0/0 o=Entry:Have:null:false:0,Entry:Take:Entry:true:0," +
                "Named:Refuse:null:false:0,Entry:Take:Entry:true:0,Entry:Take:Entry:true:0,Named:Take:ById:false:0," +
                "Entry:Take:Entry:true:0,Payload:Payload:null:true:0,Payload:Have:null:false:0 m=0 c=5/5 k=0",
            "s= w=0 d=0 t=0/0/0/0 o=Entry:WaitsForRemovals:null:false:1,Entry:WaitsForRemovals:null:false:1," +
                "Payload:WaitsForRemovals:null:false:1 m=1 c=0/0 k=0",
            "s= w=0 d=0 t=0/0/0/0 o=Entry:Payload:null:true:0,Entry:Wait:null:false:2,Entry:Have:null:false:0 " +
                "m=0 c=0/1 k=0",
            "s=Take,Void w=0 d=0 t=1/1/0/2 o=Entry:Wait:null:false:2 m=0 c=0/0 k=0",
        )
        val expected = List(3) { pinned }.flatten()
        assertEquals(expected, unlimited)
        // An intake that admits every byte answers the same, but for the copies: a part judged where it
        // first came, a later copy of it stored nowhere.
        val copies = listOf(
            "s=Take,Wait,Refuse,Have,Take w=1 d=0 t=2/0/0/0 o=Entry:Take:Entry:true:0,Entry:Take:Entry:true:0," +
                "Named:Refuse:null:false:0,Entry:Take:Entry:true:0,Entry:Take:Entry:true:0,Named:Take:ById:false:0," +
                "Entry:Copy:null:false:0,Payload:Payload:null:true:0,Payload:Copy:null:false:0 m=0 c=5/5 k=0",
            "s= w=0 d=0 t=0/0/0/0 o=Entry:WaitsForRemovals:null:false:1,Entry:WaitsForRemovals:null:false:1," +
                "Payload:Copy:null:false:0 m=1 c=0/0 k=0",
            "s= w=0 d=0 t=0/0/0/0 o=Entry:Payload:null:true:0,Entry:Wait:null:false:2,Entry:Copy:null:false:0 " +
                "m=0 c=0/1 k=0",
            "s=Take,Void w=0 d=0 t=1/1/0/2 o=Entry:Wait:null:false:2 m=0 c=0/0 k=0",
        )
        assertEquals(List(3) { copies }.flatten(), counted)
    }

    @Test
    fun `rule 13 within one call the count runs on`() {
        val one = entryOf(annOne)
        val two = entryOf(annOne, prev = one, replaces = setOf(one))
        val three = entryOf(annOne, prev = two, replaces = setOf(two))
        val bens = entryOf(benOne)
        val bundle = ArrivedBundle(entries = listOf(row(one), row(two), row(bens), row(three)))
        val limited = arrive(holdings(hostOne), hostTwo, bundle, IntakeLimits(entries = 2_500))
        assertEquals(
            listOf(IntakeAnswer.Take, IntakeAnswer.Take, IntakeAnswer.Take, IntakeAnswer.Deferred),
            limited.bundle.objects.map { it.answer },
        )
        assertEquals(2_200L, limited.charge(ann.id, IntakeKind.Entries))
        assertEquals(1_100L, limited.charge(ben.id, IntakeKind.Entries))
        // From what the app's table says: 1,000 used leaves room for one; the third waits for the second.
        val anns = used(ann.id, IntakeKind.Entries, 1_000)
        val later = arrive(holdings(hostOne), hostTwo, bundle, IntakeLimits(entries = 2_500), anns)
        assertEquals(
            listOf(IntakeAnswer.Take, IntakeAnswer.Deferred, IntakeAnswer.Take, IntakeAnswer.Deferred),
            later.bundle.objects.map { it.answer },
        )
        assertEquals(1_100L, later.charge(ann.id, IntakeKind.Entries))
    }

    // ------------------------------------------------------------------------ charging the sender and writer

    @Test
    fun `a forged statement of the host's takes none of the host's room`() {
        val forgedGrant = forged(account.grant(collection, ben.id, GrantLevel.View), ben.id)
        val real = account.grant(collection, ann.id, GrantLevel.View)
        val bundle = ArrivedBundle(statements = listOf(forgedGrant, real))
        val roomForOne = used(account.host, IntakeKind.Statements, HOST_STATEMENTS_PER_DAY - 50)
        val arrival = arrive(holdings(annOne), benOne, bundle, used = roomForOne)
        assertEquals(StatementAnswer.Refuse, arrival.statements.answers[forgedGrant.id])
        assertEquals(StatementAnswer.Take, arrival.statements.answers[real.id])
        assertEquals(50L, arrival.charge(account.host, IntakeKind.Statements))
        assertEquals(50L, arrival.charge(ben.id, IntakeKind.Statements))
    }

    @Test
    fun `a header that claims a device of the host counts against the sender`() {
        // Its signature is not the host device's, and its auth is one the receiver lacks: it waits.
        val claims = account.entry(hostOne, collection, account.id(), auth = account.id())
            .copy(signed = false)
        val bundle = ArrivedBundle(entries = listOf(row(claims)))
        val hosts = used(account.host, IntakeKind.Entries, ENTRIES_PER_DAY)
        val arrival = arrive(holdings(benOne), annTwo, bundle, used = hosts)
        assertEquals(IntakeAnswer.Wait, arrival.bundle.objects.single().answer)
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 1_100)), arrival.intake.charges)
    }

    @Test
    fun `with a named removal missing what is over its share is not handed to the app to store`() {
        val anns = entryOf(annOne)
        val hosts = entryOf(hostTwo)
        val bundle = ArrivedBundle(
            removals = mapOf(account.host to listOf(account.id())),
            entries = listOf(row(anns), row(hosts)),
        )
        val full = used(ann.id, IntakeKind.Entries, ENTRIES_PER_DAY)
        val arrival = arrive(holdings(hostOne), benOne, bundle, used = full)
        assertTrue(arrival.bundle.missing.isNotEmpty())
        assertEquals(IntakeAnswer.Deferred, arrival.answer(anns.id))
        assertEquals(IntakeAnswer.WaitsForRemovals, arrival.answer(hosts.id))
        assertEquals(listOf(hosts.id), arrival.bundle.waiting.map { it.id })
        assertEquals(1_100L, arrival.charge(account.host, IntakeKind.Entries))
        assertEquals(71L, arrival.charge(ben.id, IntakeKind.Entries))
    }

    @Test
    fun `a device of the receiver's person that was removed is not exempt`() {
        val own = entryOf(annTwo)
        val bundle = ArrivedBundle(entries = listOf(row(own)))
        val removed = holdings(annOne, base + account.deviceRemove(annTwo, lost = false))
        val arrival = arrive(removed, annTwo, bundle, IntakeLimits(entries = 1_099))
        assertEquals(IntakeAnswer.Deferred, arrival.bundle.objects.single().answer)
        val active = arrive(holdings(annOne), annTwo, bundle, IntakeLimits(entries = 1_099))
        assertEquals(IntakeAnswer.Take, active.bundle.objects.single().answer)
        assertTrue(active.intake.charges.isEmpty())
    }

    @Test
    fun `a header offered twice once refused and once with a payload that does not fit`() {
        val hosts = entryOf(hostTwo)
        val anns = entryOf(annTwo)
        // Ann's entry does not name the host's header: that copy is refused.
        val bundle = ArrivedBundle(entries = listOf(row(anns, listOf(hosts)), row(hosts)))
        val roomFor1099 = used(account.host, IntakeKind.Entries, ENTRIES_PER_DAY - 1_099)
        val arrival = arrive(holdings(hostOne), benOne, bundle, used = roomFor1099)
        val answers = arrival.bundle.objects
        // The refused one came first: it is the one judged, and the later row is a copy, stored nowhere.
        assertEquals(listOf(IntakeAnswer.Take, IntakeAnswer.Refuse, IntakeAnswer.Copy), answers.map { it.answer })
        assertEquals(ObjectTaken(hosts.id, ObjectKind.Entry, IntakeAnswer.Copy), answers.last())
        assertEquals(setOf(anns.id), arrival.bundle.change.headers)
        assertEquals(setOf(anns.id), arrival.bundle.change.payloads)
        assertEquals(1_100L, arrival.charge(ann.id, IntakeKind.Entries))
        // The refused one is the sender's; the copy, nobody's.
        assertEquals(100L, arrival.charge(ben.id, IntakeKind.Entries))
        assertEquals(0L, arrival.charge(account.host, IntakeKind.Entries))
    }

    @Test
    fun `a statement beside a header that is not its deviceAdd is not counted as its entry`() {
        val grant = account.grant(collection, ben.id, GrantLevel.View)
        val entry = entryOf(annOne)
        val arrival = arrive(holdings(hostOne), benOne, ArrivedBundle(entries = listOf(row(entry, deviceAdd = grant))))
        assertEquals(StatementAnswer.Take, arrival.statements.answers[grant.id])
        assertEquals(1_100L, arrival.charge(ann.id, IntakeKind.Entries))
        assertEquals(50L, arrival.charge(account.host, IntakeKind.Statements))
        assertEquals(0L, arrival.charge(ben.id, IntakeKind.Entries))
    }

    @Test
    fun `an attached deviceAdd held or a copy of one kept costs nobody`() {
        // Held already, beside three rows.
        val entries = List(3) { entryOf(annOne) }
        val held = ArrivedBundle(entries = entries.map { row(it, deviceAdd = annOne) })
        val arrival = arrive(holdings(hostOne), benOne, held)
        assertEquals(3_300L, arrival.charge(ann.id, IntakeKind.Entries))
        assertEquals(0L, arrival.charge(ben.id, IntakeKind.Entries))
        // New, beside three rows: kept once, with its headers; the other two copies are nobody's.
        val annThree = account.deviceAdd(ann.id)
        val first = entryOf(annThree)
        val second = entryOf(annThree, prev = first, replaces = setOf(first))
        val third = entryOf(annThree, prev = second, replaces = setOf(second))
        val fresh = ArrivedBundle(entries = listOf(first, second, third).map { row(it, deviceAdd = annThree) })
        val again = arrive(holdings(hostOne), benOne, fresh)
        assertTrue(again.bundle.objects.all { it.answer == IntakeAnswer.Take })
        assertEquals(3_300L, again.charge(ann.id, IntakeKind.Entries))
        assertEquals(50L, again.charge(ann.id, IntakeKind.Statements))
        assertEquals(0L, again.charge(ben.id, IntakeKind.Entries))
        // Refused beside two rows: its sender's, once.
        val refused = forged(account.grant(collection, ben.id, GrantLevel.View), ben.id)
        val beside = ArrivedBundle(entries = List(2) { row(entryOf(annOne), deviceAdd = refused) })
        val twice = arrive(holdings(hostOne), benOne, beside)
        assertEquals(StatementAnswer.Refuse, twice.statements.answers[refused.id])
        assertEquals(50L, twice.charge(ben.id, IntakeKind.Statements))
    }

    @Test
    fun `a refused deviceAdd beside a header of its own device is a statement of its sender's`() {
        val unsigned = account.deviceAdd(ann.id).copy(deviceSigned = false)
        val bundle = ArrivedBundle(entries = listOf(row(entryOf(unsigned), deviceAdd = unsigned)))
        val arrival = arrive(holdings(hostOne), benOne, bundle)
        assertEquals(StatementAnswer.Refuse, arrival.statements.answers[unsigned.id])
        assertEquals(50L, arrival.charge(ben.id, IntakeKind.Statements))
        assertEquals(0L, arrival.charge(ann.id, IntakeKind.Statements))
    }

    @Test
    fun `a writer known only from the bundle's statements is counted not made free`() {
        val benTwo = account.deviceAdd(ben.id)
        val entry = entryOf(benTwo)
        val bundle = ArrivedBundle(statements = listOf(benTwo), entries = listOf(row(entry)))
        // The sender belongs to the receiver's person. The bundle still identifies a separate writer.
        val arrival = arrive(holdings(annOne), annTwo, bundle)
        assertEquals(IntakeAnswer.Take, arrival.bundle.objects.single().answer)
        assertEquals(
            setOf(IntakeCharge(ben.id, IntakeKind.Statements, 50), IntakeCharge(ben.id, IntakeKind.Entries, 1_100)),
            arrival.intake.charges.toSet(),
        )
    }

    @Test
    fun `a void deviceAdd kept beside a header counts with the entries whichever came first`() {
        val dan = account.personAdd()
        val danGrant = account.grant(collection, dan.id, GrantLevel.Edit)
        val danOne = account.deviceAdd(dan.id)
        val danRemoved = PersonRemove(account.base(account.id()), dan.id, emptySet(), emptyMap(), KeysPart.Empty)
        val dans = account.entry(danOne, collection, account.id(), auth = danGrant.id)
        val held = base + listOf(dan, danGrant, danRemoved)
        // The header first: the deviceAdd comes alone, and is kept beside it.
        val holding = holdings(hostOne, held, headers = listOf(dans))
        val alone = ArrivedBundle(statements = listOf(danOne))
        val kept = arrive(holding, benOne, alone)
        assertEquals(StatementAnswer.Keep, kept.statements.answers[danOne.id])
        assertEquals(listOf(danOne.id), kept.statements.keptBeside.map { it.id })
        assertEquals(listOf(IntakeCharge(dan.id, IntakeKind.Entries, 50)), kept.intake.charges)
        // Dan's entries used up today: put off. His statements used up: kept.
        val noEntries = arrive(holding, benOne, alone, used = used(dan.id, IntakeKind.Entries, ENTRIES_PER_DAY))
        assertEquals(listOf<Statement>(danOne), noEntries.statements.deferred)
        assertTrue(noEntries.statements.keptBeside.isEmpty())
        assertTrue(noEntries.intake.charges.isEmpty())
        val noStatements = used(dan.id, IntakeKind.Statements, STATEMENTS_PER_DAY)
            .let { arrive(holding, benOne, alone, used = it) }
        assertEquals(listOf(danOne.id), noStatements.statements.keptBeside.map { it.id })
        assertEquals(listOf(IntakeCharge(dan.id, IntakeKind.Entries, 50)), noStatements.intake.charges)
        // The two in one arrival, the deviceAdd beside the header or apart from it: the same.
        val hosts = entryOf(hostTwo, replaces = setOf(dans))
        val beside = ArrivedBundle(
            entries = listOf(row(hosts).copy(named = listOf(ArrivedNamed(ArrivedHeader.Opened(dans), danOne)))),
        )
        val apart = ArrivedBundle(statements = listOf(danOne), entries = listOf(row(hosts, named = listOf(dans))))
        listOf(beside, apart).forEach { bundle ->
            val together = arrive(holdings(hostOne, held), benOne, bundle)
            assertEquals(listOf(danOne.id), together.bundle.keptBeside.map { it.id })
            assertEquals(100L + 50L, together.charge(dan.id, IntakeKind.Entries))
            assertEquals(0L, together.charge(dan.id, IntakeKind.Statements))
        }
    }

    @Test
    fun `a mailbox item goes by the same hooks from the device that signed it`() {
        val held = entryOf(annOne)
        val fresh = entryOf(benOne)
        val stray = entryOf(annOne)
        val bundle = ArrivedBundle(entries = listOf(row(held), row(fresh, listOf(stray))))
        val receiver = questions(holdings(hostOne, headers = listOf(held)))
        // What is held already is nobody's; what is refused, the signer's of the item: Ben's device, or Ann's.
        listOf(benOne to ben.id, annTwo to ann.id).forEach { (giver, person) ->
            val intake = Intake(receiver, giver.id, bundle, sizes(bundle))
            val item = takeItem(receiver, giver.id, bundle, share = intake)
            assertEquals(
                listOf(IntakeAnswer.Have, IntakeAnswer.Take, IntakeAnswer.Refuse),
                item.taken.objects.map { it.answer },
            )
            val expected = listOf(person to 100L, ben.id to 1_100L)
                .groupBy({ it.first }, { it.second })
                .map { (who, bytes) -> IntakeCharge(who, IntakeKind.Entries, bytes.sum()) }
            assertEquals(expected.toSet(), intake.charges.toSet())
        }
        // Ben's share used up: his entry is put off, and is not handed to the app to store.
        val full = Intake(receiver, annTwo.id, bundle, sizes(bundle), used(ben.id, IntakeKind.Entries, ENTRIES_PER_DAY))
        val item = takeItem(receiver, annTwo.id, bundle, share = full)
        val putOff = item.taken.objects.single { it.id == fresh.id }
        assertEquals(IntakeAnswer.Deferred, putOff.answer)
        assertTrue(putOff.parts.isEmpty())
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 100)), full.charges)
    }

    // ------------------------------------------------------------------------ duplicates and deferred work

    @Test
    fun `a refused copy of a header frees no room another copy holds`() {
        val annThree = account.deviceAdd(ann.id)
        val paired = entryOf(annThree)
        val other = entryOf(annOne)
        // The header takes 1,100 bytes of entries, the deviceAdd 50 of statements; 1,099 more are
        // left, less than another entry.
        val limits = IntakeLimits(entries = 1_100 + 1_099)
        val strayLast = ArrivedBundle(entries = listOf(row(paired, deviceAdd = annThree), row(other, listOf(paired))))
        val last = arrive(holdings(hostOne), benOne, strayLast, limits)
        assertEquals(
            listOf(IntakeAnswer.Take, IntakeAnswer.Deferred, IntakeAnswer.Refuse),
            last.bundle.objects.map { it.answer },
        )
        assertEquals(1_100L, last.charge(ann.id, IntakeKind.Entries))
        assertEquals(50L, last.charge(ann.id, IntakeKind.Statements))
        // The stray copy of a header judged before it is stored nowhere: nobody's.
        assertEquals(0L, last.charge(ben.id, IntakeKind.Entries))
        // The stray copy first: it is the one judged, refused, and the header's row is a copy, stored nowhere.
        val strayFirst = ArrivedBundle(entries = listOf(row(other, listOf(paired)), row(paired, deviceAdd = annThree)))
        val first = arrive(holdings(hostOne), benOne, strayFirst, limits)
        assertEquals(
            listOf(IntakeAnswer.Take, IntakeAnswer.Refuse, IntakeAnswer.Copy),
            first.bundle.objects.map { it.answer },
        )
        assertTrue(first.bundle.objects.last().parts.isEmpty())
        assertTrue(first.charge(ann.id, IntakeKind.Entries) <= limits.entries)
        assertEquals(setOf(other.id), first.bundle.change.headers)
    }

    @Test
    fun `a statement put off is not named for a row that waits beside its header`() {
        val grant = account.grant(collection, ann.id, GrantLevel.Edit)
        val underGrant = account.entry(annOne, collection, account.id(), auth = grant.id)
        val bundle = ArrivedBundle(entries = listOf(row(underGrant, deviceAdd = grant)))
        val hosts = used(account.host, IntakeKind.Statements, HOST_STATEMENTS_PER_DAY)
        val arrival = arrive(holdings(hostOne), benOne, bundle, used = hosts)
        assertEquals(listOf<Statement>(grant), arrival.statements.deferred)
        val waits = arrival.bundle.objects.single()
        assertTrue(waits.waitsFor.isNotEmpty())
        assertEquals(setOf(StoredPart.Header, StoredPart.Payload), waits.parts)
        // The header's own deviceAdd, where its signature is another device's: not a pair, and put off alone.
        val annThree = account.deviceAdd(ann.id)
        val signedElsewhere = entryOf(annThree).copy(signed = false)
        val alone = ArrivedBundle(entries = listOf(row(signedElsewhere, deviceAdd = annThree)))
        val anns = used(ann.id, IntakeKind.Statements, STATEMENTS_PER_DAY)
        val off = arrive(holdings(hostOne), benOne, alone, used = anns)
        assertEquals(listOf<Statement>(annThree), off.statements.deferred)
        val row = off.bundle.objects.single()
        assertTrue(row.waitsFor.isNotEmpty())
        assertFalse(StoredPart.DeviceAdd in row.parts)
    }

    @Test
    fun `what waits counts once against its writer and a row of another giver again the sender`() {
        val one = entryOf(annOne)
        val two = entryOf(annOne, prev = one, replaces = setOf(one))
        val twice = arrive(holdings(hostOne), benOne, ArrivedBundle(entries = listOf(row(two), row(two))))
        assertEquals(listOf(IntakeAnswer.Wait, IntakeAnswer.Copy), twice.bundle.objects.map { it.answer })
        assertEquals(setOf(StoredPart.Header, StoredPart.Payload), twice.bundle.objects.first().parts)
        assertEquals(1_100L, twice.charge(ann.id, IntakeKind.Entries))
        // The copy is stored nowhere: nobody's.
        assertEquals(0L, twice.charge(ben.id, IntakeKind.Entries))
        // It waits on the device already, in another giver's row: the writer pays nothing again, and
        // the row of this giver that stores it once more is the sender's.
        val waiting = setOf(IntakeObject.Header(two.id), IntakeObject.Payload(two.id))
        val again = arrive(holdings(hostOne), benOne, ArrivedBundle(entries = listOf(row(two))), waiting = waiting)
        assertEquals(IntakeAnswer.Wait, again.bundle.objects.single().answer)
        assertEquals(setOf(StoredPart.Header, StoredPart.Payload), again.bundle.objects.single().parts)
        assertEquals(0L, again.charge(ann.id, IntakeKind.Entries))
        assertEquals(1_100L, again.charge(ben.id, IntakeKind.Entries))
        // In this giver's own row: written again in its place, it stores nothing more, and is nobody's.
        val own = arrive(
            holdings(hostOne),
            benOne,
            ArrivedBundle(entries = listOf(row(two))),
            waiting = waiting,
            waitingRow = { _, _ -> WaitingRow(true, false, emptyMap()) },
        )
        assertEquals(IntakeAnswer.Wait, own.bundle.objects.single().answer)
        assertTrue(own.intake.charges.isEmpty())
        // And taken now at no new cost, once its earlier entry is held.
        val now = holdings(hostOne, headers = listOf(one))
        val taken = arrive(now, benOne, ArrivedBundle(entries = listOf(row(two))), waiting = waiting)
        assertEquals(IntakeAnswer.Take, taken.bundle.objects.single().answer)
        assertTrue(taken.intake.charges.isEmpty())
        // A part of it the row lacked is fresh: the payload, where only the header waited.
        val headerOnly = arrive(
            holdings(hostOne),
            benOne,
            ArrivedBundle(entries = listOf(row(two))),
            waiting = waiting.take(1).toSet(),
        )
        assertEquals(1_000L, headerOnly.charge(ann.id, IntakeKind.Entries))
        assertEquals(100L, headerOnly.charge(ben.id, IntakeKind.Entries))
    }

    @Test
    fun `only the first waiting header gets the void companion at the writer's expense`() {
        val dan = account.personAdd()
        val grant = account.grant(collection, dan.id, GrantLevel.Edit)
        val device = account.deviceAdd(dan.id)
        val removed = PersonRemove(account.base(account.id()), dan.id, emptySet(), emptyMap(), KeysPart.Empty)
        val receiver = holdings(hostOne, base + listOf(dan, grant, removed))
        val rows = List(2) {
            val header = account.entry(device, collection, account.id(), auth = grant.id)
            row(header, deviceAdd = device).copy(withPayload = false)
        }
        val bundle = ArrivedBundle(removals = mapOf(account.host to listOf(account.id())), entries = rows)
        // One signer and one removal cost 71 encoded bytes per row. The second companion costs 50 more.
        val exact = arrive(receiver, benOne, bundle, used = used(ben.id, IntakeKind.Entries, ENTRIES_PER_DAY - 192))
        assertEquals(2, exact.bundle.waiting.size)
        assertTrue(exact.bundle.waiting.all { StoredPart.DeviceAdd in it.parts })
        assertEquals(192L, exact.charge(ben.id, IntakeKind.Entries))
        assertEquals(250L, exact.charge(dan.id, IntakeKind.Entries))
        val short = arrive(receiver, benOne, bundle, used = used(ben.id, IntakeKind.Entries, ENTRIES_PER_DAY - 191))
        assertEquals(IntakeAnswer.Deferred, short.answer(rows.last().header.id))
        assertEquals(71L, short.charge(ben.id, IntakeKind.Entries))
        assertEquals(150L, short.charge(dan.id, IntakeKind.Entries))
        val neither = arrive(receiver, benOne, bundle, used = used(ben.id, IntakeKind.Entries, ENTRIES_PER_DAY - 70))
        assertTrue(neither.bundle.objects.all { it.answer == IntakeAnswer.Deferred })
        assertTrue(neither.intake.charges.isEmpty())
    }

    @Test
    fun `rewriting an existing wait can add a void companion without charging the header twice`() {
        val dan = account.personAdd()
        val grant = account.grant(collection, dan.id, GrantLevel.Edit)
        val device = account.deviceAdd(dan.id)
        val removed = PersonRemove(account.base(account.id()), dan.id, emptySet(), emptyMap(), KeysPart.Empty)
        val receiver = holdings(hostOne, base + listOf(dan, grant, removed))
        val header = account.entry(device, collection, account.id(), auth = grant.id)
        val bundle = ArrivedBundle(
            removals = mapOf(account.host to listOf(account.id())),
            entries = listOf(row(header, deviceAdd = device).copy(withPayload = false)),
        )
        fun rewrite(limit: Long) = arrive(
            receiver,
            benOne,
            bundle,
            IntakeLimits(entries = limit),
            waiting = setOf(IntakeObject.Header(header.id)),
            waitingRow = { _, _ -> WaitingRow(false, false, bundle.removals) },
        )
        val fit = rewrite(50)
        assertTrue(StoredPart.DeviceAdd in fit.bundle.waiting.single().parts)
        assertEquals(listOf(IntakeCharge(dan.id, IntakeKind.Entries, 50)), fit.intake.charges)
        val short = rewrite(49)
        assertEquals(IntakeAnswer.Deferred, short.answer(header.id))
        assertTrue(short.intake.charges.isEmpty())
    }

    @Test
    fun `each waiting row pays for its dependency list even when the sender is the writer`() {
        val bundle = ArrivedBundle(
            removals = mapOf(account.host to List(3) { account.id() }),
            entries = List(2) { row(entryOf(annOne)).copy(withPayload = false) },
        )
        val exact = arrive(holdings(hostOne), annOne, bundle, IntakeLimits(entries = 478))
        assertEquals(2, exact.bundle.waiting.size)
        assertEquals(478L, exact.charge(ann.id, IntakeKind.Entries))
        val short = arrive(holdings(hostOne), annOne, bundle, IntakeLimits(entries = 477))
        assertEquals(1, short.bundle.waiting.size)
        assertEquals(IntakeAnswer.Deferred, short.answer(bundle.entries.last().header.id))
        assertEquals(239L, short.charge(ann.id, IntakeKind.Entries))
        assertTrue(short.intake.senderSpent.isEmpty())
    }

    @Test
    fun `a second giver cannot copy three days of waits into one day's share`() {
        val rows = List(3) { row(entryOf(annOne, prev = entryOf(annOne))) }
        val waiting = rows.flatMap {
            listOf(IntakeObject.Header(it.header.id), IntakeObject.Payload(it.header.id))
        }.toSet()
        fun copy(limit: Long) = arrive(
            holdings(hostOne),
            benOne,
            ArrivedBundle(entries = rows),
            IntakeLimits(entries = limit),
            waiting = waiting,
        )
        val exact = copy(1_100)
        assertEquals(
            listOf(IntakeAnswer.Wait, IntakeAnswer.Deferred, IntakeAnswer.Deferred),
            exact.bundle.objects.map { it.answer },
        )
        assertEquals(1_100L, exact.charge(ben.id, IntakeKind.Entries))
        assertEquals(0L, exact.charge(ann.id, IntakeKind.Entries))
        assertTrue(exact.intake.senderSpent.isEmpty())
        val short = copy(1_099)
        assertTrue(short.bundle.objects.all { it.answer == IntakeAnswer.Deferred && it.parts.isEmpty() })
        assertTrue(short.intake.charges.isEmpty())
    }

    @Test
    fun `a held header copied for an erased payload is admitted with it in either order`() {
        val erased = entryOf(annOne)
        val fresh = entryOf(hostTwo)
        val receiver = holdings(hostOne, headers = listOf(erased)).copy(
            payloads = emptySet(),
            erased = setOf(erased.id),
        )
        val rows = listOf(row(erased), row(fresh))
        for (order in listOf(rows, rows.reversed())) {
            fun attempt(left: Long) = arrive(
                receiver,
                benOne,
                ArrivedBundle(entries = order),
                used = used(ben.id, IntakeKind.Entries, ENTRIES_PER_DAY - left),
            )
            val short = attempt(99)
            assertEquals(IntakeAnswer.Deferred, short.answer(erased.id))
            assertEquals(0L, short.charge(ann.id, IntakeKind.Entries))
            assertEquals(0L, short.charge(ben.id, IntakeKind.Entries))
            val fit = attempt(100)
            assertEquals(IntakeAnswer.Wait, fit.answer(erased.id))
            assertEquals(1_000L, fit.charge(ann.id, IntakeKind.Entries))
            assertEquals(100L, fit.charge(ben.id, IntakeKind.Entries))
        }
    }

    @Test
    fun `a named header needs its own copy even when the same giver has an entry row`() {
        val named = entryOf(annOne)
        val naming = entryOf(hostTwo, replaces = setOf(named))
        val removals = mapOf(account.host to listOf(account.id()))
        val bundle = ArrivedBundle(removals = removals, entries = listOf(row(naming, named = listOf(named))))
        fun attempt(room: Long) = arrive(
            holdings(hostOne),
            benOne,
            bundle,
            used = used(ben.id, IntakeKind.Entries, ENTRIES_PER_DAY - room),
            waiting = setOf(IntakeObject.Header(named.id)),
            waitingRow = { kind, id ->
                WaitingRow(false, false, removals).takeIf { kind == ObjectKind.Entry && id == named.id }
            },
        )
        // Two dependency lists, one additional header.
        val exact = attempt(242)
        assertEquals(2, exact.bundle.waiting.size)
        assertEquals(242L, exact.charge(ben.id, IntakeKind.Entries))
        assertEquals(0L, exact.charge(ann.id, IntakeKind.Entries))
        val short = attempt(241)
        assertEquals(IntakeAnswer.Deferred, short.answer(named.id))
        assertEquals(71L, short.charge(ben.id, IntakeKind.Entries))
    }

    @Test
    fun `growing a removal list from 23 to 24 ids includes the wider CBOR head`() {
        val row = row(entryOf(annOne)).copy(withPayload = false)
        val ids = List(24) { account.id() }
        val bundle = ArrivedBundle(removals = mapOf(account.host to ids), entries = listOf(row))
        fun attempt(room: Long) = arrive(
            holdings(hostOne),
            benOne,
            bundle,
            IntakeLimits(entries = room),
            waiting = setOf(IntakeObject.Header(row.header.id)),
            waitingRow = { _, _ -> WaitingRow(false, false, mapOf(account.host to ids.dropLast(1))) },
        )
        val exact = attempt(35)
        assertEquals(1, exact.bundle.waiting.size)
        assertEquals(35L, exact.charge(ben.id, IntakeKind.Entries))
        val short = attempt(34)
        assertEquals(IntakeAnswer.Deferred, short.answer(row.header.id))
        assertTrue(short.intake.charges.isEmpty())
    }

    @Test
    fun `with a removal missing what the device holds is nobody's and not the writer's`() {
        val anns = entryOf(annOne)
        val receiver = holdings(hostOne, headers = listOf(anns))
        val bundle = ArrivedBundle(removals = mapOf(account.host to listOf(account.id())), entries = listOf(row(anns)))
        val full = used(ann.id, IntakeKind.Entries, ENTRIES_PER_DAY)
        val arrival = arrive(receiver, benOne, bundle, used = full)
        val answer = arrival.bundle.objects.single()
        assertEquals(IntakeAnswer.WaitsForRemovals, answer.answer)
        // All of it is here: nothing of it is stored again, and nobody is counted.
        assertTrue(answer.parts.isEmpty())
        assertTrue(arrival.intake.charges.isEmpty())
    }

    @Test
    fun `a pair counts against the entry naming its header and a void id recorded denies no bytes`() {
        val carl = account.personAdd()
        val carlOne = account.deviceAdd(carl.id)
        val carls = entryOf(carlOne)
        val naming = entryOf(annOne, replaces = setOf(carls))
        val named = listOf(ArrivedNamed(ArrivedHeader.Opened(carls), carlOne))
        val bundle = ArrivedBundle(entries = listOf(row(naming).copy(named = named)))
        val arrival = arrive(holdings(hostOne), benOne, bundle)
        assertEquals(listOf<Statement>(carlOne), arrival.statements.waiting)
        assertEquals(1_100L + 100L, arrival.charge(ann.id, IntakeKind.Entries))
        assertEquals(50L, arrival.charge(ann.id, IntakeKind.Statements))
        assertEquals(0L, arrival.charge(ben.id, IntakeKind.Entries))
        // A void deviceAdd whose id the device recorded, beside a header now taken by id: its bytes are kept.
        val dan = account.personAdd()
        val danGrant = account.grant(collection, dan.id, GrantLevel.Edit)
        val danOne = account.deviceAdd(dan.id)
        val danRemoved = PersonRemove(account.base(account.id()), dan.id, emptySet(), emptyMap(), KeysPart.Empty)
        val dans = account.entry(danOne, collection, account.id(), auth = danGrant.id)
        val hosts = entryOf(hostTwo, replaces = setOf(dans))
        val receiver = holdings(hostOne, base + listOf(dan, danGrant, danRemoved))
            .let { it.copy(foundVoid = it.foundVoid + danOne.id) }
        val beside = listOf(ArrivedNamed(ArrivedHeader.Opened(dans), danOne))
        val void = ArrivedBundle(entries = listOf(row(hosts).copy(named = beside)))
        val unlimited = arrive(receiver, benOne, void, IntakeShare.Unlimited)
        assertEquals(listOf(danOne.id), unlimited.bundle.keptBeside.map { it.id })
        val counted = arrive(receiver, benOne, void)
        assertEquals(unlimited.bundle.objects.map { it.answer }, counted.bundle.objects.map { it.answer })
        assertEquals(listOf(danOne.id), counted.bundle.keptBeside.map { it.id })
        assertEquals(100L + 50L, counted.charge(dan.id, IntakeKind.Entries))
    }

    @Test
    fun `an erased payload does not wait where its writer's removal was put off`() {
        val bensHeld = entryOf(benOne)
        val receiver = holdings(hostOne, headers = listOf(bensHeld)).let {
            it.copy(payloads = it.payloads - bensHeld.id, erased = setOf(bensHeld.id))
        }
        val bundle = ArrivedBundle(
            statements = listOf(account.deviceRemove(benOne, lost = false)),
            entries = listOf(row(entryOf(annOne))),
            payloads = listOf(bensHeld.id),
        )
        val unshut = arrive(receiver, hostTwo, bundle)
        assertEquals(IntakeAnswer.Wait, unshut.answer(bensHeld.id))
        val shut = arrive(receiver, hostTwo, bundle, used = used(ben.id, IntakeKind.Statements, STATEMENTS_PER_DAY))
        assertEquals(IntakeAnswer.Deferred, shut.answer(bensHeld.id))
        assertTrue(shut.bundle.waiting.isEmpty())
    }

    @Test
    fun `a removal found void shuts nothing and is the sender's`() {
        val benRemoved = PersonRemove(account.base(account.id()), ben.id, emptySet(), emptyMap(), KeysPart.Empty)
        val receiver = holdings(hostOne, base + benRemoved)
        val removal = account.deviceRemove(benOne, lost = false)
        val stranger = entryOf(account.deviceAdd(account.host))
        val bundle = ArrivedBundle(statements = listOf(removal), entries = listOf(row(stranger)))
        val full = used(ben.id, IntakeKind.Statements, STATEMENTS_PER_DAY)
        val arrival = arrive(receiver, hostTwo, bundle, used = full)
        assertEquals(StatementAnswer.Void, arrival.statements.answers[removal.id])
        assertTrue(arrival.statements.deferred.isEmpty())
        assertEquals(IntakeAnswer.Wait, arrival.answer(stranger.id))
        assertEquals(50L, arrival.charge(account.host, IntakeKind.Statements))
        assertEquals(0L, arrival.charge(ben.id, IntakeKind.Statements))
    }

    @Test
    fun `a header asked for that its row does not name counts against the sender never the row's writer`() {
        val stranger = account.deviceAdd(account.host)
        val asked = entryOf(stranger)
        val hosts = entryOf(hostTwo)
        val bundle = ArrivedBundle(entries = listOf(row(hosts, listOf(asked))))
        val intake = Intake(questions(holdings(hostOne)), benOne.id, bundle, sizes(bundle))
        val taken = takeBundle(questions(holdings(hostOne)), benOne.id, bundle, intake, asked = setOf(asked.id))
        assertEquals(IntakeAnswer.Take, taken.objects.single { it.id == asked.id }.answer)
        // Its writer cannot be told and no entry names it: the sender's, not the host's whose row it came in.
        assertEquals(1_100L, intake.charges.filter { it.person == account.host }.sumOf { it.bytes })
        assertEquals(100L, intake.charges.filter { it.person == ben.id }.sumOf { it.bytes })
    }

    @Test
    fun `records - a refused box uses no first time an own record is free an empty one is sized`() {
        val records = checkedRecords(held = true)
        val intake = Intake(questions(holdings(annOne)), benOne.id)
        // Held, and refused, in one bundle: the forged box first. The held one is free the first time.
        intake.records(records.names, records.boxes)
        assertEquals(
            listOf(IntakeCharge(ben.id, IntakeKind.Statements, (records.stray.size + records.forged.size).toLong())),
            intake.charges,
        )
        // From an active device of the receiver's own person, a record of that person handed again is free.
        val box = BoxTaken(records.box, ann.id, RecordAnswer.Have)
        val own = Intake(questions(holdings(annOne)), annTwo.id)
        own.records(boxes = listOf(box, box))
        assertTrue(own.charges.isEmpty())
        // An empty record that does not read is the sender's, for at least a byte.
        val empty = Intake(questions(holdings(annOne)), benOne.id)
        empty.records(listOf(NameTaken(PublicBytes(ByteArray(0)), null, null, RecordAnswer.Refuse)))
        assertEquals(listOf(IntakeCharge(ben.id, IntakeKind.Statements, 1)), empty.charges)
    }

    // ------------------------------------------------------------------------ what the device has counts for nothing

    @Test
    fun `held 1 an entry in several rows counts once against its writer and its copies for nobody`() {
        val annThree = account.deviceAdd(ann.id)
        val named = List(3) { entryOf(hostTwo) }
        val entry = entryOf(annThree, replaces = named.toSet())
        // A giver sends an entry that names more headers than a row holds in several rows: the
        // header and the deviceAdd beside it again in each.
        val rows = named.map { header ->
            ArrivedEntry(
                header = ArrivedHeader.Opened(entry),
                withPayload = header == named.first(),
                deviceAdd = annThree,
                named = listOf(ArrivedNamed(ArrivedHeader.Opened(header))),
            )
        }
        val limits = IntakeLimits(statements = 50, entries = 1_100 + 300)
        val arrival = arrive(holdings(hostOne), benOne, ArrivedBundle(entries = rows), limits)
        assertEquals(IntakeAnswer.Take, arrival.bundle.objects.first().answer)
        assertTrue(named.all { arrival.answer(it.id) == IntakeAnswer.Take })
        assertEquals(1_100L, arrival.charge(ann.id, IntakeKind.Entries))
        assertEquals(50L, arrival.charge(ann.id, IntakeKind.Statements))
        assertEquals(300L, arrival.charge(account.host, IntakeKind.Entries))
        assertEquals(0L, arrival.charge(ben.id, IntakeKind.Entries))
        assertTrue(arrival.intake.senderSpent.isEmpty())
    }

    @Test
    fun `held 2 a named header in two mailbox items counts once against its writer`() {
        val hosts = entryOf(hostTwo)
        val first = entryOf(annOne, replaces = setOf(hosts))
        val second = entryOf(annTwo, replaces = setOf(hosts))
        val receiver = holdings(benOne)
        val one = ArrivedBundle(entries = listOf(row(first, listOf(hosts))))
        val intakeOne = Intake(questions(receiver), annOne.id, one, sizes(one))
        val itemOne = takeItem(questions(receiver), annOne.id, one, share = intakeOne)
        assertTrue(itemOne.taken.objects.all { it.answer == IntakeAnswer.Take })
        assertEquals(
            setOf(IntakeCharge(ann.id, IntakeKind.Entries, 1_100), IntakeCharge(account.host, IntakeKind.Entries, 100)),
            intakeOne.charges.toSet(),
        )
        // The second item needs it too, and brings it again: the device holds it now.
        val after = holdings(benOne, headers = listOf(first, hosts))
        val two = ArrivedBundle(entries = listOf(row(second, listOf(hosts))))
        val intakeTwo = Intake(questions(after), annTwo.id, two, sizes(two), limits = IntakeLimits(entries = 1_100))
        val itemTwo = takeItem(questions(after), annTwo.id, two, share = intakeTwo)
        assertEquals(listOf(IntakeAnswer.Take, IntakeAnswer.Have), itemTwo.taken.objects.map { it.answer })
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 1_100)), intakeTwo.charges)
        assertTrue(intakeTwo.senderSpent.isEmpty())
    }

    @Test
    fun `held 3 two givers handing the same entries count them once against their writer`() {
        val entries = List(3) { entryOf(annOne) }
        val bundle = ArrivedBundle(entries = entries.map { row(it, deviceAdd = annOne) })
        val limits = IntakeLimits(statements = 0, entries = 3_300)
        val fromBen = arrive(holdings(hostOne), benOne, bundle, limits)
        assertTrue(fromBen.bundle.objects.all { it.answer == IntakeAnswer.Take })
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Entries, 3_300)), fromBen.intake.charges)
        // The host's other device hands the same at the same time: the first arrival took them.
        val taken = holdings(hostOne, headers = entries)
        val used = IntakeUsed(fromBen.intake.charges)
        val fromHost = arrive(taken, hostTwo, bundle, limits, used)
        assertTrue(fromHost.bundle.objects.all { it.answer == IntakeAnswer.Have })
        assertTrue(fromHost.intake.charges.isEmpty())
        assertTrue(fromHost.intake.senderSpent.isEmpty())
        // From a guest's device too, whose share is nothing.
        val fromAnn = arrive(taken, annTwo, bundle, IntakeLimits(0, 0, 0, 0, 0), used)
        assertTrue(fromAnn.intake.charges.isEmpty())
        assertTrue(fromAnn.intake.senderSpent.isEmpty())
    }

    @Test
    fun `held 4 a statement held or recorded as void counts for nobody one found void now for the sender`() {
        val benRemoved = PersonRemove(account.base(account.id()), ben.id, emptySet(), emptyMap(), KeysPart.Empty)
        val benTwo = account.deviceAdd(ben.id)
        val removal = account.deviceRemove(benOne, lost = false)
        val held = base + benRemoved
        val bundle = ArrivedBundle(statements = listOf(annOne, benTwo, removal))
        // Recorded as void before: nobody's, with a share of nothing.
        val recorded = holdings(hostOne, held).let { it.copy(foundVoid = it.foundVoid + benTwo.id + removal.id) }
        val again = arrive(recorded, annTwo, bundle, IntakeLimits(0, 0, 0, 0, 0))
        assertEquals(StatementAnswer.Have, again.statements.answers[annOne.id])
        assertEquals(StatementAnswer.Void, again.statements.answers[benTwo.id])
        assertEquals(StatementAnswer.Void, again.statements.answers[removal.id])
        assertTrue(again.intake.charges.isEmpty())
        assertTrue(again.intake.senderSpent.isEmpty())
        // Found void on arrival: refused, the sender's, each once.
        val fresh = arrive(holdings(hostOne, held), annTwo, bundle)
        assertEquals(StatementAnswer.Void, fresh.statements.answers[benTwo.id])
        assertEquals(StatementAnswer.Void, fresh.statements.answers[removal.id])
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Statements, 100)), fresh.intake.charges)
    }

    @Test
    fun `a blob nothing lists is not fetched by the rule in a private account too`() {
        val private = TestAccount(AccountType.Private)
        val created = private.create()
        val one = private.deviceAdd(private.host)
        val two = private.deviceAdd(private.host)
        val receiver = private.holdings(private.host, one, listOf(created.create, one, two), emptyList())
        val intake = Intake(questions(receiver), two.id)
        assertEquals(BlobIntake.NotListed, intake.blob(questions(receiver), private.id(), 5_000))
    }
}
