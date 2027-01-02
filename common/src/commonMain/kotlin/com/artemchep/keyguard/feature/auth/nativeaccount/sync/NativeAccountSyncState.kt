package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardSyncRouteState
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Instant

/**
 * How the sync of a native account is doing, as this device knows it now: the route from this
 * device through the relay to the others, the headline, and the sections: the other devices with
 * what waits to be sent to each, the relay, the last check of the mailbox, what waits on this
 * device, and what the account takes on it.
 */
@Immutable
data class NativeAccountSyncState(
    val route: KeyguardSyncRouteState,
    val health: KeyguardDevicesState.Health,
    /** For example "In sync". */
    val title: String,
    val text: String?,
    /** How this device reaches the other devices; `null` while [lastExchangeAt] says it. */
    val peersText: String?,
    /** When this device last exchanged with another one; the screen shows the time since. */
    val lastExchangeAt: Instant?,
    val relay: Relay,
    val onRelaySettings: () -> Unit,
    /** Every other device of the account, with what waits to be sent to it. */
    val devices: ImmutableList<NativeSyncDevice>,
    /** What waits on this device, by reason; empty where nothing does. */
    val waiting: ImmutableList<Waiting>,
    /** The last check of the mailbox; `null` where the link checks none. */
    val mailbox: Mailbox?,
    /** "On this device": what the account takes on this device; `null` while it is not known. */
    val storage: Storage? = null,
    val onManageStorage: (() -> Unit)? = null,
    val attachmentDownloads: NativeAttachmentDownloads = NativeAttachmentDownloads.Default,
    val onAttachmentDownloadsChange: ((NativeAttachmentDownloads) -> Unit)? = null,
    /** How sync works, a title and a text each. */
    val notes: ImmutableList<Pair<StringResource, StringResource>>,
    /** A sync of the account runs now, as the headline says: not on a device removed, or too old. */
    val syncing: Boolean,
    /** Syncs the account now; `null` while it syncs, or where this device can no longer sync. */
    val onSyncNow: (() -> Unit)?,
    /** Adds the account to another device; only while it has no other device, and this one can. */
    val addDevice: NativeAddDevice?,
    val itemWaits: DItemWaits = DItemWaits.None,
    val onShowWaiting: (() -> Unit)? = null,
    val conflictCount: Int = 0,
    val onShowConflicts: (() -> Unit)? = null,
) {
    /** The relay the account's link reaches the others through: its [name], and how the link reaches it. */
    @Immutable
    data class Relay(
        val name: String,
        val health: KeyguardDevicesState.Health,
        /** For example "Connected to the relay". */
        val status: String,
        /** Why the connection failed, where it did. */
        val error: String?,
    )

    /** One reason things wait on this device: [count] of them, for example "4 changes", where it is known. */
    @Immutable
    data class Waiting(
        val key: String,
        val icon: ImageVector,
        val title: String,
        val text: String,
        val count: String?,
        val onShowLimits: (() -> Unit)? = null,
        val receipt: Receipt? = null,
    )

    /** Only device details know when these changes arrived from the selected device. */
    @Immutable
    data class Receipt(
        val at: Instant,
        val multiple: Boolean,
    )

    /** How the last check of the mailbox went, and when it ended; [at] is `null` before the first. */
    @Immutable
    data class Mailbox(
        val health: KeyguardDevicesState.Health,
        val title: String,
        /** What else it came to, for example "1 refused". */
        val text: String?,
        val at: Instant?,
    )

    /**
     * What the account takes on this device: the [total], for example "61 MB", the [segments] of
     * its bar, and [elsewhere], for example "3 files are only on other devices", where any are.
     */
    @Immutable
    data class Storage(
        val total: String,
        /** The parts that take anything, at least one. */
        val segments: ImmutableList<Segment>,
        val elsewhere: String?,
    )

    /** One part of what the account takes: [bytes] of [kind], as its [label] and [size] say them. */
    @Immutable
    data class Segment(
        val kind: StorageKind,
        val bytes: Long,
        val label: String,
        /** For example "12 MB". */
        val size: String,
    )

    enum class StorageKind {
        /** The items and their history: statements, headers and payloads. */
        Items,
        Files,

        /** What waits on this device. */
        Waiting,
    }
}
