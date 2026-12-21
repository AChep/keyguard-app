package com.artemchep.keyguard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha

/**
 * The state of a flow at a glance: an expressive icon, such as a
 * [com.artemchep.keyguard.ui.icons.ShapedIcon] or a contained loading
 * indicator, a title that is announced when it changes, and a detail.
 */
@Composable
fun StatusCard(
    icon: @Composable () -> Unit,
    title: String,
    text: String?,
    modifier: Modifier = Modifier,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) = IconTitle(
    icon = icon,
    title = title,
    text = text,
    modifier = modifier
        .fillMaxWidth()
        .padding(horizontal = Dimens.contentPadding)
        .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.extraLarge)
        .padding(horizontal = Dimens.horizontalPadding, vertical = 20.dp),
    status = true,
    content = content,
)

/** The compact, static form identifies an item without announcing an additional step. */
@Composable
internal fun IconTitle(
    icon: @Composable () -> Unit,
    title: String,
    text: String?,
    modifier: Modifier = Modifier,
    status: Boolean = false,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(modifier = modifier) {
        icon()
        Spacer(
            modifier = Modifier
                .height(if (status) Dimens.verticalPadding else 8.dp),
        )
        Text(
            modifier = Modifier
                .semantics {
                    if (status) {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    }
                },
            text = title,
            style = if (status) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
        )
        if (text != null) {
            Spacer(
                modifier = Modifier
                    .height(4.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
            )
        }
        if (content != null) {
            Spacer(
                modifier = Modifier
                    .height(16.dp),
            )
            content()
        }
    }
}
