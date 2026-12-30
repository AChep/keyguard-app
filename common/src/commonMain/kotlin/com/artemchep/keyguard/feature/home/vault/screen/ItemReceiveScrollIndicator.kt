package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.MediumEmphasisAlpha

/** A code or note can fill its viewport exactly. Show that there is more before the first scroll. */
@Composable
internal fun Modifier.receiveScrollIndicator(state: ScrollableState): Modifier {
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = MediumEmphasisAlpha)
    return drawBehind {
        val indicator = state.scrollIndicatorState ?: return@drawBehind
        val viewport = indicator.viewportSize
        val range = indicator.contentSize - viewport
        if (viewport <= 0 || range <= 0) return@drawBehind

        val width = 3.dp.toPx()
        val height = maxOf(20.dp.toPx(), size.height * viewport / indicator.contentSize).coerceAtMost(size.height)
        val position = (indicator.scrollOffset.toFloat() / range).coerceIn(0f, 1f)
        val x = if (layoutDirection == LayoutDirection.Rtl) 0f else size.width - width
        drawRoundRect(
            color = color,
            topLeft = Offset(x, (size.height - height) * position),
            size = Size(width, height),
            cornerRadius = CornerRadius(width / 2),
        )
    }
}
