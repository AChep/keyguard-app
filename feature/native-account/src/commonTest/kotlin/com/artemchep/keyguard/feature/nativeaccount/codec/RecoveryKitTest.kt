package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecoveryKitTest {
    private val fixture = CodecFixture()
    private val kit = RecoveryKit(fixture.primitives)
    private val code = bytes(7, 32)

    private val genesis = fixture.statements.read(
        fixture.statements.write(
            StatementFields(
                StatementCommon(null, null, 1u, emptyList()),
                GenesisFields(
                    type = AccountType.Private,
                    signKey = fixture.personSignKey,
                    sealKey = fixture.sealing.publicKey,
                    name = id(1),
                    version = 1u,
                    kit = kit.commitment(code),
                    pqSignKey = fixture.personPqSignKey,
                ),
            ),
            fixture.person,
        ),
    ).ok()

    private fun box(
        acct: com.artemchep.keyguard.feature.nativeaccount.model.Id = genesis.id,
        code: ByteArray = this.code,
        signingSeed: ByteArray = fixture.personSeed,
        key: PersonSigningKey = fixture.person,
    ): RecoveryBoxObject = kit.readBox(
        kit.writeBox(acct, genesis.id, code, PersonSecrets(signingSeed.copyOf(), fixture.sealingSecret.copyOf()), key),
    ).ok()

    @Test
    fun `the code goes on paper in groups of four and comes back with its check`() {
        val paper = kit.paper(code)
        assertEquals(69, paper.size)
        assertEquals(14, paper.concatToString().split('-').size)
        val groups = paper.concatToString().split('-')
        assertTrue(groups.all { it.length == 4 && it.all { c -> c in 'A'..'Z' || c in '2'..'7' } })
        assertEquals(code.toHexString(), kit.codeOf(paper)?.toHexString())
        val typed = paper.concatToString().lowercase().replace("-", " ").toCharArray()
        assertEquals(code.toHexString(), kit.codeOf(typed)?.toHexString())
    }

    @Test
    fun `a code with one character wrong fails its check`() {
        val paper = kit.paper(code)
        var failed = 0
        for (at in paper.indices.filter { paper[it] != '-' }) {
            val typo = paper.copyOf().also { it[at] = if (it[at] == 'A') 'B' else 'A' }
            if (kit.codeOf(typo) == null) failed++
        }
        assertEquals(56, failed)
        assertNull(kit.codeOf(paper.copyOf(paper.size - 1)))
        assertNull(kit.codeOf("1".repeat(56).toCharArray()))
    }

    @Test
    fun `a recovery box gives back the person's secrets to the holder of the code`() {
        val box = box()
        // The plaintext is the two 32-byte secrets at keys 3 and 4.
        assertEquals(BOX_OVERHEAD + 71, box.fields.sealed.size)
        assertTrue(fixture.signatures.checkRecoveryBox(box, fixture.personPublicKey))
        val recovery = kit.recover(code, box, genesis)
        assertIs<Recovery.Recovered>(recovery)
        assertEquals(fixture.personSeed.toHexString(), recovery.secrets.signingSeed.toHexString())
        assertEquals(fixture.sealingSecret.toHexString(), recovery.secrets.sealingSecret.toHexString())
    }

    @Test
    fun `each check of recovering refuses what it guards`() {
        val box = box()
        assertIs<Recovery.Refused>(kit.recover(bytes(8, 32), box, genesis), "another code")
        assertIs<Recovery.Refused>(kit.recover(code, box(acct = id(5)), genesis), "another account")
        val otherKey = fixture.crypto.personKey(fixture.primitives, fixture.deviceSeed)
        assertIs<Recovery.Refused>(kit.recover(code, box(key = otherKey), genesis), "signed by another key")
        assertIs<Recovery.Refused>(kit.recover(code, box(signingSeed = bytes(9, 32)), genesis), "another signing seed")
        val settingsCommon = StatementCommon(genesis.id, genesis.id, 2u, emptyList())
        val settingsFields = StatementFields(settingsCommon, SettingsFields(1u))
        val settings = fixture.statements.read(fixture.statements.write(settingsFields, fixture.person)).ok()
        assertIs<Recovery.Refused>(kit.recover(code, box, settings), "a statement that makes no person")
    }

    @Test
    fun `check 4 refuses a seed whose pqSignKey is not the person's`() {
        // A statement consistent in itself, its ML-DSA-65 key and signatures of another seed than
        // its Ed25519 ones: the person's seed gives its signKey and not its pqSignKey.
        val otherSeed = bytes(30, 32)
        val mixed = personSigningKey(fixture.primitives, otherSeed, fixture.crypto.signingKey(fixture.personSeed))
        val fields = assertIs<GenesisFields>(genesis.fields.kind)
            .copy(pqSignKey = pqSignKeyOf(fixture.primitives, otherSeed))
        val other = fixture.statements.read(
            fixture.statements.write(StatementFields(genesis.fields.common, fields), mixed),
        ).ok()
        val box = kit.readBox(
            kit.writeBox(
                other.id,
                other.id,
                code,
                PersonSecrets(fixture.personSeed.copyOf(), fixture.sealingSecret.copyOf()),
                mixed,
            ),
        ).ok()
        val refused = assertIs<Recovery.Refused>(kit.recover(code, box, other))
        assertEquals("4: the signing seed does not give the person's pqSignKey", refused.reason)
    }

    @Test
    fun `a recovery box read keeps no array of the caller's`() {
        val bytes = box().toByteArray()
        val original = bytes.copyOf()
        val expected = kit.readBox(original.copyOf()).ok()
        val box = kit.readBox(bytes).ok()
        overwrite(bytes)
        assertContentEquals(original, box.toByteArray())
        assertContentEquals(expected.body, box.body)
        assertEquals(expected.fields, box.fields)
        assertEquals(expected.signature, box.signature)
        assertIs<Recovery.Recovered>(kit.recover(code, box, genesis))
        box.toByteArray().fill(0)
        assertContentEquals(original, box.toByteArray())
    }

    @Test
    fun `a recovery box is a signed object of format 1`() {
        val bytes = box().toByteArray()
        assertNotNull(kit.readBox(changeBody(bytes) { it[5uL] = CborUInt(1u) }).ok())
        kit.readBox(changeBody(bytes) { it[6uL] = CborUInt(1u) }).assertWaits()
        kit.readBox(changeBody(bytes) { it[1uL] = CborUInt(2u) }).assertWaits()
        kit.readBox(changeBody(bytes) { it.remove(4uL) }).assertMalformed()
        kit.readBox(changeOuter(bytes) { it.removeAt(1) }).assertMalformed()
    }
}
