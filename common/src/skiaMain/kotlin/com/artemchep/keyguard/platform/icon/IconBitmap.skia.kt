package com.artemchep.keyguard.platform.icon

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.impl.use

internal actual fun decodeIconBitmap(data: ByteArray): ImageBitmap {
    Data.makeFromBytes(data).use { encoded ->
        Codec.makeFromData(encoded).use { codec ->
            checkIconDimensions(codec.width, codec.height)
        }
    }
    return Image.makeFromEncoded(data).use { it.toComposeImageBitmap() }
}

internal actual fun ImageBitmap.resizeIcon(width: Int, height: Int): ImageBitmap {
    val target = Bitmap()
    check(target.allocN32Pixels(width, height))
    requireNotNull(asSkiaBitmap().peekPixels()).use { src ->
        requireNotNull(target.peekPixels()).use { dst ->
            check(src.scalePixels(dst, SamplingMode.MITCHELL))
        }
    }
    return target.asComposeImageBitmap()
}
