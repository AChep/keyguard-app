package com.artemchep.keyguard.android.autofill.v2.util

import org.junit.Assert.assertEquals
import org.junit.Test

class AhoCorasickAutomatonTest {
    @Test
    fun `multiple matched patterns are ORed together`() {
        val automaton =
            automatonOf(
                "user" to TAG_A,
                "mail" to TAG_B,
                "otp" to TAG_C,
            )

        assertEquals(TAG_A or TAG_B, automaton.match("preferred user mail field"))
    }

    @Test
    fun `duplicate pattern additions OR their tags`() {
        val automaton =
            AhoCorasickAutomaton
                .Builder()
                .addPattern("login", TAG_A)
                .addPattern("login", TAG_B)
                .build()

        assertEquals(TAG_A or TAG_B, automaton.match("login"))
    }

    @Test
    fun `overlapping patterns all contribute to the result`() {
        val automaton =
            automatonOf(
                "he" to TAG_A,
                "she" to TAG_B,
                "hers" to TAG_C,
            )

        assertEquals(TAG_A or TAG_B or TAG_C, automaton.match("ushers"))
    }

    @Test
    fun `failure link propagation reports suffix keyword matches`() {
        val automaton =
            automatonOf(
                "abcd" to TAG_A,
                "bcd" to TAG_B,
                "cd" to TAG_C,
            )

        assertEquals(TAG_A or TAG_B or TAG_C, automaton.match("xxabcdyy"))
    }

    @Test
    fun `scanner recovers after mismatch and continues matching`() {
        val automaton =
            automatonOf(
                "abcd" to TAG_A,
                "bce" to TAG_B,
            )

        assertEquals(TAG_B, automaton.match("abce"))
    }

    @Test
    fun `repeated matches do not change the final bitmask beyond the matched tag`() {
        val automaton = automatonOf("ha" to TAG_A)

        assertEquals(TAG_A, automaton.match("hahaha"))
    }

    private fun automatonOf(vararg patterns: Pair<String, Long>): AhoCorasickAutomaton =
        AhoCorasickAutomaton
            .Builder()
            .apply {
                patterns.forEach { (pattern, tag) ->
                    addPattern(pattern, tag)
                }
            }
            .build()

    private companion object {
        const val TAG_A = 1L shl 0
        const val TAG_B = 1L shl 1
        const val TAG_C = 1L shl 2
    }
}
