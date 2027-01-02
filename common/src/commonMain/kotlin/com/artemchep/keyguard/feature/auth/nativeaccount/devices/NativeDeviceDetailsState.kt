package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.model.DKeyguardTransport
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncState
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
        val connection: Connection? = null,
    ) : NativeDeviceDetailsState

    class Connection(
        /** The fallback when there is neither a live path nor an explanation. */
        val lastContact: String?,
        val transport: DKeyguardTransport?,
        val summary: NativeTransferState.Summary,
        val waiting: List<NativeAccountSyncState.Waiting>,
        val onShowSending: (() -> Unit)?,
        val usage: String?,
        val onShowLimits: (() -> Unit)?,
        val notice: Notice? = null,
        val relayStorage: Boolean = true,
    )

    class Notice(
        val icon: ImageVector,
        val title: StringResource,
        val text: String,
        val warning: Boolean = true,
    )

    data class Row(
        val title: StringResource,
        val value: String,
    )
}
