package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.provider.nativeaccount.pairing.FirstVaultSync
import com.artemchep.keyguard.ui.ContextItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import org.jetbrains.compose.resources.StringResource

internal data class LinkedVaultState(
    val rows: List<Row>,
    val busy: Boolean,
    val hasPending: Boolean,
    val firstSyncs: List<FirstVaultSync>,
    /** Adds a device without an invitation: a popup asks which of the two devices shows the code. */
    val codeActions: ImmutableList<ContextItem>,
    val onEnable: (() -> Unit)?,
    val receiving: Status?,
    val onRefresh: (() -> Unit)?,
) {
    enum class Signal { Ready, Sent, Waiting, Attention, Offline, Expired, Info }

    data class Status(
        val text: TextHolder,
        val signal: Signal,
        val hint: StringResource? = null,
    ) {
        constructor(
            text: StringResource,
            signal: Signal,
            hint: StringResource? = null,
        ) : this(text.wrap(), signal, hint)
    }

    data class Expiry(
        val label: String,
        val expired: Boolean,
    )

    class Action(
        val label: StringResource,
        val secondary: Boolean = false,
        val onClick: () -> Unit,
    )

    data class Row(
        val title: String,
        val subtitle: String?,
        val device: String,
        val platform: String,
        val fingerprint: String,
        val lastSeen: String?,
        val expiry: Flow<Expiry>?,
        val status: Status?,
        val action: Action?,
        val onDecline: (() -> Unit)?,
    )
}
