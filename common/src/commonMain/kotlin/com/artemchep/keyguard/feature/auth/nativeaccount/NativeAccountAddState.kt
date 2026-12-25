package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextFieldModel

@Immutable
data class NativeAccountAddState(
    /** The person's name in the account. */
    val name: TextFieldModel,
    /**
     * Whether the relay keeps encrypted changes for devices that are offline. It starts as linked
     * devices have it on this device.
     */
    val relayStorage: SwitchFieldModel,
    /** Opens the peer-to-peer accounts guide on the Keyguard website. */
    val onGuideClick: () -> Unit,
    val isLoading: Boolean = false,
    val onAddClick: (() -> Unit)? = null,
    /** Adds the account from another device that has it, in place of making a new one. */
    val onJoinClick: (() -> Unit)? = null,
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
