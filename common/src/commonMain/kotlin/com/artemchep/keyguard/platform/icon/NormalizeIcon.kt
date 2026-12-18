package com.artemchep.keyguard.platform.icon

import androidx.compose.ui.graphics.ImageBitmap
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.common.model.icon.encodeIcon
import kotlin.io.encoding.Base64
import kotlin.math.roundToInt

internal const val MAX_ICON_INPUT = 8 * 1024 * 1024

private const val MAX_SOURCE_SIDE = 8192
private const val MAX_SOURCE_PIXELS = 16_777_216
private val targetSizes = listOf(IconPng.MAX_SIDE, 48, 32)

internal fun checkIconDimensions(width: Int, height: Int) {
    require(width in 1..MAX_SOURCE_SIDE && height in 1..MAX_SOURCE_SIDE && width.toLong() * height <= MAX_SOURCE_PIXELS)
}

internal expect fun decodeIconBitmap(data: ByteArray): ImageBitmap

/** Only used for new files and changed KDBX assets. Never transcode a synced Bitwarden field. */
internal fun normalizeIcon(data: ByteArray): String? = runCatchingNonFatal {
    require(data.size in 1..MAX_ICON_INPUT)
    val original = decodeIconBitmap(data)
    for (side in targetSizes) {
        val bitmap = original.fitIcon(side)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.readPixels(pixels)
        val png = encodeIcon(pixels, bitmap.width, bitmap.height)
        if (png != null) return@runCatchingNonFatal Base64.encode(png)
    }
    null
}.getOrNull()

private fun ImageBitmap.fitIcon(side: Int): ImageBitmap {
    val longest = maxOf(width, height)
    if (longest <= side) return this
    val scale = side.toDouble() / longest
    return resizeIcon(
        (width * scale).roundToInt().coerceAtLeast(1),
        (height * scale).roundToInt().coerceAtLeast(1),
    )
}

// Sync and import can run before Compose has installed a graphics backend.
internal expect fun ImageBitmap.resizeIcon(width: Int, height: Int): ImageBitmap
