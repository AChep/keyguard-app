package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DKeyguardTransport
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsState.Row
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncStatus
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeWaitingReasonRow
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.DeviceDetailsSection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceDetailsScaffold
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceIdentifier
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceIdentity
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.deviceDetailsSkeleton
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_disconnected
import com.artemchep.keyguard.res.copy_id
import com.artemchep.keyguard.res.native_device_compatibility
import com.artemchep.keyguard.res.native_device_connected
import com.artemchep.keyguard.res.native_device_connection
import com.artemchep.keyguard.res.native_device_details_failed
import com.artemchep.keyguard.res.native_device_direct
import com.artemchep.keyguard.res.native_device_first_seen
import com.artemchep.keyguard.res.native_device_formats
import com.artemchep.keyguard.res.native_device_id
import com.artemchep.keyguard.res.native_device_last_contact
import com.artemchep.keyguard.res.native_device_local_network
import com.artemchep.keyguard.res.native_device_not_reported
import com.artemchep.keyguard.res.native_device_path_unknown
import com.artemchep.keyguard.res.native_device_profiles
import com.artemchep.keyguard.res.native_device_received
import com.artemchep.keyguard.res.native_device_relay
import com.artemchep.keyguard.res.native_device_relay_size
import com.artemchep.keyguard.res.native_device_relay_size_shared
import com.artemchep.keyguard.res.native_device_removal_received
import com.artemchep.keyguard.res.native_device_reported_at
import com.artemchep.keyguard.res.native_device_turn
import com.artemchep.keyguard.res.native_device_turn_text
import com.artemchep.keyguard.res.native_device_unavailable
import com.artemchep.keyguard.res.native_device_versions
import com.artemchep.keyguard.res.native_device_versions_shared_named
import com.artemchep.keyguard.res.native_sending_empty
import com.artemchep.keyguard.res.native_sending_removal
import com.artemchep.keyguard.res.native_sync_activity_title
import com.artemchep.keyguard.res.native_sync_sending_section_title
import com.artemchep.keyguard.res.native_sync_waiting_earlier_changes_text
import com.artemchep.keyguard.res.native_sync_waiting_earlier_changes_title
import com.artemchep.keyguard.res.native_transfer_limits
import com.artemchep.keyguard.res.native_transfer_usage
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.TableRowItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.onWarningContainer
import com.artemchep.keyguard.ui.theme.warning
import com.artemchep.keyguard.ui.time.SharedRelativeTimeClock
import com.artemchep.keyguard.ui.util.HorizontalDivider
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

private const val ID_GROUP_LENGTH = 8

// Keep the icon distinct from the page background in both light and dark themes.
private const val WARNING_ICON_BLEND = 0.48f

@Composable
internal fun NativeDeviceDetailsScreen(
    accountId: String,
    device: Id,
) {
    NativeDeviceDetailsContent(produceNativeDeviceDetailsState(accountId, device))
}

