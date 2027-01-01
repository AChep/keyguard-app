package com.artemchep.keyguard.feature.applink

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.DKeyguardDevice
import com.artemchep.keyguard.common.model.DKeyguardPeerStatus
import com.artemchep.keyguard.common.model.DKeyguardSyncStatus
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetKeyguardDevices
import com.artemchep.keyguard.common.usecase.GetKeyguardSyncStatus
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.devicePlatformLabel
import com.artemchep.keyguard.feature.keyguardsync.devices.keyguardDeviceHealth
import com.artemchep.keyguard.feature.keyguardsync.devices.keyguardDeviceStatusText
import com.artemchep.keyguard.feature.keyguardsync.devices.textRes
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_created
import com.artemchep.keyguard.res.app_link_device_disconnected
import com.artemchep.keyguard.res.app_link_device_linked
import com.artemchep.keyguard.res.app_link_device_linked_by
import com.artemchep.keyguard.res.app_link_device_never_seen
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.res.generic_detail_pair
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import org.koin.compose.currentKoinScope

@Composable
internal fun produceAppLinkDeviceDetailsState(deviceId: String): AppLinkDeviceDetailsState = with(currentKoinScope()) {
    val devices = get<GetKeyguardDevices>()
    val sync = get<GetKeyguardSyncStatus>()
    val dates = get<DateFormatter>()
    produceScreenState(
        initial = AppLinkDeviceDetailsState.Loading,
        key = "app_link_device_details:$deviceId",
        args = arrayOf(deviceId, devices, sync, dates),
    ) {
        appLinkDeviceDetailsStateProducer(deviceId, devices, sync, dates)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
fun RememberStateFlowScope.appLinkDeviceDetailsStateProducer(
    deviceId: String,
    devices: GetKeyguardDevices,
    sync: GetKeyguardSyncStatus,
    dates: DateFormatter,
): Flow<AppLinkDeviceDetailsState> {
    val retry = MutableStateFlow(0)
    return retry.flatMapLatest {
        combine(devices(P2pGroupId.AppLink), sync(P2pGroupId.AppLink)) { roster, status ->
            appLinkDeviceDetails(deviceId, roster, status, dates)
        }.onStart { emit(AppLinkDeviceDetailsState.Loading) }
            .catch { emit(AppLinkDeviceDetailsState.Failed { retry.update { it + 1 } }) }
    }
}

private suspend fun RememberStateFlowScope.appLinkDeviceDetails(
    deviceId: String,
    roster: List<DKeyguardDevice>,
    status: DKeyguardSyncStatus,
    dates: DateFormatter,
): AppLinkDeviceDetailsState {
    val device = roster.firstOrNull { it.id == deviceId && !it.revoked }
    val localDeviceLinked = roster.any { it.isThisDevice && !it.revoked }
    if (device == null || status.relay.revoked || !localDeviceLinked) {
        return AppLinkDeviceDetailsState.Unavailable
    }
    val peer = status.peers[deviceId]
    val connection = peer?.connection ?: DKeyguardPeerStatus.Connection.Offline
    val inviter = roster.firstOrNull { it.id == device.addedBy }
    val copy = copier()
    return AppLinkDeviceDetailsState.Content(
        deviceId = device.id,
        name = device.label,
        platform = device.platform,
        platformLabel = devicePlatformLabel(device.platform),
        isThisDevice = device.isThisDevice,
        health = if (device.isThisDevice) KeyguardDevicesState.Health.NEUTRAL else keyguardDeviceHealth(connection),
        status = if (device.isThisDevice) translate(Res.string.app_link_this_device) else connectionLabel(connection),
        linkedTitle = when {
            device.addedBy == null -> translate(Res.string.app_link_device_created)
            inviter != null -> translate(Res.string.app_link_device_linked_by, inviter.label)
            else -> translate(Res.string.app_link_device_linked)
        },
        linkedAt = dates.formatDateTime(device.addedAt),
        lastContact = if (device.isThisDevice) null else lastContact(peer, dates),
        fingerprint = device.fingerprint,
        copyFingerprint = { copy.copy(device.fingerprint, hidden = false, type = CopyText.Type.FINGERPRINT) },
        copyId = { copy.copy(device.id, hidden = false, type = CopyText.Type.ID) },
    )
}

private suspend fun TranslatorScope.connectionLabel(connection: DKeyguardPeerStatus.Connection): String =
    if (connection is DKeyguardPeerStatus.Connection.Offline) {
        translate(Res.string.app_link_device_disconnected)
    } else {
        keyguardDeviceStatusText(connection)
    }

private suspend fun TranslatorScope.lastContact(
    peer: DKeyguardPeerStatus?,
    dates: DateFormatter,
): String? {
    val seen = peer?.lastSeenAt
    if (seen == null) {
        return if (peer?.connection is DKeyguardPeerStatus.Connection.Connected) {
            null
        } else {
            translate(Res.string.app_link_device_never_seen)
        }
    }
    val at = dates.formatDateTime(seen)
    val transport = peer.lastTransport
    return if (transport == null) at else translate(Res.string.generic_detail_pair, at, translate(transport.textRes))
}
