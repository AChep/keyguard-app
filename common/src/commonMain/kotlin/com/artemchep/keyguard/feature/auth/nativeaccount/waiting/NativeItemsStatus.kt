package com.artemchep.keyguard.feature.auth.nativeaccount.waiting

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.StatusCard
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.ShapedIcon
import com.artemchep.keyguard.ui.icons.iconImageVector
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.SkeletonSection
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.okContainer
import com.artemchep.keyguard.ui.theme.onOkContainer
import com.artemchep.keyguard.ui.theme.selectedContainer
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.nativeItemsLoading() {
    item { SkeletonSection() }
    skeletonItems(avatar = SkeletonItemAvatar.LARGE)
}

@Composable
internal fun NativeItemsEmpty(title: StringResource) {
    StatusCard(
        icon = {
            ShapedIcon(
                Icons.Outlined.Check,
                containerColor = MaterialTheme.colorScheme.okContainer,
                contentColor = MaterialTheme.colorScheme.onOkContainer,
            )
        },
        title = stringResource(title),
        text = null,
    )
}

@Composable
internal fun NativeItemsNote(
    message: StringResource,
    title: StringResource? = null,
    type: SimpleNote.Type = SimpleNote.Type.INFO,
    announce: Boolean = false,
) {
    FlatSimpleNote(
        type = type,
        rowModifier = Modifier.semantics(mergeDescendants = true) {
            if (announce) liveRegion = LiveRegionMode.Polite
        },
        content = {
            if (title != null) {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall.withContentDirection())
            }
            Text(stringResource(message), style = MaterialTheme.typography.bodySmall.withContentDirection())
        },
    )
}

@Composable
internal fun NativeItemsCaption(text: StringResource) {
    Text(
        text = stringResource(text),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding, vertical = 12.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium.withContentDirection(),
    )
}

/** An item that opens beside the list. [chosen] marks the one the adjacent pane shows. */
@Composable
internal fun NativeItemRow(
    type: DSecret.Type,
    title: String,
    chosen: Boolean,
    onClick: () -> Unit,
    text: (@Composable () -> Unit)?,
) {
    FlatItemSimpleExpressive(
        rowModifier = Modifier.semantics { selected = chosen },
        backgroundColor = if (chosen) MaterialTheme.colorScheme.selectedContainer else Color.Unspecified,
        leading = { Icon(type.iconImageVector(), contentDescription = null) },
        title = { Text(title, style = LocalTextStyle.current.withContentDirection()) },
        text = text,
        trailing = { ChevronIcon() },
        onClick = onClick,
    )
}
