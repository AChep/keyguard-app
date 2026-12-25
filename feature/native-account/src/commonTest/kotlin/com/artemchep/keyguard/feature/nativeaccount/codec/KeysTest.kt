package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class KeysTest {
    private val fixture = CodecFixture()
    private val keys = fixture.keys

    @Test
    fun `a key's id is the same however its after is written and differs with its collection`() {
        val commit = keys.commitment(bytes(1, 32))
        val after = listOf(id(1), id(2), id(3))
        val key = keys.keyId(id(9), commit, after)
        assertEquals(key, keys.keyId(id(9), commit, listOf(id(3), id(1), id(2), id(1))))
        assertNotEquals(key, keys.keyId(id(8), commit, after))
        assertNotEquals(key, keys.keyId(null, commit, after))
        assertNotEquals(key, keys.keyId(id(9), commit, after.take(2)))
        assertNotEquals(key, keys.keyId(id(9), keys.commitment(bytes(2, 32)), after))
        assertNotEquals(keys.privatePartKeyId(id(9)), keys.keyId(id(9), commit, emptyList()))
    }

    @Test
    fun `the working keys differ by purpose collection and key`() {
        val secret = bytes(1, 32)
        val one = keys.workingKeys(secret, id(1), id(2))
        assertNotEquals(one.header.toHexString(), one.payload.toHexString())
        assertNotEquals(one.header.toHexString(), keys.workingKeys(secret, id(3), id(2)).header.toHexString())
        assertNotEquals(one.header.toHexString(), keys.workingKeys(secret, id(1), id(3)).header.toHexString())
        val part = keys.privatePartKeys(fixture.sealingSecret, id(1), id(2))
        val otherPart = keys.privatePartKeys(fixture.sealingSecret, id(5), id(2))
        assertNotEquals(part.header.toHexString(), otherPart.header.toHexString())
    }

    @Test
    fun `failure deriving the payload key wipes the header key`() {
        lateinit var header: ByteArray
        val crypto = object : NativeAccountCrypto by fixture.crypto {
            var calls = 0

            override fun hkdfSha256(
                key: ByteArray,
                salt: ByteArray,
                info: ByteArray,
                size: Int,
            ): ByteArray {
                if (++calls == 2) error("Payload derivation failed")
                return fixture.crypto.hkdfSha256(key, salt, info, size).also { header = it }
            }
        }
        val interrupted = CollectionKeys(Primitives(crypto))
        assertFailsWith<IllegalStateException> { interrupted.workingKeys(bytes(1, 32), id(1), id(2)) }
        assertContentEquals(ByteArray(32), header)
    }

    @Test
    fun `a keybox opens for its account and person and gives each secret that matches its commitment`() {
        val first = KeySecret(id(10), bytes(1, 32))
        val second = KeySecret(id(11), bytes(2, 32))
        val commits = mapOf(first.id to keys.commitment(first.secret), second.id to keys.commitment(second.secret))
        val box = keys.sealKeybox(id(1), id(2), fixture.sealing.publicKey, listOf(first, second))
        assertEquals(listOf(id(10), id(11)), box.holds)
        assertEquals(2 * 32 + 1_616, box.sealed.size)

        val opened = keys.openKeybox(id(1), box, fixture.sealing, commits::get)
        assertEquals(listOf(id(10), id(11)), opened.map { it.id })
        assertEquals(first.secret.toHexString(), opened[0].secret.toHexString())

        val wrongCommit = commits + (second.id to keys.commitment(bytes(3, 32)))
        assertEquals(listOf(id(10)), keys.openKeybox(id(1), box, fixture.sealing, wrongCommit::get).map { it.id })
        assertTrue(keys.openKeybox(id(5), box, fixture.sealing, commits::get).isEmpty(), "another account")
        val otherPerson = box.copy(person = id(5))
        assertTrue(keys.openKeybox(id(1), otherPerson, fixture.sealing, commits::get).isEmpty(), "another person")
        val otherHolds = box.copy(holds = listOf(id(10)))
        assertTrue(keys.openKeybox(id(1), otherHolds, fixture.sealing, commits::get).isEmpty(), "other holds")
        val other = SealingKeys.of(fixture.primitives, bytes(9, 32))
        assertTrue(keys.openKeybox(id(1), box, other, commits::get).isEmpty(), "another person's keys")
    }

    /** The test's crypto, keeping each plaintext a seal opened to, as handed out. */
    private class OpenedPlaintexts(private val inner: NativeAccountCrypto) : NativeAccountCrypto by inner {
        val opened = mutableListOf<ByteArray>()

        override fun x25519MlKemOpen(
            labelPrefix: String,
            label: String,
            context: ByteArray,
            x25519Secret: ByteArray,
            mlKemDecapsulationKey: ByteArray,
            sealed: ByteArray,
        ): ByteArray? = inner.x25519MlKemOpen(labelPrefix, label, context, x25519Secret, mlKemDecapsulationKey, sealed)
            ?.also { opened += it }
    }

    @Test
    fun `an opened keybox's plaintext is wiped on every way out a wrong size and a throw too`() {
        val crypto = OpenedPlaintexts(fixture.crypto)
        val keys = CollectionKeys(Primitives(crypto))
        val first = KeySecret(id(10), bytes(1, 32))
        val second = KeySecret(id(11), bytes(2, 32))
        val commits = mapOf(first.id to keys.commitment(first.secret), second.id to keys.commitment(second.secret))
        val box = keys.sealKeybox(id(1), id(2), fixture.sealing.publicKey, listOf(first, second))
        fun assertWiped(what: String) {
            val plaintext = crypto.opened.single()
            assertTrue(plaintext.all { it == 0.toByte() }, "$what: the plaintext is not wiped.")
            crypto.opened.clear()
        }

        val opened = keys.openKeybox(id(1), box, fixture.sealing, commits::get)
        assertEquals(first.secret.toHexString(), opened[0].secret.toHexString(), "a secret handed on stays")
        assertWiped("opened")
        // A box whose plaintext is one key long where it holds two: it opens, and gives nothing.
        val holds = listOf(first.id, second.id)
        val short = box.copy(
            sealed = PublicBytes(
                fixture.primitives.seal(
                    fixture.sealing.publicKey,
                    Labels.KEYBOX,
                    keys.keyboxContext(id(1), id(2), holds),
                    first.secret,
                ),
            ),
        )
        assertTrue(keys.openKeybox(id(1), short, fixture.sealing, commits::get).isEmpty())
        assertWiped("a wrong size")
        assertFailsWith<IllegalStateException> {
            keys.openKeybox(id(1), box, fixture.sealing) { id -> if (id == first.id) commits[id] else error("No") }
        }
        assertWiped("a throw")
        // Where making what keeps the secrets fails, as where memory runs out, nothing was opened.
        assertFailsWith<IllegalStateException> {
            CollectionKeys(Primitives(crypto)) { error("No memory") }
                .openKeybox(id(1), box, fixture.sealing, commits::get)
        }
        assertTrue(crypto.opened.isEmpty(), "The box opened before what keeps its secrets was made.")
    }

    @Test
    fun `each secret copied out of a keybox is wiped unless it is handed on also on a mismatch or a throw`() {
        val first = KeySecret(id(10), bytes(1, 32))
        val second = KeySecret(id(11), bytes(2, 32))
        val third = KeySecret(id(12), bytes(3, 32))
        val box = keys.sealKeybox(id(1), id(2), fixture.sealing.publicKey, listOf(first, second, third))
        // The arrays the secrets are copied into, as made.
        val copies = mutableListOf<ByteArray>()
        val keeping = CollectionKeys(fixture.primitives) { ByteArray(32).also { copies += it } }
        fun open(commitOf: (Id) -> PublicBytes?) = keeping.openKeybox(id(1), box, fixture.sealing, commitOf)
        fun assertWiped(
            index: Int,
            what: String,
        ) = assertTrue(copies[index].all { it == 0.toByte() }, "$what: copy $index is not wiped.")

        // The second's commitment is another secret's; the third has no record.
        val commits = mapOf(first.id to keys.commitment(first.secret), second.id to keys.commitment(bytes(9, 32)))
        val handed = open(commits::get).single()
        assertSame(copies[0], handed.secret)
        assertContentEquals(first.secret, copies[0], "A secret handed on is wiped.")
        assertWiped(1, "a mismatch")
        assertWiped(2, "no record")

        // The first two match; the check of the third throws, after its secret is copied.
        copies.clear()
        val all = commits + (second.id to keys.commitment(second.secret))
        assertFailsWith<IllegalStateException> {
            open { id -> if (id == third.id) error("No") else all[id] }
        }
        assertEquals(3, copies.size)
        copies.indices.forEach { assertWiped(it, "a throw") }
    }

    @Test
    fun `the person's sealing keys come from the sealing secret`() {
        val again = SealingKeys.of(fixture.primitives, fixture.sealingSecret)
        assertEquals(fixture.sealing.publicKey, again.publicKey)
        assertEquals(1_600, again.publicKey.size)
        assertNotEquals(fixture.sealing.publicKey, SealingKeys.of(fixture.primitives, bytes(9, 32)).publicKey)
    }

    @Test
    fun `a session's handshake key is the X25519 secret of the session key its sessionKey names`() {
        val crypto = fixture.primitives.crypto
        val one = bytes(1, 32)
        val two = bytes(2, 32)
        val publicOne = SealingKeys.of(fixture.primitives, one).publicKey.toByteArray().copyOf(X25519_KEY_SIZE)
        val publicTwo = SealingKeys.of(fixture.primitives, two).publicKey.toByteArray().copyOf(X25519_KEY_SIZE)
        val secretOne = SealingKeys.sessionX25519Secret(fixture.primitives, one)
        val secretTwo = SealingKeys.sessionX25519Secret(fixture.primitives, two)
        // Each side's secret agrees with the X25519 half of the other's `sessionKey`.
        val oneWay = crypto.x25519(secretOne, publicTwo)
        assertTrue(oneWay != null && oneWay.contentEquals(crypto.x25519(secretTwo, publicOne)))
        assertContentEquals(SealingKeys.of(fixture.primitives, one).x25519Secret, secretOne)
        assertNotEquals(secretOne.toHexString(), secretTwo.toHexString())
    }
}
