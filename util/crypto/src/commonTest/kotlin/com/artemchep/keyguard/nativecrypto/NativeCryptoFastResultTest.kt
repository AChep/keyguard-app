package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertEquals

/** How a C bridge's fast results are read: the AES calls, and the direct digest. */
class NativeCryptoFastResultTest {
    @Test
    fun aesResultsKeepTheirStatusesAndTurnTheRestIntoInternal() {
        listOf(
            Case(status = 0, length = 16uL, expected = 0 to 16, cleared = false),
            Case(status = 0, length = 33uL, expected = INTERNAL to 0, cleared = true),
            Case(status = 6, length = 0uL, expected = 6 to 0, cleared = true),
            Case(status = 10, length = 0uL, expected = 10 to 0, cleared = true),
            Case(status = 6, length = 1uL, expected = INTERNAL to 0, cleared = true),
            Case(status = 11, length = 0uL, expected = INTERNAL to 0, cleared = true),
            Case(status = UNSUPPORTED, length = 0uL, expected = INTERNAL to 0, cleared = true),
            Case(status = -1, length = 0uL, expected = INTERNAL to 0, cleared = true),
            Case(status = 0, length = ULong.MAX_VALUE, expected = INTERNAL to 0, cleared = true),
        ).forEach { case ->
            var cleared = false
            val result = normalizeNativeCryptoFastResult(case.status, case.length, maximumOutputLength = 32) {
                cleared = true
            }
            assertEquals(case.expected, result.unpacked(), "$case")
            assertEquals(case.cleared, cleared, "$case")
        }
    }

    @Test
    fun aDigestKeepsUnsupportedWithNoLengthAndClearsItsOutput() {
        listOf(
            Case(status = 0, length = 32uL, expected = 0 to 32, cleared = false),
            Case(status = UNSUPPORTED, length = 0uL, expected = UNSUPPORTED to 0, cleared = true),
            Case(status = UNSUPPORTED, length = 32uL, expected = INTERNAL to 0, cleared = true),
            Case(status = 3, length = 0uL, expected = 3 to 0, cleared = true),
            Case(status = 11, length = 0uL, expected = INTERNAL to 0, cleared = true),
            Case(status = 13, length = 0uL, expected = INTERNAL to 0, cleared = true),
        ).forEach { case ->
            val digest = ByteArray(32) { 0x21 }
            val result = normalizeNativeCryptoSha256PrefixedResult(case.status, case.length, digest)
            assertEquals(case.expected, result.unpacked(), "$case")
            assertEquals(case.cleared, digest.all { it == 0.toByte() }, "$case")
        }
    }

    private data class Case(
        val status: Int,
        val length: ULong,
        val expected: Pair<Int, Int>,
        val cleared: Boolean,
    )

    private fun Long.unpacked(): Pair<Int, Int> = nativeCryptoFastStatusCode() to nativeCryptoFastOutputLength()

    private companion object {
        val INTERNAL = NativeCryptoErrorCode.INTERNAL.wireValue!!
        val UNSUPPORTED = NativeCryptoErrorCode.UNSUPPORTED_OPERATION.wireValue!!
    }
}
