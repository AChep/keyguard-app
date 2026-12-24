package com.artemchep.keyguard.feature.entryicon

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.platform.icon.decodeIconBitmap
import kotlin.io.encoding.Base64

/** Decode only visible, bounded previews. Keep them out of the shared favicon disk cache. */
@Composable
internal fun rememberEntryImageBitmap(
    png: String,
): ImageBitmap? = remember(png) {
    runCatchingNonFatal { decodeIconBitmap(Base64.decode(png)) }.getOrNull()
}

@Composable
internal fun EntryImageView(
    png: String,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    val bitmap = rememberEntryImageBitmap(png)
    if (bitmap != null) {
        EntryImageView(
            bitmap = bitmap,
            modifier = modifier,
            label = label,
        )
    }
}

@Composable
internal fun EntryImageView(
    bitmap: ImageBitmap,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    Image(
        bitmap = bitmap,
        contentDescription = label,
        modifier = modifier,
        contentScale = ContentScale.Crop,
    )
}
