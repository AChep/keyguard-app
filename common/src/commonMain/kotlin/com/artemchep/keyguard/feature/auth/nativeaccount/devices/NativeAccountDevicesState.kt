package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.StringResource

/**
 * The devices of this device's person in a native account, in the shapes of the linked devices
 * screen's kit.
 */
@Immutable
data class NativeAccountDevicesState(
    /** This device: the middle of the mesh, and a section of its own. */
    val thisDevice: KeyguardDevicesState.Device,
    /** The other active devices, by name. */
    val peers: ImmutableList<KeyguardDevicesState.Device>,
    /** The devices removed from the account, by name. */
    val removed: ImmutableList<KeyguardDevicesState.Device>,
    /** How many of the [peers] are connected now. */
    val header: KeyguardDevicesState.Header,
    /** Why this device changes nothing: its version of the app is too old, or it was removed. */
    val notes: ImmutableList<SimpleNote>,
    /** Shows a code that adds the account to another device; `null` where this device cannot. */
    val onAddDevice: (() -> Unit)?,
    /** Asks for the app password, then removes this device; `null` where it cannot. */
    val onRemoveThis: (() -> Unit)?,
    /** A change is under way: no other starts until it ends. */
    val busy: Boolean,
    /** The name of the account's type, which the other device picks to add it: private or shared vault. */
    val vaultLabel: StringResource,
)
