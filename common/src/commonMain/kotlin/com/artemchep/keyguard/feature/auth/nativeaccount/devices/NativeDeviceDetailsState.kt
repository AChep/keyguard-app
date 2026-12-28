package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import org.jetbrains.compose.resources.StringResource

internal sealed interface NativeDeviceDetailsState {
    data object Loading : NativeDeviceDetailsState
    data object Unavailable : NativeDeviceDetailsState

    class Failed(val retry: () -> Unit) : NativeDeviceDetailsState

    class Content(
        val name: String,
        val platform: String,
        val subtitle: String,
        val status: String?,
        val health: KeyguardDevicesState.Health,
        val id: String,
        val copyId: () -> Unit,
        val history: List<Row>,
        val compatibility: List<Row>,
    ) : NativeDeviceDetailsState

    data class Row(
        val title: StringResource,
        val value: String,
        val count: String? = null,
    )
}
