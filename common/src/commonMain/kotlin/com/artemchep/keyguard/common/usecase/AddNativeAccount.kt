package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken

/**
 * Creates a native account on this device and returns its
 * local id.
 */
interface AddNativeAccount :
    (
        AddNativeAccountParams,
    ) -> IO<AccountId>

data class AddNativeAccountParams(
    /** The person's name in the account. */
    val name: String,
    /** The app password, which wraps the person's signing seed. */
    val password: String,
    /**
     * The account's type, fixed once it is made: private, or shareable, which its owner
     * invites people into.
     */
    val type: NativeAccountToken.Type = NativeAccountToken.Type.Private,
    /**
     * `true` to let the relay keep encrypted changes for devices that are offline
     * ([NativeAccountToken.relayStorage]). Devices added later take this choice.
     */
    val relayStorage: Boolean = true,
) {
    override fun toString(): String = "AddNativeAccountParams(name=$name, type=$type, relayStorage=$relayStorage)"
}
