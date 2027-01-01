package com.artemchep.keyguard.feature.applink

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.invitationReadiness
import com.artemchep.keyguard.feature.auth.nativeaccount.linkedVaultOverview
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncStatus
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.DeviceDetailsSection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceDetailsScaffold
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceIdentifier
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceIdentity
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.deviceDetailsSkeleton
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_fingerprint
import com.artemchep.keyguard.res.app_link_device_unavailable
import com.artemchep.keyguard.res.app_link_invitations_ready
import com.artemchep.keyguard.res.copy_fingerprint
import com.artemchep.keyguard.res.copy_id
import com.artemchep.keyguard.res.linked_vault_title
import com.artemchep.keyguard.res.native_device_details_failed
import com.artemchep.keyguard.res.native_device_id
import com.artemchep.keyguard.res.native_device_last_contact
import com.artemchep.keyguard.res.native_sync_activity_title
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AppLinkDeviceDetailsScreen(deviceId: String) {
    val state = produceAppLinkDeviceDetailsState(deviceId)
    val invitation = if (state is AppLinkDeviceDetailsState.Content && !state.isThisDevice) {
        linkedVaultOverview()?.peers?.firstOrNull { it.route.to == state.deviceId }?.invitationReadiness()
    } else {
        null
    }
    AppLinkDeviceDetailsContent(state, invitation)
}

@Composable
internal fun AppLinkDeviceDetailsContent(
    state: AppLinkDeviceDetailsState,
    invitation: StringResource?,
) {
    KeyguardDeviceDetailsScaffold {
        when (state) {
            AppLinkDeviceDetailsState.Loading -> deviceDetailsSkeleton()

            AppLinkDeviceDetailsState.Unavailable -> item {
                NativeAccountEmpty(Res.string.app_link_device_unavailable)
            }

            is AppLinkDeviceDetailsState.Failed -> item {
                NativeAccountLoadError(Res.string.native_device_details_failed, state.retry)
            }

            is AppLinkDeviceDetailsState.Content -> {
                item {
                    KeyguardDeviceIdentity(state.name, state.platform, state.platformLabel, state.status, state.health)
                }
                item { DeviceDetailsSection(Res.string.native_sync_activity_title) }
                item { DeviceActivity(state, invitation) }
                item { DeviceIdentifiers(state) }
            }
        }
    }
}

@Composable
private fun DeviceActivity(
    state: AppLinkDeviceDetailsState.Content,
    invitation: StringResource?,
) {
    val tint = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha)
    state.lastContact?.let {
        NativeAccountSyncStatus(Icons.Outlined.History, tint, stringResource(Res.string.native_device_last_contact), it)
    }
    NativeAccountSyncStatus(Icons.Outlined.Event, tint, state.linkedTitle, state.linkedAt)
    if (invitation != null) {
        NativeAccountSyncStatus(
            icon = Icons.Outlined.MailOutline,
            tint = tint,
            title = stringResource(Res.string.linked_vault_title),
            detail = stringResource(invitation),
        )
    }
}

@Composable
private fun DeviceIdentifiers(state: AppLinkDeviceDetailsState.Content) {
    Section()
    ItemGroup {
        item {
            KeyguardDeviceIdentifier(
                title = Res.string.app_link_device_fingerprint,
                value = state.fingerprint,
                copyLabel = Res.string.copy_fingerprint,
                onCopy = state.copyFingerprint,
            )
        }
        item {
            KeyguardDeviceIdentifier(
                title = Res.string.native_device_id,
                value = state.deviceId.replace("-", "-\u200b"),
                copyLabel = Res.string.copy_id,
                onCopy = state.copyId,
            )
        }
    }
}

@Preview
@Composable
private fun AppLinkDeviceDetailsPreview() {
    WizardPreview {
        AppLinkDeviceDetailsContent(
            state = AppLinkDeviceDetailsState.Content(
                deviceId = "f29344bb-bf21-4182-916e-66dc8f2f961c",
                name = "Work laptop",
                platform = "macos",
                platformLabel = "Mac",
                isThisDevice = false,
                status = "No live connection",
                health = KeyguardDevicesState.Health.NEUTRAL,
                linkedTitle = "Linked by Pixel 9",
                linkedAt = "Dec 12, 2026, 9:31 AM",
                lastContact = "Dec 29, 2026, 4:10 PM · Relay",
                fingerprint = "3d73 96b2 1fe4 7a0d",
                copyFingerprint = {},
                copyId = {},
            ),
            invitation = Res.string.app_link_invitations_ready,
        )
    }
}
