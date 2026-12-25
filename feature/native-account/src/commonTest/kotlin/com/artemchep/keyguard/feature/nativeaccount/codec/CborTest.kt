package com.artemchep.keyguard.feature.nativeaccount.codec

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CborTest {
    private fun accepts(
        item: CborItem,
        hex: String,
    ) {
        assertEquals(hex, encodeCbor(item).toHexString(), "encoding of $item")
        assertEquals(Decoded.Item(item), decodeCbor(hex(hex)), "decoding of $hex")
    }

    private fun refuses(
        hex: String,
        why: String,
    ) {
        assertIs<Decoded.Refused>(decodeCbor(hex(hex)), why)
    }

    @Test
    fun `integers and lengths are written in their shortest form`() {
        accepts(CborUInt(0u), "00")
        accepts(CborUInt(23u), "17")
        accepts(CborUInt(24u), "1818")
        accepts(CborUInt(255u), "18ff")
        accepts(CborUInt(256u), "190100")
        accepts(CborUInt(65_535u), "19ffff")
        accepts(CborUInt(65_536u), "1a00010000")
        accepts(CborUInt(4_294_967_295u), "1affffffff")
        accepts(CborUInt(4_294_967_296u), "1b0000000100000000")
        accepts(CborUInt(ULong.MAX_VALUE), "1bffffffffffffffff")
        accepts(CborBytes(byteArrayOf()), "40")
        accepts(CborBytes(ByteArray(24)), "5818" + "00".repeat(24))
        accepts(CborText("häuser"), "6768c3a475736572")
        accepts(CborText(""), "60")
        accepts(CborBool(false), "f4")
        accepts(CborBool(true), "f5")
    }

    @Test
    fun `a map is written in ascending keys whatever the order it is given in`() {
        val map = CborMap(
            linkedMapOf(
                300uL to CborMap(mapOf(5uL to CborBytes("k".encodeToByteArray()))),
                1uL to CborUInt(1u),
                2uL to CborList(listOf(CborBool(true), CborBool(false))),
            ),
        )
        accepts(map, "a301010282f5f419012ca105416b")
    }

    @Test
    fun `sixteen arrays around an item are allowed and seventeen are not`() {
        val sixteen = (1..16).fold<Int, CborItem>(CborUInt(0u)) { inner, _ -> CborList(listOf(inner)) }
        accepts(sixteen, "81".repeat(16) + "00")
        refuses("81".repeat(17) + "00", "seventeen arrays")
        refuses("a101".repeat(17) + "00", "seventeen maps")
        val empty = (1..16).fold<Int, CborItem>(CborList(emptyList())) { inner, _ -> CborList(listOf(inner)) }
        accepts(empty, "81".repeat(16) + "80")
    }

    @Test
    fun `everything outside the subset is refused`() {
        mapOf(
            "1817" to "an integer in a longer form",
            "1900ff" to "an integer in two bytes that fits one",
            "1a0000ffff" to "an integer in four bytes that fits two",
            "1b00000000ffffffff" to "an integer in eight bytes that fits four",
            "5800" to "a length in a longer form",
            "a202000100" to "map keys out of order",
            "a201000100" to "a map key twice",
            "a1616100" to "a text key",
            "a1416100" to "a byte string key",
            "20" to "a negative integer",
            "f6" to "null",
            "f7" to "undefined",
            "f0" to "a simple value",
            "f820" to "a simple value in one byte",
            "f93c00" to "a half float",
            "fa3f800000" to "a float",
            "fb3ff0000000000000" to "a double",
            "c100" to "a tag",
            "9fff" to "an indefinite array",
            "5f4100ff" to "an indefinite byte string",
            "bfff" to "an indefinite map",
            "1c" to "a reserved additional information",
            "0000" to "trailing bytes",
            "4201" to "a truncated byte string",
            "8201" to "a truncated array",
            "a201" to "a truncated map",
            "9b0000000100000000" to "an array longer than the bytes",
            "" to "nothing",
        ).forEach { (hex, why) -> refuses(hex, why) }
    }

    @Test
    fun `invalid UTF-8 is refused after handing every copy to the caller for wiping`() {
        listOf(
            "61ff", // Invalid leading byte.
            "6180", // Isolated continuation.
            "62c080", "63e09fbf", "64f08fbfbf", // Overlong forms.
            "63eda080", "63edbfbf", // Surrogates.
            "64f4908080", // Above U+10FFFF.
            "62c241", "63e18041", "64f1808041", // Bad continuation.
            "61c2", "62e180", "63f18080", // Incomplete sequence in a complete string.
        ).forEach { text ->
            val copies = mutableListOf<ByteArray>()
            val encoded = hex("824101" + text)
            val decoded = decodeCbor(encoded, OBJECT_LIMIT) { copies += it }
            assertEquals(Decoded.Refused("text that is not UTF-8"), decoded, text)
            assertEquals(2, copies.size, text)
            assertContentEquals(byteArrayOf(1), copies.first(), text)
            assertContentEquals(hex(text.drop(2)), copies.last(), text)
            copies.forEach { it.fill(0) }
            assertContentEquals(hex("824101" + text), encoded, text)
        }
    }

    @Test
    fun `only a decoder of public bytes hands its byte strings over and a secret decode keeps copying`() {
        val inner = CborMap(mapOf(1uL to CborBytes(byteArrayOf(3, 4))))
        val encoded = encodeCbor(CborList(listOf(CborBytes(byteArrayOf(1, 2)), inner)))
        val public = strings(assertIs<Decoded.Item>(decodePublicCbor(encoded)).item)
        assertEquals(2, public.size)
        assertTrue(public.all { it.fresh })
        assertContentEquals(public.first().value, public.first().toId().toByteArray())
        assertFalse(CborBytes(byteArrayOf(1)).fresh)
        // An id or public bytes of a byte string that is not fresh is a copy of it.
        val copied = strings(assertIs<Decoded.Item>(decodeCbor(encoded)).item)
        assertTrue(copied.none { it.fresh })
        val id = copied.first().toId()
        val publicBytes = copied.last().toPublicBytes()
        copied.forEach { it.value.fill(9) }
        assertContentEquals(byteArrayOf(1, 2), id.toByteArray())
        assertContentEquals(byteArrayOf(3, 4), publicBytes.toByteArray())
        // A decode that hands its copies over for wiping keeps them as its byte strings: wiping them wipes those.
        val copies = mutableListOf<ByteArray>()
        val secret = strings(assertIs<Decoded.Item>(decodeCbor(encoded, OBJECT_LIMIT) { copies += it }).item)
        assertTrue(secret.none { it.fresh })
        assertEquals(secret.size, copies.size)
        copies.forEach { it.fill(0) }
        assertTrue(secret.all { string -> string.value.all { it == 0.toByte() } })
        assertContentEquals(hex("824201" + "02a1014203" + "04"), encoded)
    }

    private fun strings(item: CborItem): List<CborBytes> = when (item) {
        is CborBytes -> listOf(item)
        is CborList -> item.items.flatMap(::strings)
        is CborMap -> item.entries.values.flatMap(::strings)
        else -> emptyList()
    }

    @Test
    fun `valid UTF-8 at the boundaries decodes without replacement`() {
        accepts(CborText("\u007f\u0080\u07ff\u0800"), "687fc280dfbfe0a080")
        accepts(CborText("\ud7ff\ue000\ufffd\uffff"), "6ced9fbfee8080efbfbdefbfbf")
        accepts(CborText("\ud800\udc00\udbff\udfff"), "68f0908080f48fbfbf")
    }

    @Test
    fun `nothing larger than 262144 bytes is read`() {
        val largest = encodeCbor(CborBytes(ByteArray(OBJECT_LIMIT - 5)))
        assertEquals(OBJECT_LIMIT, largest.size)
        assertIs<Decoded.Item>(decodeCbor(largest))
        assertIs<Decoded.Refused>(decodeCbor(encodeCbor(CborBytes(ByteArray(OBJECT_LIMIT - 4)))))
    }

    @Test
    fun `the largest map key is allowed`() {
        accepts(CborMap(mapOf(ULong.MAX_VALUE to CborBool(true))), "a11bfffffffffffffffff5")
    }

    @Test
    fun `strings print no content`() {
        assertEquals("CborBytes(3 bytes)", CborBytes(byteArrayOf(1, 2, 3)).toString())
        assertEquals("CborText(6 chars)", CborText("secret").toString())
    }
}
