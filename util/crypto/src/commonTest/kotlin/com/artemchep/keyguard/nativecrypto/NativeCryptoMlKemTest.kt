package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeCryptoMlKemTest {
    @Test
    fun aSecretRoundTrips() {
        val pair = NativeCrypto.primitives.mlKemGenerate()
        assertEquals(3168, pair.privateKey.size)
        assertEquals(1568, pair.publicKey.size)
        val sent = NativeCrypto.primitives.mlKemEncapsulate(pair.publicKey)
        assertEquals(1568, sent.ciphertext.size)
        assertEquals(32, sent.sharedSecret.size)
        assertContentEquals(
            expected = sent.sharedSecret,
            actual = NativeCrypto.primitives.mlKemDecapsulate(pair.privateKey, sent.ciphertext),
        )
    }

    @Test
    fun aForgedCiphertextYieldsAnotherSecret() {
        val pair = NativeCrypto.primitives.mlKemGenerate()
        val sent = NativeCrypto.primitives.mlKemEncapsulate(pair.publicKey)
        val forged = sent.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val received = NativeCrypto.primitives.mlKemDecapsulate(pair.privateKey, forged)
        assertFalse(received.contentEquals(sent.sharedSecret))
    }

    @Test
    fun aSeedGivesTheAcvpKeyPair() {
        // NIST ACVP-Server, ML-KEM-keyGen-FIPS203 internalProjection.json (vsId 42), ML-KEM-1024
        // tcId 51: d || z, and the SHA-256 digests of its ek and dk.
        val seed = hex(
            "f3a706faf090c03db506863ab0b20bd8a1627956318e88c67eb875e8e7266009" +
                "35d2bc43dd1cc879f765bf2a0c5e297889dde910e57e2bb0eae417b90ab7a275",
        )
        val pair = NativeCrypto.primitives.mlKemKeyPairFromSeed(seed)
        assertContentEquals(
            expected = hex("b78619e4fceeeb86dee3fedb945eca6da61dae312771ef8fa871951d391bd7b6"),
            actual = NativeCrypto.primitives.sha256(pair.publicKey),
        )
        assertContentEquals(
            expected = hex("925ed6f1cf0379ede29d8209432d6e08c73ed0423883febf85416343f4fa1f86"),
            actual = NativeCrypto.primitives.sha256(pair.privateKey),
        )
        assertTrue(NativeCrypto.primitives.isUsablePublicKey(NativePublicKeyKind.ML_KEM_1024, pair.publicKey))
        assertFalse(NativeCrypto.primitives.isUsablePublicKey(NativePublicKeyKind.ML_KEM_1024, ByteArray(1568) { -1 }))
        val failure = assertFailsWith<NativeCryptoException> {
            NativeCrypto.primitives.mlKemKeyPairFromSeed(seed.copyOf(63))
        }
        assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, failure.code)
    }

    @Test
    fun malformedInputsAreRejected() {
        val pair = NativeCrypto.primitives.mlKemGenerate()
        val ciphertext = NativeCrypto.primitives.mlKemEncapsulate(pair.publicKey).ciphertext
        listOf(
            { NativeCrypto.primitives.mlKemEncapsulate(pair.publicKey.copyOf(1567)) },
            // The coefficients of this key are not reduced modulo q.
            { NativeCrypto.primitives.mlKemEncapsulate(ByteArray(1568) { -1 }) },
            { NativeCrypto.primitives.mlKemDecapsulate(pair.privateKey.copyOf(3167), ciphertext) },
            { NativeCrypto.primitives.mlKemDecapsulate(pair.privateKey, ciphertext.copyOf(1567)) },
        ).forEach { call ->
            val failure = assertFailsWith<NativeCryptoException> { call() }
            assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, failure.code)
        }
    }

    private fun hex(value: String): ByteArray = value
        .chunked(2)
        .map { it.toInt(16).toByte() }
        .toByteArray()
}
