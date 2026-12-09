package com.artemchep.keyguard.ui.totp

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.AhContainer
import com.artemchep.keyguard.ui.theme.monoFontFamily

/**
 * Shows the time left until the code changes, or
 * the counter of a counter-based code.
 */
@Composable
fun TotpRemainderBadge(
    state: TotpCodeState,
    textStyle: TextStyle = MaterialTheme.typography.labelMedium,
) {
    val score = state.timeProgressOrNull()
    AhContainer(
        score = score
            ?: 1f,
    ) { progress ->
        val time = (state as? TotpCodeState.Success)?.counter?.text.orEmpty()
        TotpRemainderBadgeContent(
            progress = progress.takeIf { score != null },
            text = time,
            textStyle = textStyle,
        )
    }
}

/**
 * The part of its period a time-based code has left, from 0 to 1, or
 * `null` if the code has no countdown or is not ready.
 */
fun TotpCodeState.timeProgressOrNull(): Float? {
    val counter = (this as? TotpCodeState.Success)?.counter
        as? TotpCodeState.Success.TimeBasedCounter
        ?: return null
    return counter.progress.coerceIn(0f, 1f)
}

/**
 * The time left until the code changes, as a ring
 * in the content color. See [timeProgressOrNull].
 */
@Composable
fun TotpRemainderRing(
    progress: () -> Float,
    modifier: Modifier = Modifier,
) {
    CircularProgressIndicator(
        modifier = modifier
            .size(16.dp),
        progress = progress,
        trackColor = Color.Transparent,
        color = LocalContentColor.current,
    )
}

@Composable
private fun RowScope.TotpRemainderBadgeContent(
    progress: (() -> Float)?,
    text: String,
    textStyle: TextStyle,
) {
    when (progress) {
        null -> {
            // Do nothing.
        }

        else -> {
            TotpRemainderRing(
                progress = progress,
            )
            Spacer(Modifier.width(4.dp))
        }
    }
    Spacer(Modifier.width(4.dp))
    Text(
        modifier = Modifier
            .animateContentSize(),
        text = text,
        fontFamily = monoFontFamily,
        fontWeight = FontWeight.Bold,
        style = textStyle,
    )
    Spacer(Modifier.width(4.dp))
}
