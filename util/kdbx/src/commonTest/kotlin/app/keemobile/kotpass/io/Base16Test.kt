package app.keemobile.kotpass.io

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Base16Test {
    @Test
    fun rejectsMalformedKeyData() {
        val odd = assertFailsWith<IllegalArgumentException> { "z".decodeHexToArray() }
        assertEquals("Invalid hex string length.", odd.message)
        for (invalid in listOf(' ', '+', 'z', '１')) {
            val error = assertFailsWith<IllegalArgumentException> { "${invalid}0".decodeHexToArray() }
            assertEquals("Unexpected hex char: $invalid", error.message)
        }
    }
}
