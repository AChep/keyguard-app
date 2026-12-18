package com.artemchep.keyguard.platform.icon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap

private const val DECODE_SIDE = 256

internal actual fun decodeIconBitmap(data: ByteArray): ImageBitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    checkIconDimensions(options.outWidth, options.outHeight)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > DECODE_SIDE) {
        options.inSampleSize *= 2
    }
    return requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, options)).asImageBitmap()
}

internal actual fun ImageBitmap.resizeIcon(width: Int, height: Int): ImageBitmap =
    Bitmap.createScaledBitmap(asAndroidBitmap(), width, height, true).asImageBitmap()
