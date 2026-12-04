package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeCryptoXChaCha20Poly1305Test {
    // draft-irtf-cfrg-xchacha-03, appendix A.3.1.
    private val plaintext = hex(
        "4c616469657320616e642047656e746c656d656e206f662074686520636c6173" +
            "73206f66202739393a204966204920636f756c64206f6666657220796f75206f" +
            "6e6c79206f6e652074697020666f7220746865206675747572652c2073756e73" +
            "637265656e20776f756c642062652069742e",
    )
    private val aad = hex("50515253c0c1c2c3c4c5c6c7")
    private val key = hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
    private val nonce = hex("404142434445464748494a4b4c4d4e4f5051525354555657")
    private val sealed = hex(
        "bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb" +
            "731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b452" +
            "2f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff9" +
            "21f9664c97637da9768812f615c68b13b52e" +
            "c0875924c1c7987947deafd8780acf49",
    )

    @Test
    fun theDraftVectorSealsAndOpens() {
        assertContentEquals(
            expected = sealed,
            actual = NativeCrypto.primitives.xChaCha20Poly1305Seal(key, nonce, aad, plaintext),
        )
        assertContentEquals(
            expected = plaintext,
            actual = NativeCrypto.primitives.xChaCha20Poly1305Open(key, nonce, aad, sealed),
        )
    }

    @Test
    fun aForgedCiphertextFailsAuthentication() {
        listOf(
            sealed.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() },
            sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() },
            ByteArray(15),
        ).forEach { forged ->
            val failure = assertFailsWith<NativeCryptoException> {
                NativeCrypto.primitives.xChaCha20Poly1305Open(key, nonce, aad, forged)
            }
            assertEquals(NativeCryptoErrorCode.AUTHENTICATION_FAILED, failure.code)
        }
        val failure = assertFailsWith<NativeCryptoException> {
            NativeCrypto.primitives.xChaCha20Poly1305Open(key, nonce, byteArrayOf(), sealed)
        }
        assertEquals(NativeCryptoErrorCode.AUTHENTICATION_FAILED, failure.code)
    }

    @Test
    fun keysAndNoncesOfTheWrongSizeAreInvalid() {
        listOf(
            { NativeCrypto.primitives.xChaCha20Poly1305Seal(key.copyOf(31), nonce, aad, plaintext) },
            { NativeCrypto.primitives.xChaCha20Poly1305Seal(key, nonce.copyOf(12), aad, plaintext) },
        ).forEach { call ->
            val failure = assertFailsWith<NativeCryptoException> { call() }
            assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, failure.code)
        }
        val failure = assertFailsWith<NativeCryptoException> {
            NativeCrypto.primitives.xChaCha20Poly1305Seal(key, nonce, aad, ByteArray(1024 * 1024 + 1))
        }
        assertEquals(NativeCryptoErrorCode.RESOURCE_LIMIT, failure.code)
    }

    @Test
    fun hkdfWithAnEmptySaltRunsBothStepsOfRfc5869() {
        // RFC 5869, appendix A.3 (test case 3): a salt and info of zero length. An empty salt
        // must reach the native library as present; a null one skips the first step.
        val okm = hex(
            "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
        )
        assertContentEquals(
            expected = okm,
            actual = NativeCrypto.primitives.hkdfSha256(
                seed = ByteArray(22) { 0x0b },
                salt = byteArrayOf(),
                info = byteArrayOf(),
                length = 42,
            ),
        )
        val skipped = NativeCrypto.primitives.hkdfSha256(
            seed = ByteArray(22) { 0x0b },
            salt = null,
            info = byteArrayOf(),
            length = 42,
        )
        assertEquals(false, skipped.contentEquals(okm))
    }

    private fun hex(value: String): ByteArray = value
        .chunked(2)
        .map { it.toInt(16).toByte() }
        .toByteArray()
}
