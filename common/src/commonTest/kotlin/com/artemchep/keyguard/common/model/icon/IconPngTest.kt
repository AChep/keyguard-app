package com.artemchep.keyguard.common.model.icon

import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IconPngTest {
    @Test
    fun `transparent icon passes validation and corruptions are rejected`() {
        val pixels = intArrayOf(0, 0xffff00ff.toInt(), 0xff112233.toInt(), 0xff00ff00.toInt())
        val bytes = assertNotNull(encodeIcon(pixels, 2, 2))
        val encoded = Base64.encode(bytes)
        assertTrue(IconPng.isValid(encoded))
        assertFalse(IconPng.isValid(encoded.trimEnd('=') + " "))
        assertFalse(IconPng.isValid(Base64.encode(bytes + 0)))
        for (i in bytes.indices) {
            val bad = bytes.copyOf()
            bad[i] = (bad[i].toInt() xor 1).toByte()
            assertFalse(IconPng.isValid(Base64.encode(bad)), "byte $i")
        }
    }

    @Test
    fun `writes standard checksums for the RGBA header and empty end chunk`() {
        val bytes = IconPng.encode(1, 1, okio.Buffer().write(ByteArray(5)), null)
        // The 13-byte IHDR payload follows the signature, length and chunk type.
        assertEquals("1f15c489", bytes.toHexString(29, 33))
        assertEquals("ae426082", bytes.toHexString(bytes.size - 4, bytes.size))
    }

    @Test
    fun `adaptive palette stays within a single hidden field`() {
        val random = Random(100)
        val pixels = IntArray(32 * 32) { random.nextInt() or 0xff000000.toInt() }
        val png = assertNotNull(encodeIcon(pixels, 32, 32))
        assertTrue(png.size <= IconPng.MAX_BYTES)
        assertTrue(IconPng.isValid(Base64.encode(png)))
        assertFalse(IconPng.isValid(Base64.encode(ByteArray(2049))))
        assertFalse(IconPng.isValid("A".repeat(2733)))
        // A well-formed image with every chunk below the limit, but not the sum.
        val lines = okio.Buffer()
        repeat(44) { lines.writeByte(0).write(random.nextBytes(44)) }
        val palette = IntArray(256) { it or 0xff000000.toInt() }
        val large = IconPng.encode(44, 44, lines, palette)
        assertTrue(large.size > IconPng.MAX_BYTES)
        assertFalse(IconPng.isValid(Base64.encode(large)))
    }

    @Test
    fun `invalid dimensions and scanlines are rejected even with valid checksums`() {
        val lines = okio.Buffer().write(ByteArray(1 + 65 * 4))
        assertFalse(IconPng.isValid(Base64.encode(IconPng.encode(65, 1, lines, null))))
        for (line in listOf(ByteArray(4), ByteArray(6), byteArrayOf(5, 0, 0, 0, 0))) {
            val png = IconPng.encode(1, 1, okio.Buffer().write(line), null)
            assertFalse(IconPng.isValid(Base64.encode(png)))
        }
    }

    @Test
    fun `native references never cross account boundaries`() {
        val native = EntryImage.fromKeePass("a", kotlin.uuid.Uuid.random())
        val resolved = native.copy(png = "preview")
        assertEquals(native, resolved.forAccount("a"))
        assertEquals(EntryImage(png = "preview"), resolved.forAccount("b"))
        assertEquals(EntryImage.None, native.forAccount("b"))
    }
}
