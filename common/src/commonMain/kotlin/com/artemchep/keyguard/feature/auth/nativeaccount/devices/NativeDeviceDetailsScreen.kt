package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsState.Row
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountActivityRows
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncStatus
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardStatusDot
import com.artemchep.keyguard.feature.keyguardsync.devices.color
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy_id
import com.artemchep.keyguard.res.native_device_compatibility
import com.artemchep.keyguard.res.native_device_details
import com.artemchep.keyguard.res.native_device_details_failed
import com.artemchep.keyguard.res.native_device_first_seen
import com.artemchep.keyguard.res.native_device_formats
import com.artemchep.keyguard.res.native_device_id
import com.artemchep.keyguard.res.native_device_last_contact
import com.artemchep.keyguard.res.native_device_not_reported
import com.artemchep.keyguard.res.native_device_profiles
import com.artemchep.keyguard.res.native_device_removal_received
import com.artemchep.keyguard.res.native_device_reported_at
import com.artemchep.keyguard.res.native_device_unavailable
import com.artemchep.keyguard.res.native_sync_activity_title
import com.artemchep.keyguard.res.native_sync_sending_section_title
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.TableRowItem
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.SkeletonSection
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.util.HorizontalDivider
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private const val ID_GROUP_LENGTH = 8

@Composable
internal fun NativeDeviceDetailsScreen(
    accountId: String,
    device: Id,
) {
    NativeDeviceDetailsContent(produceNativeDeviceDetailsState(accountId, device))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeDeviceDetailsContent(state: NativeDeviceDetailsState) {
    val behavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topAppBarScrollBehavior = behavior,
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(Res.string.native_device_details)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = behavior,
            )
        },
    ) {
        when (state) {
            NativeDeviceDetailsState.Loading -> {
                item { SkeletonItem(avatar = SkeletonItemAvatar.LARGE) }
                item { SkeletonSection() }
                skeletonItems(avatar = SkeletonItemAvatar.SMALL)
            }

            NativeDeviceDetailsState.Unavailable -> item {
                NativeAccountEmpty(Res.string.native_device_unavailable)
            }

            is NativeDeviceDetailsState.Failed -> item {
                NativeAccountLoadError(Res.string.native_device_details_failed, state.retry)
            }

            is NativeDeviceDetailsState.Content -> deviceDetails(state)
        }
    }
}

private fun LazyListScope.deviceDetails(state: NativeDeviceDetailsState.Content) {
    item("device") { DeviceIdentity(state) }
    if (state.history.isNotEmpty()) {
        item { DetailsSection(Res.string.native_sync_activity_title) }
        item {
            NativeAccountActivityRows { inlineCount ->
                state.history.forEach { row ->
                    NativeAccountSyncStatus(
                        icon = row.activityIcon,
                        tint = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
                        title = stringResource(row.title),
                        detail = row.value,
                        count = row.count,
                        inlineCount = inlineCount,
                    )
                }
            }
        }
    }
    item { DetailsSection(Res.string.native_device_compatibility) }
    if (state.compatibility.isEmpty()) {
        item {
            FlatItemSimpleExpressive(
                title = { Text(stringResource(Res.string.native_device_not_reported)) },
                enabled = true,
            )
        }
    } else {
        item { NativeDeviceCompatibility(state.compatibility) }
    }
    item("id") {
        Section()
        val copyLabel = stringResource(Res.string.copy_id)
        FlatItemSimpleExpressive(
            title = { Text(stringResource(Res.string.native_device_id)) },
            text = {
                Text(
                    text = state.id.chunked(ID_GROUP_LENGTH).joinToString(" ", "\u2066", "\u2069"),
                    fontFamily = monoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailing = {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null)
            },
            rowModifier = Modifier.semantics { onClick(label = copyLabel, action = null) },
            onClick = state.copyId,
        )
    }
}

@Composable
private fun DeviceIdentity(state: NativeDeviceDetailsState.Content) {
    FlatItemSimpleExpressive(
        leading = { IconBox(main = keyguardPlatformIcon(state.platform)) },
        title = {
            Text(
                modifier = Modifier.semantics { heading() },
                text = state.name,
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Text(state.subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.status?.let { status ->
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KeyguardStatusDot(state.health.color())
                    Text(status, style = MaterialTheme.typography.labelLarge)
                }
            }
        },
        enabled = true,
    )
}

@Composable
private fun DetailsSection(title: StringResource) {
    Section(modifier = Modifier.semantics { heading() }, text = stringResource(title))
}

// Use one layout for the whole table so its columns stay aligned across all fields.
private val minimumTableWidth = 272.dp

@Composable
internal fun NativeDeviceCompatibility(rows: List<Row>) {
    FlatSurfaceExpressive {
        BoxWithConstraints(Modifier.padding(horizontal = Dimens.contentPadding, vertical = 4.dp)) {
            val stacked = maxWidth < minimumTableWidth * LocalDensity.current.fontScale
            Column {
                rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider()
                    val label = stringResource(row.title)
                    val modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
                    if (stacked) {
                        Column(modifier.padding(vertical = 8.dp)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(row.value, style = MaterialTheme.typography.bodyMedium.withContentDirection())
                        }
                    } else {
                        TableRowItem(
                            modifier = modifier,
                            title = label,
                            text = row.value,
                            titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            textColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

private val Row.activityIcon
    get() = when (title) {
        Res.string.native_device_first_seen -> Icons.Outlined.Event
        Res.string.native_device_last_contact -> Icons.Outlined.History
        Res.string.native_device_removal_received -> Icons.Outlined.LinkOff
        else -> Icons.Outlined.Upload
    }

@Preview
@Composable
private fun NativeDeviceDetailsPreview() {
    WizardPreview {
        NativeDeviceDetailsContent(
            NativeDeviceDetailsState.Content(
                name = "Pixel 9",
                platform = "android",
                subtitle = "Ann · Android device",
                status = "Connected now",
                health = KeyguardDevicesState.Health.OK,
                id = "0a68f2c80c09d6da93ae34ba3ee40157b6f582ef151fe4ed20c58cdceacdd4b8",
                copyId = {},
                history = listOf(
                    Row(Res.string.native_device_first_seen, "December 12, 2026, 9:31\u202fAM"),
                    Row(Res.string.native_device_last_contact, "December 28, 2026, 11:42\u202fAM"),
                    Row(
                        Res.string.native_sync_sending_section_title,
                        "Oldest change December 28, 2026, 11:40\u202fAM",
                        count = "3 changes",
                    ),
                ),
                compatibility = listOf(
                    Row(Res.string.native_device_formats, "1"),
                    Row(Res.string.native_device_profiles, "1"),
                    Row(Res.string.native_device_reported_at, "December 28, 2026, 11:42\u202fAM"),
                ),
            ),
        )
    }
}
