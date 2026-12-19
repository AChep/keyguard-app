@file:Suppress("MagicNumber") // RGBA channel offsets and palette sizes.

package com.artemchep.keyguard.common.model.icon

import okio.Buffer

internal fun encodeIcon(pixels: IntArray, width: Int, height: Int): ByteArray? {
    require(width in 1..IconPng.MAX_SIDE && height in 1..IconPng.MAX_SIDE && pixels.size == width * height)
    val lines = Buffer()
    pixels.forEachIndexed { i, color ->
        if (i % width == 0) lines.writeByte(0)
        lines.writeInt(color.rotateLeft(8))
    }
    val full = IconPng.encode(width, height, lines, null)
    if (full.size <= IconPng.MAX_BYTES) return full

    // Split the widest color range first. Keep transparent pixels in their
    // own bucket so a heavily quantized icon never acquires a tinted backdrop.
    val colors = pixels.toList().groupingBy { it }.eachCount()
    val visible = colors.keys.filter { it ushr 24 != 0 }
    val transparent = visible.size < colors.size
    return listOf(256, 128, 64, 32, 16).firstNotNullOfOrNull { limit ->
        val boxes = splitColors(visible, if (transparent) limit - 1 else limit)
        val palette = mutableListOf<Int>()
        if (transparent) palette += 0
        val indices = mutableMapOf<Int, Int>()
        for (box in boxes) {
            box.colors.forEach { indices[it] = palette.size }
            palette += box.average(colors)
        }
        val indexed = Buffer()
        pixels.forEachIndexed { i, color ->
            if (i % width == 0) indexed.writeByte(0)
            indexed.writeByte(indices[color] ?: 0)
        }
        val png = IconPng.encode(width, height, indexed, palette.toIntArray())
        png.takeIf { it.size <= IconPng.MAX_BYTES }
    }
}

private fun splitColors(visible: List<Int>, budget: Int): List<ColorBox> {
    val boxes = mutableListOf<ColorBox>()
    if (visible.isNotEmpty()) boxes += ColorBox(visible)
    while (boxes.size < budget) {
        val box = boxes.maxByOrNull { it.range }?.takeIf { it.range > 0 } ?: break
        boxes.remove(box)
        val sorted = box.colors.sortedBy { it.channel(box.shift) }
        val mid = sorted.size / 2
        boxes += ColorBox(sorted.subList(0, mid))
        boxes += ColorBox(sorted.subList(mid, sorted.size))
    }
    return boxes
}

private fun Int.channel(shift: Int) = (this ushr shift) and 255

private class ColorBox(val colors: List<Int>) {
    private val channels = listOf(24, 16, 8, 0)
    val shift = channels.maxBy { spread(it) }
    val range = spread(shift)

    private fun spread(shift: Int) =
        colors.maxOf { it.channel(shift) } - colors.minOf { it.channel(shift) }

    fun average(counts: Map<Int, Int>): Int {
        val count = colors.sumOf { counts.getValue(it) }
        return channels.fold(0) { value, shift ->
            val sum = colors.sumOf { it.channel(shift) * counts.getValue(it) }
            (value shl 8) or ((sum + count / 2) / count)
        }
    }
}
