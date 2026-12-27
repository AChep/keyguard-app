package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class NativeCryptoPasswordWrapTest {
    private val prefix = "kg-test/v1/"
    private val password = "correct horse".encodeToByteArray()
    private val hw = ByteArray(32) { 0x77 }
    private val context = byteArrayOf(1, 2, 3)

    private fun wrap(
        secret: ByteArray,
        cost: NativePasswordWrapCost = NativePasswordWrapCost(),
    ) = NativeCrypto.primitives.passwordWrap(
        labelPrefix = prefix,
        password = password,
        hw = hw,
        context = context,
        cost = cost,
        secret = secret,
    )

    private fun unwrap(
        wrapped: ByteArray,
        parameters: NativePasswordWrapParameters,
        password: ByteArray = this.password,
        hw: ByteArray = this.hw,
        context: ByteArray = this.context,
    ) = NativeCrypto.primitives.passwordUnwrap(
        labelPrefix = prefix,
        password = password,
        hw = hw,
        context = context,
        parameters = parameters,
        wrapped = wrapped,
    )

    @Test
    fun aSecretWrappedAtTheFloorOpens() {
        val secret = ByteArray(32) { it.toByte() }
        val wrapping = wrap(secret)
        assertEquals(secret.size + 40, wrapping.wrapped.size)
        assertEquals(NativePasswordWrapParameters.SALT_BYTES, wrapping.parameters.salt.size)
        assertContentEquals(secret, unwrap(wrapping.wrapped, wrapping.parameters))
    }

    /** Opening accepts a cost below the floor, so the refusals do not run Argon2id at the floor each. */
    @Test
    fun aSecretOpensOnlyWithAllThatItWasWrappedWith() {
        val wrapped = CHEAP_WRAPPED.hexToByteArray()
        val salt = ByteArray(NativePasswordWrapParameters.SALT_BYTES) { (0x50 + it).toByte() }
        val cost = NativePasswordWrapCost(memoryKib = 64, iterations = 1, parallelism = 1)
        val parameters = NativePasswordWrapParameters(salt, cost)
        assertContentEquals(ByteArray(32) { it.toByte() }, unwrap(wrapped, parameters))
        val otherSalt = salt.copyOf().also { it[0] = (it[0] + 1).toByte() }
        listOf(
            { unwrap(wrapped, parameters, password = "correct horsE".encodeToByteArray()) },
            { unwrap(wrapped, parameters, hw = byteArrayOf()) },
            { unwrap(wrapped, parameters, context = byteArrayOf(1, 2, 4)) },
            { unwrap(wrapped, NativePasswordWrapParameters(otherSalt, cost)) },
        ).forEach { call ->
            val failure = assertFailsWith<NativeCryptoException> { call() }
            assertEquals(NativeCryptoErrorCode.AUTHENTICATION_FAILED, failure.code)
        }
    }

    @Test
    fun eachWrappingDrawsItsOwnSalt() {
        val first = wrap(byteArrayOf(1))
        val second = wrap(byteArrayOf(1))
        assertFalse(first.parameters.salt.contentEquals(second.parameters.salt))
    }

    @Test
    fun aCostBelowTheFloorIsInvalidWhenWrapping() {
        listOf(
            NativePasswordWrapCost(memoryKib = 64 * 1024 - 1),
            NativePasswordWrapCost(iterations = 2),
            NativePasswordWrapCost(parallelism = 3),
        ).forEach { weak ->
            val failure = assertFailsWith<NativeCryptoException> { wrap(byteArrayOf(1), weak) }
            assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, failure.code)
        }
    }

    @Test
    fun aCostAboveTheCeilingIsAResourceLimitInBothDirections() {
        listOf(
            NativePasswordWrapCost(memoryKib = NativePasswordWrapCost.MAX_MEMORY_KIB + 1),
            NativePasswordWrapCost(parallelism = NativePasswordWrapCost.MAX_PARALLELISM + 1),
            NativePasswordWrapCost(iterations = 16 * NativePasswordWrapCost.MIN_ITERATIONS + 1),
        ).forEach { heavy ->
            val wrapping = assertFailsWith<NativeCryptoException> { wrap(byteArrayOf(1), heavy) }
            assertEquals(NativeCryptoErrorCode.RESOURCE_LIMIT, wrapping.code)
            val opening = assertFailsWith<NativeCryptoException> {
                unwrap(ByteArray(41), NativePasswordWrapParameters(ByteArray(16), heavy))
            }
            assertEquals(NativeCryptoErrorCode.RESOURCE_LIMIT, opening.code)
        }
    }

    @Test
    fun aSaltOfAnotherSizeIsInvalidWhenOpening() {
        val failure = assertFailsWith<NativeCryptoException> {
            unwrap(ByteArray(41), NativePasswordWrapParameters(ByteArray(15), NativePasswordWrapCost()))
        }
        assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, failure.code)
    }

    private companion object {
        /** The bytes 0 to 31, wrapped by the Rust core with 64 KiB, one pass and one lane. */
        const val CHEAP_WRAPPED =
            "202122232425262728292a2b2c2d2e2f3031323334353637" +
                "9d597c8dccc0cd895ace64f1c1713afb2659bd27947b66fb6d1f8ed097ba1532" +
                "dffc05c2dca6d2e55c03ab032e8f8ee8"
    }
}
