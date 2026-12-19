package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeCryptoMlDsaTest {
    @Test
    fun aSeedGivesThePublicKeyOfTheVectors() {
        // pq.mldsa87Keys in docs/native-accounts-v6-format/vectors.json: xi, and the SHA-256 of its
        // ML-DSA-87 public key, which OpenSSL 3.5.9 and 4.1.0 make from the same seed.
        listOf(
            "29b8aada6f28be2a91aad29af0c0e309df94618550309a628f65d21a0001e814" to
                "fe635644047593b51e6c0c3fc1d59a50e0187e572c08c9548072e56cb3bd400e",
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f" to
                "91dc389cfaa01470b7f66eee45a4ae9026d154817c754dfe22298b3fa241ffcd",
        ).forEach { (xi, digest) ->
            val publicKey = NativeCrypto.primitives.mlDsa87PublicKeyFromSeed(hex(xi))
            assertEquals(2592, publicKey.size)
            assertContentEquals(hex(digest), NativeCrypto.primitives.sha256(publicKey))
        }
    }

    @Test
    fun aSeedOfAnotherSizeIsRejected() {
        listOf(0, 31, 33, 64).forEach { size ->
            val failure = assertFailsWith<NativeCryptoException> {
                NativeCrypto.primitives.mlDsa87PublicKeyFromSeed(ByteArray(size))
            }
            assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, failure.code)
        }
    }

    @Test
    fun aSignatureVerifiesUnderTheKeyOfItsSeedOnly() {
        val seed = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        val publicKey = NativeCrypto.primitives.mlDsa87PublicKeyFromSeed(seed)
        val message = "message".encodeToByteArray()
        val signature = NativeCrypto.primitives.mlDsa87Sign(seed, message)
        assertEquals(4627, signature.size)
        assertTrue(NativeCrypto.primitives.mlDsa87Verify(publicKey, message, signature))
        assertFalse(NativeCrypto.primitives.mlDsa87Verify(publicKey, "other".encodeToByteArray(), signature))
        val other = NativeCrypto.primitives.mlDsa87PublicKeyFromSeed(ByteArray(32))
        assertFalse(NativeCrypto.primitives.mlDsa87Verify(other, message, signature))
        assertFalse(NativeCrypto.primitives.mlDsa87Verify(publicKey, message, signature.copyOf(4626)))
        assertFalse(NativeCrypto.primitives.mlDsa87Verify(publicKey.copyOf(2591), message, signature))
        // Above the native envelope's limit: answered without a native call.
        val oversized = ByteArray(NativeCrypto.MAX_CONTROL_ENVELOPE_BYTES + 1)
        assertFalse(NativeCrypto.primitives.mlDsa87Verify(oversized, message, signature))
        assertFalse(NativeCrypto.primitives.mlDsa87Verify(publicKey, message, oversized))
        // Hedged: a second signature differs, and verifies too.
        val again = NativeCrypto.primitives.mlDsa87Sign(seed, message)
        assertFalse(signature.contentEquals(again))
        assertTrue(NativeCrypto.primitives.mlDsa87Verify(publicKey, message, again))
    }

    private fun hex(value: String): ByteArray = value.hexToByteArray()
}
