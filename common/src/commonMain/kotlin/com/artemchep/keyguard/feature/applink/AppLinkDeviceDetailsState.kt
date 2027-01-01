package com.artemchep.keyguard.feature.applink

import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState

sealed interface AppLinkDeviceDetailsState {
    data object Loading : AppLinkDeviceDetailsState

    data object Unavailable : AppLinkDeviceDetailsState

    class Failed(val retry: () -> Unit) : AppLinkDeviceDetailsState

    class Content(
        val deviceId: String,
        val name: String,
        val platform: String,
        val platformLabel: String,
        val isThisDevice: Boolean,
        val health: KeyguardDevicesState.Health,
        val status: String,
        val linkedTitle: String,
        val linkedAt: String,
        val lastContact: String?,
        val fingerprint: String,
        val copyFingerprint: () -> Unit,
        val copyId: () -> Unit,
    ) : AppLinkDeviceDetailsState
}
