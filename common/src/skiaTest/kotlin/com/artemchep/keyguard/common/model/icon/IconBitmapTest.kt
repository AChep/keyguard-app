package com.artemchep.keyguard.common.model.icon

import com.artemchep.keyguard.platform.icon.decodeIconBitmap
import com.artemchep.keyguard.platform.icon.normalizeIcon
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IconBitmapTest {
    @Test
    fun smallTransparentIconRoundTripsWithAlpha() {
        val pixels = intArrayOf(0, 0xffff00ff.toInt(), 0xff112233.toInt(), 0xff00ff00.toInt())
        val bytes = assertNotNull(encodeIcon(pixels, 2, 2))
        assertEquals(Base64.encode(bytes), normalizeIcon(bytes))
    }

    @Test
    fun fallbackResizeFitsInOneHiddenField() {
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
    }
}
