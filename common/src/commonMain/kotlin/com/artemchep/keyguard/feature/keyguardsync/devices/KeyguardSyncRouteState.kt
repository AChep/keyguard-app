package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList

/**
 * The route of a sync, as [KeyguardSyncRoute] draws it: this device, the relay, and the other
 * devices, and, where it shows it, the direct link between them; how each hop is doing, and which
 * way changes wait to go.
 */
@Immutable
data class KeyguardSyncRouteState(
    /** The platform of this device, see [com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon]. */
    val thisPlatform: String,
    val thisLabel: String,
    /** For example "Keyguard relay". */
    val relayLabel: String,
    /** How this device reaches the relay. */
    val relayHealth: KeyguardDevicesState.Health,
    /** The platforms of the other devices; empty where there are none. */
    val peerPlatforms: ImmutableList<String>,
    /** For example "3 devices". */
    val peersLabel: String,
    /**
     * How this device reaches the other devices: OK while a session runs with one at least, by
     * whatever path; a session may run without the relay. The hop from the relay to them shows it.
     */
    val peersHealth: KeyguardDevicesState.Health,
    /**
     * How this device reaches the other devices directly; `null` where the route does not show it.
     * With it, the route is a triangle: the relay above, and the direct link that carries the
     * changes between this device and the others.
     */
    val directHealth: KeyguardDevicesState.Health? = null,
    /** Changes wait to go from this device to the others. */
    val sending: Boolean,
    /** A connected peer is among the recipients. Other changes can still go to the relay. */
    val sendingToPeers: Boolean,
    /** Changes that came wait on this device for what comes after them. */
    val receiving: Boolean,
    /** A sync runs now: changes go both ways. */
    val busy: Boolean,
    /** A different peer may still be online. Keep the link and its traffic independent of this warning. */
    val peersNeedAttention: Boolean = false,
) {
    val peerAccent: KeyguardDevicesState.Health
        get() = if (peersNeedAttention) KeyguardDevicesState.Health.WARNING else peersHealth
}
