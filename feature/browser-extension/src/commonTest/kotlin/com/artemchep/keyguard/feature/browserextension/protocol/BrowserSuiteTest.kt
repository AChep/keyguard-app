package com.artemchep.keyguard.feature.browserextension.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class BrowserSuiteTest {
    @Test
    fun `only classical and signed suites are enabled`() {
        val suites = BrowserSuite.enabled
        assertEquals(listOf(6, 3), suites.ids)
        assertNull(suites.parse(byteArrayOf(5)))
        assertNull(suites.parse(byteArrayOf(0, 5, 2, 5, 3, 2, 6, 3)))
        assertNull(suites.select(listOf(5), 1))
        assertEquals(BrowserSuite.XX, suites.select(listOf(5, 3), 1))
        assertNull(suites.select(listOf(5, 3), 2))
        assertEquals(BrowserSuite.SIGNED, suites.select(listOf(3, 5, 6), 2))
    }

    @Test
    fun `a future suite upgrades directly regardless of numeric ID`() {
        val future = BrowserSuite.SIGNED.copy(id = 1, generation = 4, prefix = "test-only")
        val suites = BrowserSuites(listOf(BrowserSuite.SIGNED, future, BrowserSuite.XX))
        assertEquals(future, suites.select(listOf(3, 6, 1), 3))
        assertEquals(BrowserSuite.SIGNED, suites.select(listOf(3, 6, 8), 3))
        assertNull(suites.select(listOf(3, 6), 4))
        val frame = byteArrayOf(0, 1, 3, 3, 6, 1, 3, 1, 6, 3)
        val selected = checkNotNull(suites.parse(frame))
        assertEquals(future, selected.suite)
        assertContentEquals(frame, selected.binding)
        assertEquals(false, selected.negotiate(offer("3,6,1"), listOf(3, 6, 1)).discovery)
        assertNull(BrowserSuite.enabled.parse(frame))
    }

    @Test
    fun `the extension offer breaks ties even if the app lists suites in a different order`() {
        val replacement = BrowserSuite.SIGNED.copy(id = 9, prefix = "replacement")
        val suites = BrowserSuites(listOf(replacement, BrowserSuite.SIGNED))
        assertEquals(BrowserSuite.SIGNED, suites.select(listOf(6, 9), 3))
        assertEquals(replacement, suites.select(listOf(9, 6), 3))
        val frame = byteArrayOf(0, 6, 2, 6, 9, 2, 9, 6)
        val selected = checkNotNull(suites.parse(frame))
        assertEquals(false, selected.negotiate(offer("6,9"), listOf(6, 9)).discovery)
        assertNull(suites.parse(frame.copyOf().apply { this[1] = 9 }))
        assertFailsWith<IllegalArgumentException> {
            BrowserSuites(listOf(replacement.copy(identity = BrowserIdentityProfile.X25519), BrowserSuite.SIGNED))
        }
        assertNull(suites.parse(byteArrayOf(3)))
        assertNull(suites.select(listOf(3), 1))

        val retired = BrowserSuites(listOf(replacement, BrowserSuite.XX))
        val selection = checkNotNull(retired.parse(byteArrayOf(3)))
        val agreement = selection.negotiate(offer("9,6,3"))
        assertEquals(true, agreement.discovery)
        assertEquals(9, agreement.response(false, BrowserVaultState.LOCKED).selectedSuite)
    }

    @Test
    fun `only the agreed choice and the exact original offers can complete an upgrade`() {
        val suites = BrowserSuite.enabled
        val frame = byteArrayOf(0, 6, 2, 6, 3, 2, 6, 3)
        val selected = checkNotNull(suites.parse(frame))
        val ids = listOf(6, 3)
        assertEquals(false, selected.negotiate(offer("6,3"), ids).discovery)
        assertFailsWith<BrowserRequestException> { selected.negotiate(offer("6,3")) }
        assertFailsWith<BrowserRequestException> { selected.negotiate(offer("3,6"), listOf(3, 6)) }
        assertNull(suites.parse(frame.copyOf(7)))
        assertNull(suites.parse(frame + 0.toByte()))
        assertNull(suites.parse(frame.copyOf().apply { this[1] = 3 }))
        assertNull(suites.parse(frame.copyOf().apply { this[4] = 6 }))
        assertNull(suites.parse(frame.copyOf().apply { this[6] = 9 }))
        val direct = checkNotNull(suites.parse(byteArrayOf(3)))
        for (ids in listOf("", "3,3", "3,0", "3,256", "\"3\"")) {
            assertFailsWith<BrowserRequestException> { direct.negotiate(offer(ids)) }
        }
    }

    private fun offer(ids: String) = BrowserMessages.parseRequest(
        """{"id":1,"type":"hello","protocol":2,"capabilities":[],"supported_suites":[$ids]}""".encodeToByteArray(),
    )
}
