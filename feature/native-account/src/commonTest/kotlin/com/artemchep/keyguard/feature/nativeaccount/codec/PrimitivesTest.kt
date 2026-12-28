package com.artemchep.keyguard.feature.nativeaccount.codec

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrimitivesTest {
    @Test
    fun `the fake keeps its derivations for empty and handshake salts`() {
        val primitives = Primitives(FakeCrypto(), TEST_PREFIX)
        val key = byteArrayOf(1, 2)
        val context = byteArrayOf(3)
        val ordinary = primitives.kdf(key, Labels.KEY_HEADER, context, 8)
        assertContentEquals(hex("0c95a58903f2b49d"), ordinary)
        assertContentEquals(ordinary, primitives.kdfWithSalt(key, byteArrayOf(), Labels.KEY_HEADER, context, 8))
        val salted = primitives.kdfWithSalt(key, byteArrayOf(4), Labels.SAS, context, 8)
        assertContentEquals(hex("92a46cd4258f49ad"), salted)
    }

    @Test
    fun `the input of a hash is wiped after hashing`() {
        val fake = FakeCrypto()
        var input: ByteArray? = null
        val crypto = object : NativeAccountCrypto by fake {
            override fun sha256(data: ByteArray): ByteArray {
                input = data
                return fake.sha256(data)
            }
        }
        val secret = ByteArray(32) { 7 }
        val hash = Primitives(crypto).hash(Labels.ID_ENTRY, secret)
        assertContentEquals(Primitives(fake).hash(Labels.ID_ENTRY, secret), hash)
        val joined = checkNotNull(input)
        assertTrue(joined.all { it == 0.toByte() }, "The label and the data joined are wiped.")
        assertTrue(secret.all { it == 7.toByte() }, "The caller's data is the caller's.")
    }

    @Test
    fun `a PSign with another Ed25519 half does not check even once Ed25519 is broken`() {
        val fixture = CodecFixture()
        // Whoever breaks Ed25519 makes valid signatures of any message: here each one passes.
        val broken = object : NativeAccountCrypto by fixture.crypto {
            override fun ed25519Verify(
                publicKey: ByteArray,
                message: ByteArray,
                signature: ByteArray,
            ): Boolean = true
        }
        val primitives = Primitives(broken)
        val data = byteArrayOf(1, 2, 3)
        val signature = fixture.primitives.signPerson(fixture.person, Labels.SIG_STATEMENT, data)

        fun checks(signature: ByteArray) =
            primitives.verifyPerson(fixture.personPublicKey, Labels.SIG_STATEMENT, data, PublicBytes(signature))
        assertTrue(checks(signature))
        // The copy would have another id, which no removal names.
        val copy = ByteArray(SIGNATURE_SIZE) { 9 } + signature.copyOfRange(SIGNATURE_SIZE, signature.size)
        assertFalse(checks(copy))
    }
}
