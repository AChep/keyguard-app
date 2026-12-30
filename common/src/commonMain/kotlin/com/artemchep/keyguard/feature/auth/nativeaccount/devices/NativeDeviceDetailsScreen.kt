package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsState.Row
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountActivityRows
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncStatus
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.DeviceDetailsSection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceDetailsScaffold
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceIdentifier
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceIdentity
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.deviceDetailsSkeleton
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy_id
import com.artemchep.keyguard.res.native_device_compatibility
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
import com.artemchep.keyguard.ui.TableRowItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.util.HorizontalDivider
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.stringResource

private const val ID_GROUP_LENGTH = 8

@Composable
internal fun NativeDeviceDetailsScreen(
    accountId: String,
    device: Id,
) {
    NativeDeviceDetailsContent(produceNativeDeviceDetailsState(accountId, device))
}

@Composable
internal fun NativeDeviceDetailsContent(state: NativeDeviceDetailsState) {
    KeyguardDeviceDetailsScaffold {
        when (state) {
            NativeDeviceDetailsState.Loading -> deviceDetailsSkeleton()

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
    item("device") {
        KeyguardDeviceIdentity(state.name, state.platform, state.subtitle, state.status, state.health)
    }
    if (state.history.isNotEmpty()) {
        item { DeviceDetailsSection(Res.string.native_sync_activity_title) }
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
    item { DeviceDetailsSection(Res.string.native_device_compatibility) }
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
        KeyguardDeviceIdentifier(
            title = Res.string.native_device_id,
            value = state.id.chunked(ID_GROUP_LENGTH).joinToString(" "),
            copyLabel = Res.string.copy_id,
            onCopy = state.copyId,
        )
    }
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
