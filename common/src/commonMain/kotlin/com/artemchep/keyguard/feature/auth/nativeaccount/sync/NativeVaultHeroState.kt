package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardSyncRouteState
import kotlin.time.Instant

/** Sync status with a shortcut to sync or add a device. */
@Immutable
data class NativeVaultHeroState(
    val route: KeyguardSyncRouteState,
    val health: KeyguardDevicesState.Health,
    val icon: ImageVector,
    /** For example "In sync", or "12 changes waiting for Pixel 9". */
    val title: String,
    /** Why, where something is wrong; else the account's type and how many devices it is on. */
    val text: String?,
    /** How this device reaches the other devices; `null` while [lastExchangeAt] says it. */
    val peersText: String?,
    /** When this device last exchanged with another one; the card shows the time since. */
    val lastExchangeAt: Instant?,
    /** Syncs the account now; `null` while it syncs, or where this device can no longer sync. */
    val onSyncNow: (() -> Unit)?,
    /** Adds the account to another device; only while it has no other device, and this one can. */
    val addDevice: NativeAddDevice?,
    /** Opens the sync screen. */
    val onDetails: () -> Unit,
) {
    val syncing: Boolean get() = route.busy
}
