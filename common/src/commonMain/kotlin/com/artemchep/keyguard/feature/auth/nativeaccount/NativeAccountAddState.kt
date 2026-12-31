package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.ui.ContextItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

@Immutable
data class NativeAccountAddState(
    /** The person's name in the account. */
    val name: TextFieldModel,
    val relayStorage: Boolean,
    val relayName: String,
    val onRelaySettings: (() -> Unit)?,
    /** Opens the peer-to-peer accounts guide on the Keyguard website. */
    val onGuideClick: () -> Unit,
    val isLoading: Boolean = false,
    val onAddClick: (() -> Unit)? = null,
    /**
     * Adds the account from another device that has it, in place of making a new one: a popup asks
     * which of the two devices shows the code. Empty while there is no way to.
     */
    val joinActions: ImmutableList<ContextItem> = persistentListOf(),
    /**
     * Joins an account the person was invited to, from a device of its owner, as a new person.
     * Only a shareable account has invites.
     */
    val onJoinInvitedClick: (() -> Unit)? = null,
    /**
     * Recovers the person with the code of their recovery kit, from a device of anyone in the account.
     * Only a shareable account has kits.
     */
    val onRecoverClick: (() -> Unit)? = null,
)
