package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeCryptoMlDsaTest {
    private val primitives = NativeCrypto.primitives
    private val algorithms = listOf(primitives.mlDsa65, primitives.mlDsa87)
    private val seed = ByteArray(32) { it.toByte() }

    @Test
    fun bothParameterSetsMatchOpenSslVectors() {
        val otherSeed = "29b8aada6f28be2a91aad29af0c0e309df94618550309a628f65d21a0001e814".hexToByteArray()
        fun checkKey(algorithm: NativeMlDsa, input: ByteArray, size: Int, digest: String) {
            val publicKey = algorithm.publicKeyFromSeed(input)
            assertEquals(size, publicKey.size)
            assertContentEquals(digest.hexToByteArray(), primitives.sha256(publicKey))
        }
        val mlDsa65 = primitives.mlDsa65
        val mlDsa87 = primitives.mlDsa87
        checkKey(mlDsa65, seed, 1952, "d666806e11cee19a7c989f7445f90dd419cf4d2d51db8c0fdb4c0f0a542238c9")
        checkKey(mlDsa65, otherSeed, 1952, "0752c1240defdfb785f9f6ec5313d11c3134c9f1cb91041dc615e1889e6553b2")
        checkKey(mlDsa87, seed, 2592, "91dc389cfaa01470b7f66eee45a4ae9026d154817c754dfe22298b3fa241ffcd")
        checkKey(mlDsa87, otherSeed, 2592, "fe635644047593b51e6c0c3fc1d59a50e0187e572c08c9548072e56cb3bd400e")
    }

    @Test
    fun aSeedOfAnotherSizeIsRejected() {
        for (algorithm in algorithms) {
            for (size in listOf(0, 31, 33, 64)) {
                val failure = assertFailsWith<NativeCryptoException> {
                    algorithm.publicKeyFromSeed(ByteArray(size))
                }
                assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, failure.code)
            }
        }
    }

    @Test
    fun aSignatureVerifiesUnderTheKeyOfItsSeedOnly() {
        val message = "message".encodeToByteArray()
        val oversized = ByteArray(NativeCrypto.MAX_CONTROL_ENVELOPE_BYTES + 1)
        for ((algorithm, size) in listOf(primitives.mlDsa65 to 3309, primitives.mlDsa87 to 4627)) {
            val publicKey = algorithm.publicKeyFromSeed(seed)
            val signature = algorithm.sign(seed, message)
            assertEquals(size, signature.size)
            assertTrue(algorithm.verify(publicKey, message, signature))
            assertFalse(algorithm.verify(publicKey, "other".encodeToByteArray(), signature))
            val other = algorithm.publicKeyFromSeed(ByteArray(32))
            assertFalse(algorithm.verify(other, message, signature))
            assertFalse(algorithm.verify(publicKey, message, signature.copyOf(size - 1)))
            assertFalse(algorithm.verify(publicKey.copyOf(publicKey.size - 1), message, signature))
            // Above the native envelope's limit, rejected without a native call.
            assertFalse(algorithm.verify(oversized, message, signature))
            assertFalse(algorithm.verify(publicKey, message, oversized))
            val again = algorithm.sign(seed, message)
            assertFalse(signature.contentEquals(again))
            assertTrue(algorithm.verify(publicKey, message, again))
        }
    }

    @Test
    fun parameterSetsCannotBeInterchanged() {
        val message = "message".encodeToByteArray()
        for (algorithm in algorithms) {
            val other = algorithms.single { it !== algorithm }
            val key = algorithm.publicKeyFromSeed(seed)
            val signature = algorithm.sign(seed, message)
            assertFalse(other.verify(key, message, signature))
            assertFalse(other.verify(other.publicKeyFromSeed(seed), message, signature))
        }
    }
}
