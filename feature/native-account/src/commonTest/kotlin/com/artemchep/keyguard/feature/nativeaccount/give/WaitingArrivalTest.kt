package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecordFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.changeBody
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.item
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An object this build cannot read waits. It is not stored
 * and not refused, and counts against nobody: the app reads its bytes as `Read.Waits` and leaves
 * it out of the arrival it types, and the module judges the rest, what names it by the ordinary
 * rules. A name record or a recovery box that waits is answered so ([RecordAnswer.Waits]).
 */
class WaitingArrivalTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val ann = account.personAdd()
    private val annGrant = account.grant(collection, ann.id, GrantLevel.Edit)
    private val hostOne = account.deviceAdd(account.host)
    private val annOne = account.deviceAdd(ann.id)
    private val base = listOf(collection.create, ann, annGrant, hostOne, annOne)
    private val receiver: Holdings = account.holdings(account.host, hostOne, base, emptyList())

    private fun entry(prev: EntryHeader? = null) =
        account.entry(annOne, collection, account.id(), prev = prev, auth = annGrant.id)

    private fun row(
        header: EntryHeader,
        withPayload: Boolean = true,
    ) = ArrivedEntry(ArrivedHeader.Opened(header), withPayload)

    /** As the app types an arrival: what waits is left out, with what came with it. */
    private val taken = entry()
    private val waitsHeader = entry(prev = taken)
    private val behind = entry(prev = waitsHeader)
    private val payloadWaits = entry()
    private val second = account.deviceAdd(ann.id)
    private val arrival = ArrivedBundle(
        statements = listOf(second),
        entries = listOf(row(taken), row(behind), row(payloadWaits, withPayload = false)),
    )
    private val sizes = ArrivedSizes(
        statements = mapOf(second.id to 50L),
        headers = listOf(taken, behind, payloadWaits).associate { it.id to 100L },
        payloads = listOf(taken, behind).associate { it.id to 1_000L },
    )

    private fun charged(intake: Intake): Long = intake.charges.sumOf { it.bytes }

    @Test
    fun `an arrival in which some rows wait - the rest is taken the waiting one counted against nobody`() {
        val intake = Intake(MemoryGiveQuestions.of(receiver), annOne.id, arrival, sizes)
        val statements = takeStatements(MemoryGiveQuestions.of(receiver), arrival.allStatements, intake)
        assertEquals(StatementAnswer.Take, statements.answers[second.id])
        val after = receiver.copy(statements = statements.statements.statements)
        val bundle = takeBundle(MemoryGiveQuestions.of(after), annOne.id, arrival, intake)
        val byId = bundle.objects.associateBy { it.id }
        assertEquals(IntakeAnswer.Take, byId.getValue(taken.id).answer)
        // What names the one that waits waits by the ordinary rule: for its `prev`.
        assertEquals(IntakeAnswer.Wait, byId.getValue(behind.id).answer)
        assertTrue(WaitsFor.Header(waitsHeader.id) in byId.getValue(behind.id).waitsFor)
        // A payload that waits is not held: the header is taken without it.
        assertEquals(IntakeAnswer.Take, byId.getValue(payloadWaits.id).answer)
        assertEquals(false, byId.getValue(payloadWaits.id).payload)
        assertEquals(setOf(StoredPart.Header), byId.getValue(payloadWaits.id).parts)
        assertTrue(waitsHeader.id !in byId)
        // Only what came and is kept is counted: 50 + 3 × 100 + 2 × 1,000, nothing of what waits.
        assertEquals(2_350L, charged(intake))
        assertTrue(intake.senderSpent.isEmpty())

        // The same in a mailbox item of format 1.
        val itemIntake = Intake(MemoryGiveQuestions.of(receiver), annOne.id, arrival, sizes)
        takeStatements(MemoryGiveQuestions.of(receiver), arrival.allStatements, itemIntake)
        val item = takeItem(MemoryGiveQuestions.of(after), annOne.id, arrival, share = itemIntake)
        assertEquals(bundle.objects.map { it.id to it.answer }, item.taken.objects.map { it.id to it.answer })
        assertEquals(2_350L, charged(itemIntake))
    }

    @Test
    fun `a name record or a recovery box that waits is not refused and counts against nobody`() {
        val fixture = CodecFixture()
        val records = NameRecords(fixture.primitives)
        val kit = RecoveryKit(fixture.primitives)
        val name = records.write(NameRecordFields(PublicBytes(bytes(1, 16)), "Host"))
        val genesis = fixture.statements.read(
            fixture.statements.write(
                StatementFields(
                    StatementCommon(null, null, 1u, emptyList()),
                    GenesisFields(
                        type = AccountType.Shareable,
                        signKey = fixture.personSignKey,
                        sealKey = fixture.sealing.publicKey,
                        name = records.read(name).ok().id,
                        version = 1u,
                        kit = kit.commitment(bytes(7, 32)),
                        pqSignKey = fixture.personPqSignKey,
                    ),
                ),
                fixture.person,
            ),
        ).ok()
        val map = item(name) as CborMap
        val waitingName = PublicBytes(encodeCbor(CborMap(map.entries + (4uL to CborUInt(1u)))))
        val box = kit.writeBox(
            genesis.id,
            genesis.id,
            bytes(7, 32),
            PersonSecrets(fixture.personSeed.copyOf(), fixture.sealingSecret.copyOf()),
            fixture.person,
        )
        val laterBox = PublicBytes(changeBody(box) { it[1uL] = CborUInt(2u) })
        val neededBox = PublicBytes(changeBody(box) { it[6uL] = CborUInt(1u) })
        val junk = PublicBytes(encodeCbor(CborList(listOf(CborBytes(ByteArray(3))))))
        val take = TakeRecords(fixture.primitives)
        val names = take.names(listOf(waitingName, junk), listOf(genesis)) { false }
        assertEquals(listOf(RecordAnswer.Waits, RecordAnswer.Refuse), names.map { it.answer })
        val boxes = take.boxes(listOf(laterBox, neededBox, junk), genesis.id, listOf(genesis)) { false }
        assertEquals(listOf(RecordAnswer.Waits, RecordAnswer.Waits, RecordAnswer.Refuse), boxes.map { it.answer })

        // The intake keeps none of them, and counts only what was refused, against the sender.
        val intake = Intake(MemoryGiveQuestions.of(receiver), annOne.id)
        val counted = intake.records(names, boxes)
        assertTrue(counted.kept.isEmpty() && counted.keptBoxes.isEmpty())
        assertEquals(listOf(IntakeCharge(ann.id, IntakeKind.Statements, 2L * junk.size)), intake.charges)
    }
}
