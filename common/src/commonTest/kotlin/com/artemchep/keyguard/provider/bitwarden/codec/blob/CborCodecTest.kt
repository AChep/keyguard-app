package com.artemchep.keyguard.provider.bitwarden.codec.blob

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class CborCodecTest {
    @Test
    fun `reads and writes every kind of item`() {
        // RFC 8949, appendix A.
        val vectors = listOf(
            "00" to CborValue.Integer(0uL),
            "17" to CborValue.Integer(23uL),
            "1818" to CborValue.Integer(24uL),
            "1903e8" to CborValue.Integer(1000uL),
            "1a000f4240" to CborValue.Integer(1_000_000uL),
            "1b000000e8d4a51000" to CborValue.Integer(1_000_000_000_000uL),
            "1bffffffffffffffff" to CborValue.Integer(ULong.MAX_VALUE),
            "20" to CborValue.of(-1),
            "3863" to CborValue.of(-100),
            "3903e7" to CborValue.of(-1000),
            "40" to CborValue.Bytes(ByteArray(0)),
            "4401020304" to CborValue.Bytes(byteArrayOf(1, 2, 3, 4)),
            "60" to CborValue.Text(""),
            "6449455446" to CborValue.Text("IETF"),
            "62c3bc" to CborValue.Text("ü"),
            "80" to CborValue.Array(emptyList()),
            "83010203" to CborValue.Array(listOf(1uL, 2uL, 3uL).map { CborValue.Integer(it) }),
            "a0" to CborValue.Map(emptyList()),
            "a26161016162820203" to CborValue.map(
                "a" to CborValue.Integer(1uL),
                "b" to CborValue.Array(listOf(CborValue.Integer(2uL), CborValue.Integer(3uL))),
            ),
            "c074323031332d30332d32315432303a30343a30305a" to CborValue.Tag(
                number = 0uL,
                value = CborValue.Text("2013-03-21T20:04:00Z"),
            ),
            "f4" to CborValue.False,
            "f5" to CborValue.True,
            "f6" to CborValue.Null,
            "f7" to CborValue.Simple(0xf7.toByte()),
            "f8ff" to CborValue.Simple(0xf8.toByte(), byteArrayOf(-1)),
            "f93c00" to CborValue.Simple(0xf9.toByte(), byteArrayOf(0x3c, 0x00)),
            "fb3ff199999999999a" to CborValue.Simple(
                0xfb.toByte(),
                "3ff199999999999a".hexToByteArray(),
            ),
        )
        vectors.forEach { (hex, value) ->
            assertEquals(value, CborCodec.decode(hex.hexToByteArray()), hex)
            assertEquals(hex, CborCodec.encode(value).toHexString(), hex)
        }
    }

    @Test
    fun `keeps the order of a map and tells its members by name`() {
        val map = CborCodec.decode("a3616201616102616303".hexToByteArray()) as CborValue.Map
        assertEquals(listOf("b", "a", "c"), map.entries.map { (it.first as CborValue.Text).value })
        assertEquals(CborValue.Integer(2uL), map["a"])
        assertNull(map["d"])
        assertEquals("a3616201616102616303", CborCodec.encode(map).toHexString())
        // Maps with the same members in another order differ: the order is kept.
        assertNotEquals(
            CborValue.map("a" to CborValue.Null, "b" to CborValue.Null),
            CborValue.map("b" to CborValue.Null, "a" to CborValue.Null),
        )
    }

    @Test
    fun `writes the shortest form of an integer`() {
        // The same number in a longer form reads, and is written back short.
        assertContentEquals(
            "0a".hexToByteArray(),
            CborCodec.encode(CborCodec.decode("1b000000000000000a".hexToByteArray())),
        )
        assertEquals(CborValue.Integer(9uL, negative = true), CborValue.of(-10))
        assertEquals(CborValue.Integer(5uL), CborValue.of(5))
    }

    @Test
    fun `rejects malformed and trailing data and indefinite lengths`() {
        listOf(
            // Nothing at all, and an item that ends too early.
            "",
            "18",
            "6449",
            "8201",
            "a16161",
            // Data after the first item.
            "0000",
            // Indefinite lengths and a break without one.
            "5f4101ff",
            "7f6161ff",
            "9f01ff",
            "bf616101ff",
            "ff",
            // Reserved forms of the argument.
            "1c",
            "fc",
            // A length beyond the data.
            "9a00010000",
            "5b0000000100000000",
            // Text that is not UTF-8.
            "62c328",
        ).forEach { hex ->
            assertFailsWith<IllegalArgumentException>(hex) {
                CborCodec.decode(hex.hexToByteArray())
            }
        }
        // Thirty-four arrays inside of each other.
        val nested = ByteArray(34) { 0x81.toByte() } + byteArrayOf(0x00)
        assertFailsWith<IllegalArgumentException> { CborCodec.decode(nested) }
    }
}
