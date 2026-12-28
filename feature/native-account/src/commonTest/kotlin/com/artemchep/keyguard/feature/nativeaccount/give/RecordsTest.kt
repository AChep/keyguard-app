package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecordFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.id
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.session.Session
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Name records and recovery boxes, handed and taken. */
class RecordsTest {
    private val account = TestAccount(AccountType.Shareable)
    private val shared = account.create()
    private val alone = account.create()
    private val guest = account.personAdd()
    private val other = account.personAdd()
    private val statements = listOf(
        shared.create,
        alone.create,
        guest,
        other,
        account.grant(shared, guest.id, GrantLevel.View),
        account.grant(alone, other.id, GrantLevel.View),
    )
    private val hostDevice = account.deviceAdd(account.host)
    private val hostOther = account.deviceAdd(account.host)
    private val guestDevice = account.deviceAdd(guest.id)
    private val otherDevice = account.deviceAdd(other.id)
    private val removed = account.deviceAdd(guest.id)
    private val held = account.holdings(
        account.host,
        hostDevice,
        statements + listOf(hostDevice, hostOther, guestDevice, otherDevice, removed) +
            account.deviceRemove(removed, lost = true),
        emptyList(),
    )
    private val questions = MemoryGiveQuestions.of(held)

    private fun plan(peer: Id) = handOver(questions, peer, endsToward(questions, peer))

    @Test
    fun `a name goes to the host's devices to its person's and to people who share a collection with that person`() {
        val people = listOf(account.host, guest.id, other.id).sorted()
        assertEquals(people, plan(hostOther.id).names)
        // The guest shares a collection with the host only.
        assertEquals(listOf(account.host, guest.id).sorted(), plan(guestDevice.id).names)
        assertEquals(listOf(account.host, other.id).sorted(), plan(otherDevice.id).names)
        // Every device holds everyone's box.
        assertEquals(people, plan(guestDevice.id).boxes)
        // Nothing to a device that is not active.
        assertTrue(plan(removed.id).names.isEmpty() && plan(removed.id).boxes.isEmpty())
    }

    @Test
    fun `name records and boxes go in the bundles from their bytes once in a session`() {
        val name = PublicBytes(bytes(5, 40))
        val box = PublicBytes(bytes(6, 300))
        val bytes = object : ObjectBytes {
            override fun statement(id: Id): PublicBytes? = null

            override fun header(id: Id): PublicBytes? = null

            override fun payload(id: Id): PublicBytes? = null

            override fun nameRecord(person: Id) = name.takeIf { person == account.host }

            override fun recoveryBox(person: Id) = box.takeIf { person == guest.id }
        }
        val bundles = plan(guestDevice.id).toBundles(bytes)
        assertEquals(listOf(name), bundles.flatMap { it.names })
        assertEquals(listOf(box), bundles.flatMap { it.boxes })
        val view = com.artemchep.keyguard.feature.nativeaccount.session.SessionView(
            peerActive = true,
            ends = endsToward(questions, guestDevice.id),
            digest = PublicBytes(ByteArray(32)),
        )
        val session = Session(primitives = TEST_ENDS_PRIMITIVES)
        session.open(view, now = 0)
        assertTrue(session.send(bundles, emptyList()).isNotEmpty())
        assertTrue(session.send(listOf(Bundle(names = listOf(name), boxes = listOf(box))), emptyList()).isEmpty())
    }

    @Test
    fun `a guest box needs a personAdd from the same account`() {
        val fixture = CodecFixture()
        val kit = RecoveryKit(fixture.primitives)
        val acct = id(1)
        val code = bytes(7, 32)
        val fields = PersonAddFields(
            fixture.personSignKey,
            fixture.sealing.publicKey,
            id(2),
            kit.commitment(code),
            fixture.personPqSignKey,
        )
        val common = StatementCommon(acct, acct, 2uL, listOf(acct))
        val bytes = fixture.statements.write(StatementFields(common, fields), fixture.person)
        val maker = fixture.statements.read(bytes).ok()
        val take = TakeRecords(fixture.primitives)
        fun answer(account: Id): RecordAnswer {
            val secrets = PersonSecrets(fixture.personSeed.copyOf(), fixture.sealingSecret.copyOf())
            val box = PublicBytes(kit.writeBox(account, maker.id, code, secrets, fixture.person))
            return take.boxes(listOf(box), account, listOf(maker)) { false }.single().answer
        }
        assertEquals(RecordAnswer.Keep, answer(acct))
        assertEquals(RecordAnswer.Refuse, answer(id(3)))
    }

    @Test
    fun `a name record is kept where a held statement names it and a box where it checks the first per person`() {
        val fixture = CodecFixture()
        val records = NameRecords(fixture.primitives)
        val kit = RecoveryKit(fixture.primitives)
        val name = records.write(NameRecordFields(PublicBytes(bytes(1, 16)), "Me"))
        val nameId = records.read(name).ok().id
        val genesis = fixture.statements.read(
            fixture.statements.write(
                StatementFields(
                    StatementCommon(null, null, 1u, emptyList()),
                    GenesisFields(
                        type = AccountType.Private,
                        signKey = fixture.personSignKey,
                        sealKey = fixture.sealing.publicKey,
                        name = nameId,
                        version = 1u,
                        kit = kit.commitment(bytes(7, 32)),
                        pqSignKey = fixture.personPqSignKey,
                    ),
                ),
                fixture.person,
            ),
        ).ok()
        val stray = records.write(NameRecordFields(PublicBytes(bytes(2, 16)), "Someone"))
        val take = TakeRecords(fixture.primitives)
        val offered = listOf(PublicBytes(name), PublicBytes(stray), PublicBytes(name))
        val names = take.names(offered, listOf(genesis)) { false }
        assertEquals(listOf(RecordAnswer.Keep, RecordAnswer.Refuse, RecordAnswer.Have), names.map { it.answer })
        assertEquals(genesis.id, names.first().person)
        val again = take.names(listOf(PublicBytes(name)), listOf(genesis)) { it == nameId }
        assertEquals(RecordAnswer.Have, again.single().answer)

        val secrets = { PersonSecrets(fixture.personSeed.copyOf(), fixture.sealingSecret.copyOf()) }
        val box = PublicBytes(kit.writeBox(genesis.id, genesis.id, bytes(7, 32), secrets(), fixture.person))
        val forged = PublicBytes(
            kit.writeBox(
                genesis.id,
                genesis.id,
                bytes(7, 32),
                secrets(),
                fixture.crypto.personKey(fixture.primitives, fixture.deviceSeed),
            ),
        )
        val boxes = take.boxes(listOf(forged, box, box), genesis.id, listOf(genesis)) { false }
        assertEquals(listOf(RecordAnswer.Refuse, RecordAnswer.Keep, RecordAnswer.Have), boxes.map { it.answer })
        assertEquals(RecordAnswer.Have, take.boxes(listOf(box), genesis.id, listOf(genesis)) { true }.single().answer)
        // A box of another account is refused.
        val otherAccount = take.boxes(listOf(box), held.account.host, listOf(genesis)) { false }
        assertEquals(RecordAnswer.Refuse, otherAccount.single().answer)
    }
}
