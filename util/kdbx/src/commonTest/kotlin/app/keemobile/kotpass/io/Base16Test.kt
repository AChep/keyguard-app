package app.keemobile.kotpass.io

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Base16Test {
    @Test
    fun mixedCaseInputAndLowercaseOutput() {
        assertContentEquals(byteArrayOf(), "".decodeHexToArray())
        val bytes = byteArrayOf(0, 15, -128, -1)
        assertContentEquals(bytes, "000F80fF".decodeHexToArray())
        assertEquals("000f80ff", bytes.encodeHex())
    }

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
