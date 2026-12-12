package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.entity.ProfileEntity

/**
 * Decodes the profile of the server. Its keys are the ones that the
 * [keyring] unwrapped from it, and so is its security version.
 */
fun BitwardenProfile.Companion.decode(
    accountId: String,
    entity: ProfileEntity,
    unofficialServer: Boolean,
    keyring: BitwardenKeyring,
    base64Service: Base64Service,
) = BitwardenProfile(
    accountId = accountId,
    profileId = entity.id,
    keyBase64 = base64Service.encodeToString(keyring.userKey.encoded),
    privateKeyBase64 = base64Service.encodeToString(keyring.privateKey.privateKey),
    securityVersion = keyring.securityVersion,
    avatarColor = entity.avatarColor,
    culture = entity.culture,
    name = entity.name.orEmpty(),
    email = entity.email,
    emailVerified = entity.emailVerified,
    premium = entity.premium,
    premiumFromOrganization = entity.premiumFromOrganization,
    creationDate = entity.creationDate,
    securityStamp = entity.securityStamp,
    twoFactorEnabled = entity.twoFactorEnabled,
    masterPasswordHint = entity.masterPasswordHint,
    unofficialServer = unofficialServer,
)
