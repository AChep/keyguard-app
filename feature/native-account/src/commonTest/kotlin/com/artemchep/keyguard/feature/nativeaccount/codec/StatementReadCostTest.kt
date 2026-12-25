package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The work of reading a statement, the worst that fits 262,144 bytes for the ids of what it
 * declares: thousands of ids in `after` and thousands of key records, each of whose ids hashes
 * the whole `after`. Every device reads what a peer hands it before any signature is checked,
 * so reading hashes the statement's bytes once and nothing of what it declares. What it
 * declares is worked out only once its signature by the host's key checked: a statement with
 * no signature checked, one that fails, or one by another person's key, costs nothing more.
 * Then the work grows with what is hashed, not its square, and records with one `after` share
 * its hash. Counted as the bytes the test's cryptography is asked to hash, not as time.
 */
class StatementReadCostTest {
    /** The fake cryptography counting the bytes it hashes; past [budget] it refuses, so an endless read fails. */
    private class CountingCrypto(private val inner: NativeAccountCrypto) : NativeAccountCrypto by inner {
        var hashed = 0L
        var budget = Long.MAX_VALUE

        override fun sha256(data: ByteArray): ByteArray {
            hashed += data.size
            check(hashed <= budget) { "$hashed bytes hashed, more than $budget" }
            return inner.sha256(data)
        }
    }

    private val fixture = CodecFixture()

    private val crypto = CountingCrypto(fixture.crypto)
    private val primitives = Primitives(crypto)
    private val statements = Statements(primitives)
    private val signatures = Signatures(primitives)

    /**
     * A `rekey` by [by] in the account `id(3)`, with [after] ids in its `after` and [records]
     * key records, each with one id of its own where [own], none otherwise.
     */
    private fun worst(
        after: Int,
        records: Int,
        own: Boolean = true,
        by: Id = id(3),
    ): ByteArray {
        val ids = (0 until after).map { n -> Id.of(ByteArray(32) { if (it < 4) (n shr (8 * it)).toByte() else 1 }) }
        val new = (0 until records).map { n ->
            val mine = Id.of(ByteArray(32) { if (it < 4) (n shr (8 * it)).toByte() else 2 })
            KeyRecord(mine, PublicBytes(bytes(n, 32)), if (own) listOf(mine) else emptyList())
        }
        val box = KeyboxFields(id(1), listOf(id(2)), PublicBytes(ByteArray(48)))
        val fields = StatementFields(
            StatementCommon(acct = id(3), by = by, n = 2uL, prev = listOf(id(4))),
            RekeyFields(KeysFields(ids, new, listOf(box))),
        )
        return fixture.statements.write(fields, fixture.person)
    }

    /** The bytes hashed while the typed value of [read] is made, with [checked] as the signatures found. */
    private fun hashedFor(
        read: StatementObject,
        checked: StatementSignatures?,
        budget: Long,
    ): Pair<Rekey, Long> {
        crypto.hashed = 0
        crypto.budget = budget
        try {
            return (read.toStatement(checked) as Rekey) to crypto.hashed
        } finally {
            crypto.budget = Long.MAX_VALUE
        }
    }

    @Test
    fun `the worst statement that fits - hashed once to read what it declares only once the host's key checked`() {
        val after = 3_000
        val records = 1_400
        val bytes = worst(after, records)
        assertTrue(bytes.size in 250_000..OBJECT_LIMIT, "${bytes.size} bytes")

        val label = NATIVE_ACCOUNT_LABEL_PREFIX.length + Labels.ID_STATEMENT.length + 1
        crypto.hashed = 0
        crypto.budget = bytes.size.toLong() + label
        val read = statements.read(bytes).ok()
        crypto.budget = Long.MAX_VALUE
        assertEquals(bytes.size.toLong() + label, crypto.hashed, "the id, and nothing else")
        assertEquals(records, (read.fields.kind as RekeyFields).keys.new.size)

        // With no signature checked, one that fails, and one by a key that is not the host's: nothing.
        val (unchecked, none) = hashedFor(read, null, budget = 0)
        val other = bytes(9, 32)
        val otherKey = PersonPublicKey(
            PublicBytes(fixture.crypto.ed25519PublicKey(other)),
            pqSignKeyOf(fixture.primitives, other),
        )
        val failed = signatures.checkStatement(read, otherKey)
        assertFalse(failed.person)
        val (refused, failing) = hashedFor(read, failed, budget = 0)
        val guest = statements.read(worst(after, records, by = id(5))).ok()
        val byGuest = signatures.checkStatement(guest, fixture.personPublicKey)
        assertTrue(byGuest.person, "signed by the key of the statement that made its `by`, a guest")
        val (guests, notHost) = hashedFor(guest, byGuest, budget = 0)
        for (rekey in listOf(unchecked, refused, guests)) assertEquals(KeysPart.Empty, rekey.keys)
        assertEquals(listOf(0L, 0L, 0L), listOf(none, failing, notHost))

        // Checked under the host's key: each declared id hashes the `after` it follows once.
        val checked = signatures.checkStatement(read, fixture.personPublicKey)
        assertTrue(checked.person)
        val perRecord = (after + 1L) * 32 + 4 * 64
        val (rekey, hashed) = hashedFor(read, checked, budget = records * perRecord)
        assertEquals(records, rekey.keys.declarations.size)
        assertTrue(hashed <= records * perRecord, "$hashed bytes hashed")
        assertEquals(read.declaredKeys.map { it.id }, rekey.keys.declarations.map { it.key })
        println("The worst rekey, ${bytes.size} bytes, bytes hashed for what it declares:")
        println("  not checked $none, failing $failing, by a guest's key $notHost, by the host's key $hashed")
    }

    @Test
    fun `records with one after share its hash and the ids are those every device computes`() {
        val after = 3_000
        val records = 1_400
        val read = statements.read(worst(after, records, own = false)).ok()
        val checked = signatures.checkStatement(read, fixture.personPublicKey)
        // The statement's `after` is hashed once; each record then hashes its own short id.
        val budget = (after + 2L) * 32 + records * 4L * 64
        val (rekey, hashed) = hashedFor(read, checked, budget)
        assertEquals(records, rekey.keys.declarations.size)
        assertTrue(hashed <= budget, "$hashed bytes hashed")
        val keys = CollectionKeys(fixture.primitives)
        val fields = (read.fields.kind as RekeyFields).keys
        val first = fields.new.first()
        assertEquals(keys.keyId(first.collection, first.commit, fields.after), rekey.keys.declarations.first().key)

        // With ids of their own, merged in order into the statement's: the same ids as sorted whole.
        val own = statements.read(worst(after = 40, records = 30)).ok()
        val ownFields = (own.fields.kind as RekeyFields).keys
        val expected = ownFields.new.map { keys.keyId(it.collection, it.commit, ownFields.after + it.after) }
        assertEquals(expected, own.declaredKeys.map { it.id })
        assertEquals(ownFields.new.map { (ownFields.after + it.after).toSet() }, own.declaredKeys.map { it.after })
    }
}
