package com.artemchep.keyguard.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

/**
 * Places the [end], one element or none, after the [message], or under it where the
 * message would get too narrow.
 *
 * @param keepWords whether a word of the message that would break in two is too narrow.
 */
@Composable
internal fun EndOrBelowLayout(
    end: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    keepWords: Boolean = false,
    horizontalSpacing: Dp = 16.dp,
    verticalSpacing: Dp = 0.dp,
    message: @Composable ColumnScope.() -> Unit,
) {
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Column(content = message)
            end()
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val message = measurables.first()
        val action = measurables.getOrNull(1)?.measure(loose)
        val gap = horizontalSpacing.roundToPx()
        val fullWidth = constraints.maxWidth
        val inlineWidth = fullWidth - (action?.width ?: 0) - gap
        val spacing = if (action != null) verticalSpacing.roundToPx() else 0
        // Keep the action beside the message only if the text gets at least
        // half the space and wrapping costs less height than a separate button.
        val inline = action != null && inlineWidth >= fullWidth / 2 &&
            (!keepWords || inlineWidth >= message.minIntrinsicWidth(constraints.maxHeight)) &&
            message.minIntrinsicHeight(inlineWidth) < message.minIntrinsicHeight(fullWidth) + spacing + action.height
        val body = message.measure(if (inline) loose.copy(maxWidth = inlineWidth) else loose)
        if (inline) {
            val width = constraints.constrainWidth(body.width + gap + action.width)
            val height = constraints.constrainHeight(maxOf(body.height, action.height))
            layout(width, height) {
                body.placeRelative(0, (height - body.height) / 2)
                action.placeRelative(width - action.width, (height - action.height) / 2)
            }
        } else {
            val width = constraints.constrainWidth(maxOf(body.width, action?.width ?: 0))
            val actionTop = body.height + spacing
            val height = constraints.constrainHeight(actionTop + (action?.height ?: 0))
            layout(width, height) {
                body.placeRelative(0, 0)
                action?.placeRelative(0, actionTop)
            }
        }
    }
}
