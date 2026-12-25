package com.artemchep.keyguard.feature.nativeaccount.account

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountFormatsTest {
    private val old = AccountFormats.Current
    private val staged = AccountFormats(setOf(1uL, 2uL), setOf(1uL))
    private val all = AccountFormats(setOf(1uL, 2uL, 3uL), setOf(1uL, 2uL, 3uL))

    @Test
    fun `the token tracks retained bytes and writers track signed settings`() {
        assertFalse(old.canOpen(null))
        assertFalse(old.canOpen(2uL))
        assertTrue(staged.canOpen(2uL))
        assertNull(staged.writer(2uL))
        assertFalse(staged.canRaise(1uL, 2uL))
        assertFalse(all.canRaise(1uL, 3uL))
        assertTrue(all.canRaise(1uL, 2uL))
        assertEquals(1uL, all.writer(1uL))
        assertEquals(2uL, all.writer(2uL))
        assertTrue(old.canOpen(all.storageAfter(1uL, 1uL)))
        assertFalse(old.canOpen(all.storageAfter(1uL, 2uL)))
        assertEquals(2uL, all.storageAfter(2uL, 1uL))
        assertEquals(FormatAdmission.Eligible, all.admission(1uL, 3uL))
        assertEquals(FormatAdmission.NewReader, old.admission(2uL, 2uL))
    }

    @Test
    fun `two verified transitions and later data converge in every delivery order`() {
        val versions = mapOf('A' to 1uL, 'B' to 2uL, 'C' to 3uL)
        for (order in listOf("ABC", "ACB", "BAC", "BCA", "CAB", "CBA")) {
            var minimum = 1uL
            val pending = mutableListOf<Char>()
            val applied = mutableListOf<Char>()
            for (item in order) {
                pending += item
                while (true) {
                    val eligible = pending.firstOrNull {
                        all.admission(versions.getValue(it), minimum) == FormatAdmission.Eligible
                    } ?: break
                    pending.remove(eligible)
                    applied += eligible
                    if (eligible != 'C') minimum = versions.getValue(eligible) + 1uL
                }
            }
            assertEquals(3uL, minimum)
            assertEquals("ABC", applied.joinToString(""))
        }
    }
}
