package com.artemchep.keyguard.feature.nativeaccount.model

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class IdTest {
    @Test
    fun `ids compare as unsigned big endian numbers`() {
        val ids = listOf("00000007", "0000ff00", "7fffffff", "80000000", "ffffffff").map(Id::parseHex)
        assertEquals(ids, listOf(ids[3], ids[0], ids[4], ids[2], ids[1]).sorted())
        assertTrue(Id.parseHex("80") > Id.parseHex("7f"), "a high bit is not a sign")
    }

    @Test
    fun `ids of 32 bytes compare by their first differing byte`() {
        val low = Id.of(ByteArray(32) { if (it == 31) 0x01 else 0x00 })
        val high = Id.of(ByteArray(32) { if (it == 0) 0x01 else 0x00 })
        assertTrue(low < high)
        assertEquals(0, low.compareTo(Id.of(low.toByteArray())))
    }

    @Test
    fun `of two ids that agree as far as the shorter goes the shorter is the smaller`() {
        assertTrue(Id.parseHex("abcd") < Id.parseHex("abcd00"))
    }

    @Test
    fun `equal bytes make equal ids`() {
        val a = Id.parseHex("2265b1f5")
        val b = Id.of(byteArrayOf(0x22, 0x65, 0xb1.toByte(), 0xf5.toByte()))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertEquals("2265b1f5", b.toString())
        assertNotEquals(a, Id.parseHex("002265b1f5"))
    }

    @Test
    fun `an id keeps its own copy of the bytes`() {
        val bytes = byteArrayOf(1, 2, 3)
        val id = Id.of(bytes)
        bytes[0] = 9
        id.toByteArray()[1] = 9
        assertContentEquals(byteArrayOf(1, 2, 3), id.toByteArray())
    }

    @Test
    fun `an id has bytes`() {
        assertFailsWith<IllegalArgumentException> { Id.of(ByteArray(0)) }
    }
}
