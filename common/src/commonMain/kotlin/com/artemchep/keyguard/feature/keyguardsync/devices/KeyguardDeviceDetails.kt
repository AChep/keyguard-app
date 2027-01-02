package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_device_details
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.SkeletonSection
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun KeyguardDeviceDetailsScaffold(content: LazyListScope.() -> Unit) =
    KeyguardListScaffold(Res.string.native_device_details, content)

/** A list under a large toolbar with [title]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeyguardListScaffold(
    title: StringResource,
    content: LazyListScope.() -> Unit,
) {
    val behavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topAppBarScrollBehavior = behavior,
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(title)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = behavior,
            )
        },
        listContent = content,
    )
}

internal fun LazyListScope.deviceDetailsSkeleton() {
    item { SkeletonItem(avatar = SkeletonItemAvatar.LARGE) }
    item { SkeletonSection() }
    skeletonItems(avatar = SkeletonItemAvatar.SMALL)
}

@Composable
internal fun DeviceDetailsSection(title: StringResource) {
    Section(modifier = Modifier.semantics { heading() }, text = stringResource(title))
}

@Composable
internal fun KeyguardDeviceIdentity(
    name: String,
    platform: String,
    subtitle: String,
    status: String?,
    health: KeyguardDevicesState.Health,
) {
    FlatItemSimpleExpressive(
        leading = if (LocalDensity.current.fontScale > 1.4f) {
            null
        } else {
            { IconBox(main = keyguardPlatformIcon(platform)) }
        },
        title = {
            Text(
                modifier = Modifier.semantics { heading() },
                text = name,
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status != null) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KeyguardStatusDot(health.color())
                    Text(status, style = MaterialTheme.typography.labelLarge)
                }
            }
        },
        enabled = true,
    )
}

@Composable
internal fun KeyguardDeviceIdentifier(
    title: StringResource,
    value: String,
    copyLabel: StringResource,
    onCopy: () -> Unit,
) {
    val action = stringResource(copyLabel)
    FlatItemSimpleExpressive(
        title = { Text(stringResource(title)) },
        text = {
            Text(
                text = "\u2066$value\u2069",
                fontFamily = monoFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailing = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
        rowModifier = Modifier.semantics { onClick(label = action, action = null) },
        onClick = onCopy,
    )
}
