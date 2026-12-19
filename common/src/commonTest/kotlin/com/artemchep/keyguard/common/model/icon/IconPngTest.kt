package com.artemchep.keyguard.common.model.icon

import com.artemchep.keyguard.platform.icon.decodeIconBitmap
import com.artemchep.keyguard.platform.icon.normalizeIcon
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IconPngTest {
    @Test
    fun `small transparent icon round trips with alpha`() {
        val pixels = intArrayOf(0, 0xffff00ff.toInt(), 0xff112233.toInt(), 0xff00ff00.toInt())
        val bytes = assertNotNull(encodeIcon(pixels, 2, 2))
        val encoded = Base64.encode(bytes)
        assertTrue(IconPng.isValid(encoded))
        assertEquals(encoded, normalizeIcon(bytes))
        assertFalse(IconPng.isValid(encoded.trimEnd('=') + " "))
        assertFalse(IconPng.isValid(Base64.encode(bytes + 0)))
        for (i in bytes.indices) {
            val bad = bytes.copyOf()
            bad[i] = (bad[i].toInt() xor 1).toByte()
            assertFalse(IconPng.isValid(Base64.encode(bad)), "byte $i")
        }
    }

    @Test
    fun `adaptive palette and fallback resize stay within a single hidden field`() {
        val random = Random(100)
        val pixels = IntArray(64 * 64) { random.nextInt() or 0xff000000.toInt() }
        val source = okio.Buffer()
        repeat(64) { y ->
            source.writeByte(0)
            repeat(64) { x -> source.writeInt(pixels[y * 64 + x].rotateLeft(8)) }
        }
        val input = IconPng.encode(64, 64, source, null)
        assertTrue(input.size > IconPng.MAX_BYTES)
        val png = assertNotNull(normalizeIcon(input))
        assertTrue(IconPng.isValid(png))
        assertTrue(Base64.decode(png).size <= 2048)
        assertTrue(png.length <= 2732)
        assertTrue(decodeIconBitmap(Base64.decode(png)).width in 32..64)
        assertFalse(IconPng.isValid(Base64.encode(ByteArray(2049))))
        assertFalse(IconPng.isValid("A".repeat(2733)))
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