@Composable
internal fun NativeDeviceDetailsContent(state: NativeDeviceDetailsState) {
    SharedRelativeTimeClock {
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
}

private fun LazyListScope.deviceDetails(state: NativeDeviceDetailsState.Content) {
    item("device") {
        KeyguardDeviceIdentity(state.name, state.platform, state.subtitle, state.status, state.health)
    }
    state.connection?.let { connection ->
        item { DeviceDetailsSection(Res.string.native_device_connection) }
        item("connection") { NativeConnection(connection) }
        if (connection.waiting.isNotEmpty()) {
            item { DeviceDetailsSection(Res.string.native_device_received) }
            items(connection.waiting, key = { it.key }) { NativeWaitingReasonRow(it) }
        }
    }
    if (state.history.isNotEmpty()) {
        item { DeviceDetailsSection(Res.string.native_sync_activity_title) }
        item {
            Column {
                state.history.forEach { row ->
                    NativeAccountSyncStatus(
                        icon = row.activityIcon,
                        tint = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
                        title = stringResource(row.title),
                        detail = row.value,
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

@Composable
private fun NativeConnection(connection: NativeDeviceDetailsState.Connection) {
    val muted = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha)
    val notice = connection.notice
    if (notice == null) {
        NativeConnectionPath(connection)
    } else {
        val colors = MaterialTheme.colorScheme
        NativeAccountSyncStatus(
            icon = notice.icon,
            tint = if (notice.warning) lerp(colors.warning, colors.onWarningContainer, WARNING_ICON_BLEND) else muted,
            title = stringResource(notice.title),
            detail = notice.text,
        )
    }
    if (connection.relayStorage && connection.summary.count == 0) {
        NativeAccountSyncStatus(
            icon = Icons.Outlined.Upload,
            tint = muted,
            title = stringResource(Res.string.native_sending_empty),
        )
    }
    if (connection.onShowSending == null && connection.onShowLimits == null) return
    Spacer(Modifier.height(8.dp))
    ItemGroup {
        if (connection.onShowSending != null) {
            item("sending") {
                NativeTransferRow(
                    icon = Icons.Outlined.Upload,
                    title = stringResource(Res.string.native_sync_sending_section_title),
                    detail = connection.summary.label(),
                    onClick = connection.onShowSending,
                ) {
                    if (connection.summary.includesRemoval) {
                        Text(
                            text = stringResource(Res.string.native_sending_removal),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        if (connection.onShowLimits != null) {
            item("limits") {
                NativeTransferRow(
                    icon = Icons.Outlined.Speed,
                    title = stringResource(Res.string.native_transfer_limits),
                    detail = connection.usage,
                    onClick = connection.onShowLimits,
                )
            }
        }
    }
}

@Composable
private fun NativeConnectionPath(connection: NativeDeviceDetailsState.Connection) {
    val muted = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha)
    if (connection.lastContact != null) {
        NativeAccountSyncStatus(
            icon = Icons.Outlined.History,
            tint = muted,
            title = stringResource(Res.string.native_device_last_contact),
            detail = connection.lastContact,
        )
        return
    }
    when (connection.transport) {
        DKeyguardTransport.LAN -> NativeAccountSyncStatus(
            icon = Icons.Outlined.Lan,
            tint = muted,
            title = stringResource(Res.string.native_device_direct),
            detail = stringResource(Res.string.native_device_local_network),
        )

        DKeyguardTransport.STUN -> NativeAccountSyncStatus(
            Icons.Outlined.Link,
            muted,
            stringResource(Res.string.native_device_direct),
        )

        DKeyguardTransport.TURN -> NativeAccountSyncStatus(
            Icons.Outlined.Hub,
            muted,
            stringResource(Res.string.native_device_turn),
            stringResource(Res.string.native_device_turn_text),
        )

        DKeyguardTransport.RELAY -> NativeAccountSyncStatus(
            Icons.Outlined.Hub,
            muted,
            stringResource(Res.string.native_device_relay),
        )

        null -> NativeAccountSyncStatus(
            Icons.Outlined.Link,
            muted,
            stringResource(Res.string.native_device_path_unknown),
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
        Res.string.native_device_removal_received -> Icons.Outlined.LinkOff
        else -> Icons.Outlined.History
    }

@Preview
@Composable
private fun NativeDeviceDetailsPreview() = DeviceDetailsSample()

@Preview
@Composable
private fun NativeDeviceMismatchPreview() = DeviceDetailsSample(
    NativeDeviceDetailsState.Notice(
        icon = Icons.Outlined.Update,
        title = Res.string.native_device_versions,
        text = stringResource(Res.string.native_device_versions_shared_named, "Ann"),
    ),
)

@Preview
@Composable
private fun NativeDeviceRelaySizePreview() = DeviceDetailsSample(
    NativeDeviceDetailsState.Notice(
        icon = Icons.Outlined.CloudOff,
        title = Res.string.native_device_relay_size,
        text = stringResource(Res.string.native_device_relay_size_shared, "Ann"),
    ),
)

@Composable
@Suppress("MagicNumber") // Sample queue age.
private fun DeviceDetailsSample(notice: NativeDeviceDetailsState.Notice? = null) {
    WizardPreview {
        val live = notice == null
        NativeDeviceDetailsContent(
            NativeDeviceDetailsState.Content(
                name = "Pixel 9",
                platform = "android",
                subtitle = "Ann · Android device",
                status = stringResource(
                    if (live) Res.string.native_device_connected else Res.string.app_link_device_disconnected,
                ),
                health = if (live) KeyguardDevicesState.Health.OK else KeyguardDevicesState.Health.NEUTRAL,
                id = "0a68f2c80c09d6da93ae34ba3ee40157b6f582ef151fe4ed20c58cdceacdd4b8",
                copyId = {},
                history = listOf(
                    Row(Res.string.native_device_last_contact, "December 28, 2026, 11:42\u202fAM"),
                    Row(Res.string.native_device_first_seen, "December 12, 2026, 9:31\u202fAM"),
                ),
                connection = NativeDeviceDetailsState.Connection(
                    lastContact = null,
                    transport = if (live) DKeyguardTransport.LAN else null,
                    notice = notice,
                    summary = NativeTransferState.Summary(4, Clock.System.now() - 12.minutes, includesRemoval = true),
                    waiting = listOf(
                        NativeAccountSyncState.Waiting(
                            key = "earlier",
                            icon = Icons.Outlined.History,
                            title = stringResource(Res.string.native_sync_waiting_earlier_changes_title),
                            text = stringResource(Res.string.native_sync_waiting_earlier_changes_text),
                            count = changeCount(2),
                            receipt = NativeAccountSyncState.Receipt(Clock.System.now() - 18.minutes, multiple = true),
                        ),
                    ),
                    onShowSending = {},
                    usage = stringResource(Res.string.native_transfer_usage, "Ann"),
                    onShowLimits = {},
                ),
                compatibility = listOf(
                    Row(Res.string.native_device_reported_at, "December 28, 2026, 11:42\u202fAM"),
                    Row(Res.string.native_device_formats, "1"),
                    Row(Res.string.native_device_profiles, "1"),
                ),
            ),
        )
    }
}
