package com.artemchep.keyguard.feature.entryicon

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.platform.icon.decodeIconBitmap
import kotlin.io.encoding.Base64

/** Decode only visible, bounded previews. Keep them out of the shared favicon disk cache. */
@Composable
internal fun EntryImageView(
    png: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    fallback: @Composable () -> Unit = {},
) {
    val bitmap = remember(png) {
        runCatchingNonFatal { decodeIconBitmap(Base64.decode(png)) }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = label,
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
    } else {
        fallback()
    }
}
