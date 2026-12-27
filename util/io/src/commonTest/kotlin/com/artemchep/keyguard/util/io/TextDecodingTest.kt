package com.artemchep.keyguard.util.io

import kotlin.test.Test
import kotlin.test.assertEquals

class TextDecodingTest {
    @Test
    fun honorsByteOrderMarks() {
        val text = "naïve €"
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertEquals(text, decodeTextDetectingEncoding(bom + text.encodeToByteArray()))
        assertEquals(text, decodeTextDetectingEncoding(utf16(text, littleEndian = true)))
        assertEquals(text, decodeTextDetectingEncoding(utf16(text, littleEndian = false)))
        assertEquals(text, decodeTextDetectingEncoding(text.encodeToByteArray()))
    }

    @Test
    fun textThatIsNotUtf8DecodesAsWindows1252() {
        // "café €" as a spreadsheet application saves it on Windows.
        val bytes = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x20, 0x80.toByte())
        assertEquals("café €", decodeTextDetectingEncoding(bytes))

        // 0x80..0x9F, the bytes that differ from ISO-8859-1, from Unicode's CP1252 table. The five
        // that it leaves undefined become the replacement character.
        val high = ByteArray(32) { index -> (0x80 + index).toByte() }
        assertEquals(
            "\u20AC\uFFFD\u201A\u0192\u201E\u2026\u2020\u2021" +
                "\u02C6\u2030\u0160\u2039\u0152\uFFFD\u017D\uFFFD" +
                "\uFFFD\u2018\u2019\u201C\u201D\u2022\u2013\u2014" +
                "\u02DC\u2122\u0161\u203A\u0153\uFFFD\u017E\u0178",
            decodeTextDetectingEncoding(high),
        )
    }

    private fun utf16(
        text: String,
        littleEndian: Boolean,
    ): ByteArray {
        val bom = if (littleEndian) {
            byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        } else {
            byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        }
        val body = text.flatMap { char ->
            val hi = (char.code shr 8).toByte()
            val lo = (char.code and 0xFF).toByte()
            if (littleEndian) listOf(lo, hi) else listOf(hi, lo)
        }
        return bom + body.toByteArray()
    }
}
