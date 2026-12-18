@file:Suppress("MagicNumber") // PNG field sizes, color types and CRC polynomial.

package com.artemchep.keyguard.common.model.icon

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import kotlin.io.encoding.Base64
import okio.Buffer
import okio.Deflater
import okio.DeflaterSink
import okio.Inflater
import okio.InflaterSource
import okio.use

/** Wire format shared by sync and file transfers. No decoding into pixels during sync. */
internal object IconPng {
    const val MAX_SIDE = 64
    const val MAX_BYTES = 2048
    const val MAX_BASE64 = (MAX_BYTES + 2) / 3 * 4
    private const val SIGNATURE = -8552249625308161526L // 89 50 4e 47 0d 0a 1a 0a

    fun isValid(text: String): Boolean {
        if (text.length !in 1..MAX_BASE64) return false
        return runCatchingNonFatal {
            val bytes = Base64.decode(text)
            require(bytes.size <= MAX_BYTES && Base64.encode(bytes) == text)
            validate(Buffer().write(bytes))
            true
        }.getOrDefault(false)
    }

    private fun Buffer.chunk(expected: String): ByteArray {
        val size = readInt()
        require(size in 0..MAX_BYTES && readUtf8(4) == expected)
        val data = readByteArray(size.toLong())
        require(readInt() == crc(expected, data))
        return data
    }

    private fun Buffer.nextChunk(): String = peek().run {
        skip(4)
        readUtf8(4)
    }

    // Accept static, non-interlaced PNG. Reject unknown ancillary chunks, in
    // particular animation and compressed metadata, before invoking any renderer.
    private fun validate(input: Buffer) {
        require(input.readLong() == SIGNATURE)
        val header = Buffer().write(input.chunk("IHDR"))
        val width = header.readInt()
        val height = header.readInt()
        require(width in 1..MAX_SIDE && height in 1..MAX_SIDE)
        val depth = header.readByte().toInt()
        val type = header.readByte().toInt()
        require(header.readByte().toInt() == 0 && header.readShort().toInt() == 0 && header.exhausted())
        val channels = when (type) {
            0, 3 -> 1
            2 -> 3
            4 -> 2
            6 -> 4
            else -> error("Unsupported PNG color type")
        }
        require(depth == 8 || (type == 0 || type == 3) && depth in listOf(1, 2, 4))
        readPalette(input, type, depth)
        readScanlines(input, (width * depth * channels + 7) / 8, height)
    }

    private fun readPalette(input: Buffer, type: Int, depth: Int) {
        val metadata = mutableMapOf("sRGB" to 1, "gAMA" to 4, "pHYs" to 9, "cHRM" to 32)
        generateSequence { input.nextChunk().takeIf { it in metadata } }.forEach { name ->
            require(input.chunk(name).size == metadata.remove(name))
        }
        val paletteSize = if (type == 3) {
            val palette = input.chunk("PLTE")
            require(palette.size % 3 == 0 && palette.size / 3 in 1..(1 shl depth))
            palette.size / 3
        } else 0
        if (input.nextChunk() == "tRNS") {
            val count = input.chunk("tRNS").size
            require(type == 3 && count in 1..paletteSize || type == 0 && count == 2 || type == 2 && count == 6)
        }
    }

    private fun readScanlines(input: Buffer, stride: Int, height: Int) {
        val data = Buffer()
        while (input.nextChunk() == "IDAT") data.write(input.chunk("IDAT"))
        require(input.chunk("IEND").isEmpty() && input.exhausted())
        val expected = (stride + 1L) * height
        val pixels = Buffer()
        InflaterSource(data, Inflater(false)).use { source ->
            while (pixels.size <= expected && source.read(pixels, expected + 1 - pixels.size) != -1L) {
                // Read at most one byte beyond the expected scanlines.
            }
            require(pixels.size == expected && data.exhausted())
        }
        repeat(height) {
            require(pixels.readByte().toInt() in 0..4)
            pixels.skip(stride.toLong())
        }
    }

    fun encode(width: Int, height: Int, lines: Buffer, palette: IntArray?): ByteArray {
        val result = Buffer().writeLong(SIGNATURE)
        val header = Buffer().writeInt(width).writeInt(height)
            .writeByte(8).writeByte(if (palette == null) 6 else 3)
            .writeShort(0).writeByte(0)
        result.writeChunk("IHDR", header.readByteArray())
        if (palette != null) {
            val rgb = Buffer()
            palette.forEach { rgb.writeByte(it ushr 16).writeByte(it ushr 8).writeByte(it) }
            result.writeChunk("PLTE", rgb.readByteArray())
            val alphaSize = palette.indexOfLast { it ushr 24 < 255 } + 1
            if (alphaSize > 0) {
                result.writeChunk("tRNS", ByteArray(alphaSize) { (palette[it] ushr 24).toByte() })
            }
        }
        val compressed = Buffer()
        DeflaterSink(compressed, Deflater(9, false)).use { it.write(lines, lines.size) }
        result.writeChunk("IDAT", compressed.readByteArray())
        result.writeChunk("IEND", byteArrayOf())
        return result.readByteArray()
    }

    private fun Buffer.writeChunk(type: String, data: ByteArray) {
        writeInt(data.size).writeUtf8(type).write(data).writeInt(crc(type, data))
    }

    private val crcTable = IntArray(256) { n ->
        var v = n
        repeat(8) { v = (v ushr 1) xor if (v and 1 == 0) 0 else 0xedb88320.toInt() }
        v
    }

    private fun crc(type: String, data: ByteArray): Int {
        var value = -1
        fun update(byte: Int) {
            value = (value ushr 8) xor crcTable[(value xor byte) and 255]
        }
        type.forEach { update(it.code) }
        data.forEach { update(it.toInt()) }
        return value.inv()
    }
}
