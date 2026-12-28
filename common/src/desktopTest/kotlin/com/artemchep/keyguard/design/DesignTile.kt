package com.artemchep.keyguard.design

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.paragraph.FontCollection
import org.jetbrains.skia.paragraph.ParagraphBuilder
import org.jetbrains.skia.paragraph.ParagraphStyle
import org.jetbrains.skia.paragraph.TextStyle
import kotlin.math.ceil

/** A frame on the sheet, in dp. The frame is empty below the [contentHeight]. */
internal class DesignTile(
    val label: String,
    val image: Image,
    val width: Int,
    val height: Int,
    val contentHeight: Int,
)

private const val SHEET_MAX_SIZE = 2000f
private const val GAP = 24f
private const val LABEL_HEIGHT = 28f
private const val LABEL_SIZE = 18f
private const val EMPTY_TAIL = 24
private const val SHEET_COLOR = 0xFF_80_80_80.toInt()

private class SheetRow(val tiles: List<DesignTile>) {
    val width = tiles.sumOf { it.width } + GAP * (tiles.size - 1)

    /** The empty space below the tiles of a row is cut. */
    val tileHeight = tiles.maxOf { minOf(it.contentHeight + EMPTY_TAIL, it.height) }
}

/** Puts the [tiles] on one image, as large as it can be read in one look. */
internal fun drawSheet(tiles: List<DesignTile>): Image {
    val (rows, scale) = tiles.indices
        .map { last ->
            // The row with the first tiles sets the width of the sheet.
            layoutRows(tiles, maxWidth = tiles.take(last + 1).sumOf { it.width } + GAP * last)
        }
        .map { rows -> rows to sheetScale(rows) }
        .maxBy { (_, scale) -> scale }
    val width = ceil(sheetWidth(rows) * scale).toInt()
    val height = ceil(sheetHeight(rows) * scale).toInt()
    return Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.clear(SHEET_COLOR)
        surface.canvas.scale(scale, scale)
        drawRows(surface.canvas, rows)
        surface.makeImageSnapshot()
    }
}

private fun layoutRows(
    tiles: List<DesignTile>,
    maxWidth: Float,
): List<SheetRow> {
    val rows = mutableListOf(mutableListOf<DesignTile>())
    tiles.forEach { tile ->
        val row = rows.last()
        val fits = row.sumOf { it.width } + GAP * row.size + tile.width <= maxWidth
        if (row.isEmpty() || fits) row.add(tile) else rows.add(mutableListOf(tile))
    }
    return rows.map(::SheetRow)
}

private fun sheetWidth(rows: List<SheetRow>) = rows.maxOf { it.width } + GAP * 2

private fun sheetHeight(rows: List<SheetRow>) = rows.map { it.tileHeight + LABEL_HEIGHT + GAP }.sum() + GAP

private fun sheetScale(rows: List<SheetRow>): Float =
    minOf(SHEET_MAX_SIZE / sheetWidth(rows), SHEET_MAX_SIZE / sheetHeight(rows), DESIGN_DENSITY)

private fun drawRows(
    canvas: Canvas,
    rows: List<SheetRow>,
) {
    val sampling = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)
    var top = GAP
    rows.forEach { row ->
        var left = GAP
        row.tiles.forEach { tile ->
            drawLabel(canvas, tile.label, left, top)
            val source = Rect.makeWH(
                tile.width * DESIGN_DENSITY,
                row.tileHeight * DESIGN_DENSITY,
            )
            val target = Rect.makeXYWH(
                left,
                top + LABEL_HEIGHT,
                tile.width.toFloat(),
                row.tileHeight.toFloat(),
            )
            canvas.drawImageRect(tile.image, source, target, sampling, null, true)
            left += tile.width + GAP
        }
        top += row.tileHeight + LABEL_HEIGHT + GAP
    }
}

private fun drawLabel(
    canvas: Canvas,
    text: String,
    left: Float,
    top: Float,
) {
    val fonts = FontCollection().setDefaultFontManager(FontMgr.default)
    val style = TextStyle().setColor(Color.WHITE).setFontSize(LABEL_SIZE)
    ParagraphBuilder(ParagraphStyle(), fonts)
        .pushStyle(style)
        .addText(text)
        .build()
        .layout(SHEET_MAX_SIZE)
        .paint(canvas, left, top)
}

/**
 * The height of the image without the empty rows at its bottom, in pixels. The whole height if
 * the top is empty too, so that a dialog stays in the middle of its window.
 */
internal fun Image.contentHeight(): Int = Bitmap.makeFromImage(this).use { bitmap ->
    val pixels = checkNotNull(bitmap.readPixels())
    val stride = pixels.size / height
    val background = pixels.copyOfRange(pixels.size - BYTES_PER_PIXEL, pixels.size)
    val isContent = { index: Int -> pixels[index] != background[index % BYTES_PER_PIXEL] }
    val first = pixels.indices.firstOrNull(isContent) ?: return@use 0
    val last = pixels.indices.last(isContent)
    if (first / stride > height / 4) height else last / stride + 1
}

private const val BYTES_PER_PIXEL = 4
