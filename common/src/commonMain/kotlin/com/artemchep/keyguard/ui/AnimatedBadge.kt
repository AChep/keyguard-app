package com.artemchep.keyguard.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.material3.Badge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.artemchep.keyguard.ui.theme.badgeContainer

@Composable
inline fun AnimatedNewCounterBadge(
    count: Int?,
    predicate: (Int) -> Boolean = { it > 0 },
) = AnimatedCounterBadge(
    text = count?.takeIf(predicate)?.let { "+$it" },
)

@Composable
inline fun AnimatedTotalCounterBadge(
    count: Int?,
    predicate: (Int) -> Boolean = { it >= 0 },
) = AnimatedCounterBadge(
    text = count?.takeIf(predicate)?.toString(),
)

@Composable
fun AnimatedCounterBadge(
    text: String?,
) {
    AnimatedBadgeVisibility(
        valueOrNull = text,
    ) {
        Badge(
            containerColor = MaterialTheme.colorScheme.badgeContainer,
        ) {
            Text(
                text = it,
            )
        }
    }
}

/** Fades and scales a badge in while the [valueOrNull] is not `null`. */
@Composable
fun <T : Any> AnimatedBadgeVisibility(
    valueOrNull: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val motionScheme = MaterialTheme.motionScheme
    ExpandedIfNotEmpty(
        valueOrNull = valueOrNull,
        modifier = modifier,
        enter = fadeIn(
            animationSpec = motionScheme.fastEffectsSpec(),
        ) + scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
        ),
        exit = fadeOut(
            animationSpec = motionScheme.fastEffectsSpec(),
        ) + scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
        ),
        content = content,
    )
}
