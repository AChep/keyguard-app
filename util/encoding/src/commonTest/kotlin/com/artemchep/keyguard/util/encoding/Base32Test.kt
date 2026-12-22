package com.artemchep.keyguard.util.encoding

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class Base32Test {
    @Test
    fun allByteValuesAtEveryBlockBoundary() {
        val bytes = ByteArray(256) { it.toByte() }
        for (size in 0..bytes.size) {
            val input = bytes.copyOf(size)
            val encoded = Base32.encode(input, Base32.LOWER_CASE)
            assertContentEquals(input, Base32.decodeOrNull(encoded))
            assertEquals(encoded.uppercase(), Base32.encode(input, padded = true).trimEnd('='))
        }
    }

    @Test
    fun strictDecoderRejectsUnusedSymbolsAndNonzeroTrailingBits() {
        for (text in listOf("A", "AAA", "AAAAAA", "AB", "AAAB", "AAAAB", "AAAAAAB")) {
            assertNull(Base32.decodeOrNull(text), text)
            assertContentEquals(ByteArray(text.length * 5 / 8), Base32.decodeOrNull(text, checkTrailingBits = false))
        }
        for (text in listOf("A0", "A=", "A-", " A", "Aſ")) {
            assertNull(Base32.decodeOrNull(text, checkTrailingBits = false), text)
        }
    }
}
