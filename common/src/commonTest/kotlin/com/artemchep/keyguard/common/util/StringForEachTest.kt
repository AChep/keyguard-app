package com.artemchep.keyguard.common.util

import kotlin.test.Test
import kotlin.test.assertEquals

class StringForEachTest {
    @Test
    fun `preserves order for mixed code points`() {
        val emoji = "\uD83D\uDE00"

        val result = "a${emoji}\u00E9$emoji".asCodePointsSequence().toList()

        assertEquals(listOf("a", emoji, "\u00E9", emoji), result)
    }

    @Test
    fun `yields unmatched surrogates individually`() {
        val highSurrogate = "\uD83D"
        val lowSurrogate = "\uDE00"

        val result = "${highSurrogate}x${lowSurrogate}".asCodePointsSequence().toList()

        assertEquals(listOf(highSurrogate, "x", lowSurrogate), result)
    }
}
