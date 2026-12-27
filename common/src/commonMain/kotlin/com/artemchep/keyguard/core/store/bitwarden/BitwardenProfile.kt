package com.artemchep.keyguard.core.store.bitwarden

import com.artemchep.keyguard.common.model.icon.AccountIcons
import arrow.optics.optics
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Serializable
@optics
data class BitwardenProfile(
    /**
     * Id of the bitwarden account, generated on
     * login.
     */
    val accountId: String,
    val profileId: String,
    // common
    val avatarColor: String? = null,
    val name: String,
    val description: String? = null,
    val keyBase64: String,
    val privateKeyBase64: String,
    /**
     * The version of the signed security state of the account, or `null` for
     * an account that predates account encryption v2. Once trusted it never
     * decreases, see `BitwardenKeyring.sealsOwnCiphers`.
     */
    val securityVersion: Long? = null,
    val culture: String = "",
    val email: String,
    /** `null` if the email can not be verified */
    val emailVerified: Boolean? = null,
    val premium: Boolean? = null,
    // Keyguard-specific field
    val hidden: Boolean = false,
    val securityStamp: String = "",
    val twoFactorEnabled: Boolean? = null,
    val masterPasswordHint: String?,
    val masterPasswordHintEnabled: Boolean? = true,
    val unofficialServer: Boolean = false,
    val serverVersion: String? = null,
    val creationDate: Instant? = null,
    val premiumFromOrganization: Boolean = false,
    val accountIcons: AccountIcons = AccountIcons(),
    /** An older row can contain a local label. Opt in only when deriving a name from a native account. */
    val useNativePersonName: Boolean = false,
) {
    companion object;
}
