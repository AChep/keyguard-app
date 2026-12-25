package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Exercise the size checks independently of the contents of each object. */
class PairingLimitTest {
    private val one = PublicBytes(byteArrayOf(0))

    @Test
    fun `a pairing takes up to 16 MiB across messages`() {
        val full = PublicBytes(ByteArray(262_144))
        checkBoundary(List(63) { full } + PublicBytes(ByteArray(262_143)))
    }

    @Test
    fun `a pairing takes up to 16384 objects across messages`() {
        checkBoundary(List(16_383) { one })
    }

    private fun checkBoundary(below: List<PublicBytes>) {
        var decoded = 0
        val reader = PairingBatch<Unit>(PAIRING_STATEMENTS_LIMIT, PAIRING_STATEMENTS_COUNT_LIMIT) {
            decoded++
            Read.Ok(Unit)
        }
        fun take(objects: List<PublicBytes>) = reader.take(objects) { PairingStep(end = PairingEnd.Failed(it)) }

        assertTrue(fitsPairing(below))
        PairingMessages.statements(below).forEach { assertNull(take(it.statements).end) }
        assertTrue(fitsPairing(below + one))
        assertNull(take(listOf(one)).end)
        assertFalse(fitsPairing(below + one + one))
        assertEquals(PairingEnd.Failed(PairingFailure.TooLarge), take(listOf(one)).end)
        assertEquals(below.size + 1, decoded)
        assertEquals(decoded, reader.bytes.size)
    }
}
