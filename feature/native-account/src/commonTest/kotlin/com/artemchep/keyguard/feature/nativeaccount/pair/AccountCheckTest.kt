package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.StatementTable
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.CutOff
import com.artemchep.keyguard.feature.nativeaccount.codec.CutPageFields
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceCutFields
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceRemoveFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.cborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CutReference
import com.artemchep.keyguard.feature.nativeaccount.model.CutScope
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.HostFixture
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee
import com.artemchep.keyguard.feature.nativeaccount.write.Named
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * How a pairing replays the statements it was handed: in one table it adds to, with the
 * answers `takeStatement` gives one after the other, and with work that grows with the list,
 * not with its square.
 */
class AccountCheckTest {
    private val account = TestAccount(AccountType.Shareable)

    private fun empty(person: Id = account.host) = Holdings(
        account = account.account,
        person = person,
        device = null,
        statements = emptyMap(),
        keptBeside = emptyMap(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = emptySet(),
    )

    private fun personRemove(
        person: Id,
        last: Set<Id>,
    ) = PersonRemove(account.base(account.id()), person, last, emptyMap(), KeysPart.Empty)

    @Test
    fun `the table answers as takeStatement does statement by statement and holds the same`() {
        val a = account.personAdd()
        val b = account.personAdd()
        val c = account.personAdd()
        val (a1, a2, a3) = (0 until 3).map { account.deviceAdd(a.id) }
        val b1 = account.deviceAdd(b.id)
        val early = account.deviceAdd(c.id)
        val firstRemoval = personRemove(a.id, setOf(a1.id, a2.id))
        val a4 = account.deviceAdd(a.id)
        val secondRemoval = personRemove(a.id, setOf(a1.id, a3.id))
        val removeDevice = account.deviceRemove(a1, lost = false)
        val unsigned = DeviceAdd(account.base(account.id(), by = b.id), false, null, null, null)
        val statements: List<Statement> = listOf(
            account.genesis, early, a, b, a1, a2, a3, b1, firstRemoval, a4, a2, secondRemoval, a1, a3,
            removeDevice, c, early, personRemove(account.host, emptySet()),
            unsigned, firstRemoval, personRemove(b.id, emptySet()), b1,
        )
        var holdings = empty()
        val table = StatementTable(account.account, account.host)
        val answers = statements.map { statement ->
            val taken = takeStatement(holdings, statement)
            holdings = taken.holdings
            taken.answer to table.take(statement)
        }
        answers.forEachIndexed { index, (expected, actual) -> assertEquals(expected, actual, "statement $index") }
        assertEquals(holdings, table.holdings())
        // Only a1 appears in both removals of a. A deviceRemove never survives rule 4.
        assertEquals(setOf(a2.id, a3.id, a4.id, removeDevice.id, b1.id), holdings.foundVoid)
        assertTrue(a1.id in holdings.statements)
        // Each answer is there, so that the comparison is of something.
        val seen = answers.map { it.first }.toSet()
        assertEquals(StatementAnswer.entries.toSet() - StatementAnswer.Keep, seen)
    }

    @Test
    fun `the table's work for the largest list grows with the list`() {
        val person = account.personAdd()
        val pairs = (PAIRING_STATEMENTS_COUNT_LIMIT - 2) / 2
        val statements = listOf(account.genesis, person) + (0 until pairs).flatMap {
            listOf(account.deviceAdd(person.id), personRemove(person.id, emptySet()))
        }
        assertEquals(PAIRING_STATEMENTS_COUNT_LIMIT, statements.size)
        val table = StatementTable(account.account, account.host)
        statements.forEach { table.take(it) }
        assertTrue(table.visited <= 2L * statements.size, "visited ${table.visited}")
    }

    @Test
    fun `each check ends below the minimum where the statements raise it or one waits not as bad statements`() {
        val fixture = HostFixture(AccountType.Shareable)
        val codec = fixture.codec
        val raise = assertIs<Signed.Done<FinishedStatement>>(
            StatementWriter(fixture.primitives, implemented = 2uL)
                .settings(fixture.held, 2uL, fixture.host.signer, fixture.genesis),
        ).value
        val later = encodeCbor(
            CborList(listOf(CborBytes(encodeCbor(cborMap(1 to CborUInt(2uL)))), CborBytes(ByteArray(64)))),
        )
        val session = assertIs<DeviceAddFields>(fixture.read(fixture.made.device).fields.kind).sessionKey
        val hostKey = PublicBytes(session.toByteArray().copyOf(32))
        val ids = fixture.holdings.statements.keys.sortedBy { if (it == fixture.acct) 0 else 1 }
        val statements = ids.map { PublicBytes(fixture.bytes.getValue(it)) }
        val check = AccountCheck(fixture.primitives)
        val failure = { result: AccountCheck.Result -> (result as? AccountCheck.Result.Failed)?.failure }

        fun reads(extra: List<ByteArray>) = (statements.map { it.toByteArray() } + extra).map(codec.statements::read)
        assertIs<AccountCheck.Result.Checked>(check.check(reads(emptyList()), hostKey))
        assertEquals(PairingFailure.BelowMinimum, failure(check.check(reads(listOf(raise.bytes)), hostKey)))
        assertEquals(PairingFailure.BelowMinimum, failure(check.check(reads(listOf(later)), hostKey)))
        val recovered = { extra: List<ByteArray> -> check.checkRecover(reads(extra), hostKey) }
        assertIs<AccountCheck.RecoverResult.Checked>(recovered(emptyList()))
        val sender = LinkedSender(fixture.holdings.account, fixture.acct, fixture.made.device)
        assertIs<AccountCheck.RecoverResult.Checked>(check.linked(reads(emptyList()), sender))
        listOf(raise.bytes, later).forEach { extra ->
            val result = assertIs<AccountCheck.RecoverResult.Failed>(recovered(listOf(extra)))
            val linked = assertIs<AccountCheck.RecoverResult.Failed>(check.linked(reads(listOf(extra)), sender))
            assertEquals(PairingFailure.BelowMinimum, linked.failure)
            assertEquals(PairingFailure.BelowMinimum, result.failure)
        }

        val seed = fixture.fresh()
        val invitee = Invitee(
            PublicBytes(codec.crypto.ed25519PublicKey(seed)),
            SealingKeys.of(fixture.primitives, fixture.fresh()).publicKey,
            PublicBytes(fixture.fresh()),
            pqSignKeyOf(fixture.primitives, seed),
        )
        val named = assertIs<Signed.Done<Named>>(
            fixture.hosts.personAdd(fixture.held, invitee, "Guest", fixture.host.signer, fixture.genesis),
        ).value
        val personAdd = codec.statements.read(named.statement.bytes).ok()
        val name = NameRecords(fixture.primitives).read(named.nameRecord).ok().id
        val invited = { extra: List<ByteArray> ->
            check.checkInvite(reads(extra), fixture.acct, personAdd, name, invitee, hostKey)
        }
        assertIs<AccountCheck.InviteResult.Checked>(invited(emptyList()))
        listOf(raise.bytes, later).forEach { extra ->
            val result = assertIs<AccountCheck.InviteResult.Failed>(invited(listOf(extra)))
            assertEquals(PairingFailure.BelowMinimum, result.failure)
        }
    }

    @Test
    fun `all installation flows require the pages even when prev omits them`() {
        val fixture = HostFixture(AccountType.Shareable)
        val codec = fixture.codec
        val check = AccountCheck(fixture.primitives)
        val session = assertIs<DeviceAddFields>(fixture.read(fixture.made.device).fields.kind).sessionKey
        val hostKey = PublicBytes(session.toByteArray().copyOf(32))
        val original = fixture.holdings.statements.keys.map { fixture.bytes.getValue(it) }
        val guest = fixture.guest("Invitee")
        val add = fixture.read(guest.id)
        val fields = assertIs<PersonAddFields>(add.fields.kind)
        val invitee = Invitee(fields.signKey, fields.sealKey, fields.kit, fields.pqSignKey)
        val target = Id.of(fixture.fresh())
        val fragment = CutOff(target, Id.of(fixture.fresh()), listOf(Id.of(fixture.fresh())))
        val common = StatementCommon(fixture.acct, fixture.acct, 3uL, emptyList())
        val evidence = CutPageFields(CutScope.Device, target, 0u, null, emptyList(), listOf(fragment))
        val page = codec.statements.write(StatementFields(common, evidence), codec.person)
        val tail = codec.statements.read(page).ok().id
        val decision = DeviceCutFields(target, emptyList(), CutReference(tail, 1u))
        val root = codec.statements.write(StatementFields(common.copy(n = 4u), decision), codec.person)
        val partial = (original + listOf(root)).map(codec.statements::read)
        val full = partial + codec.statements.read(page)
        assertIs<AccountCheck.Result.Failed>(check.check(partial, hostKey))
        assertIs<AccountCheck.RecoverResult.Failed>(check.checkRecover(partial, hostKey))
        assertIs<AccountCheck.InviteResult.Failed>(
            check.checkInvite(partial, fixture.acct, add, fields.name, invitee, hostKey),
        )
        assertIs<AccountCheck.Result.Checked>(check.check(full, hostKey))
        assertIs<AccountCheck.RecoverResult.Checked>(check.checkRecover(full, hostKey))
        assertIs<AccountCheck.InviteResult.Checked>(
            check.checkInvite(full, fixture.acct, add, fields.name, invitee, hostKey),
        )
    }

    @Test
    fun `checking the largest list a pairing takes looks at each statement a bounded number of times`() {
        val fixture = HostFixture(AccountType.Shareable)
        val codec = fixture.codec
        val removals = (1 until PAIRING_STATEMENTS_COUNT_LIMIT).map { index ->
            val device = Id.of(ByteArray(32) { if (it < 28) 0 else (index shr (8 * (31 - it))).toByte() })
            val fields = StatementFields(
                StatementCommon(fixture.acct, fixture.acct, index.toULong() + 1uL, emptyList()),
                DeviceRemoveFields(device, lost = false),
            )
            PublicBytes(codec.statements.write(fields, codec.person))
        }
        val statements = listOf(PublicBytes(fixture.genesis)) + removals
        assertEquals(PAIRING_STATEMENTS_COUNT_LIMIT, statements.size)
        val check = AccountCheck(fixture.primitives)
        val reads = statements.map { codec.statements.read(it.toByteArray()) }
        val result = check.check(reads, PublicBytes(ByteArray(32)))
        assertIs<AccountCheck.Result.Failed>(result)
        assertEquals(PairingFailure.NotADevice, result.failure)
        assertTrue(check.visited in statements.size..2L * statements.size, "visited ${check.visited}")
    }
}
