package com.artemchep.keyguard.provider.bitwarden.crypto

import com.artemchep.keyguard.common.service.crypto.AsymmetricCryptoKey
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOrganization
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.provider.bitwarden.entity.AccountKeysEntity
import com.artemchep.keyguard.provider.bitwarden.entity.ProfileEntity
import com.artemchep.keyguard.provider.bitwarden.entity.requireWrappedPrivateKey

/**
 * The unwrapped keys of a Bitwarden account: the user key, the private key
 * and the keys of its organizations.
 *
 * @param securityVersion the version of the signed security state of the
 *   account, or `null` for an account that predates account encryption v2.
 */
class BitwardenKeyring(
    val userKey: BitwardenSymmetricKey,
    val privateKey: AsymmetricCryptoKey,
    val organizationKeys: Map<String, BitwardenSymmetricKey>,
    val securityVersion: Long?,
) {
    companion object {
        /** The security version from which an account seals the items of its own. */
        const val SEALED_CIPHERS_SECURITY_VERSION = 2L
    }

    /**
     * Whether the account keeps the content of each item of its own in one
     * sealed document instead of encrypting every member apart.
     */
    val sealsOwnCiphers: Boolean
        get() = securityVersion != null && securityVersion >= SEALED_CIPHERS_SECURITY_VERSION

    /** The key of the items of [organizationId], or of the user's own items. */
    fun keyFor(organizationId: String?): BitwardenSymmetricKey =
        if (organizationId == null) {
            userKey
        } else {
            organizationKeys[organizationId]
                ?: throw NoSuchElementException("The account has no key of the organization '$organizationId'.")
        }

    /**
     * Whether an item of [organizationId] keeps its content in one sealed
     * document. The items of an organization are never sealed.
     */
    fun sealsCiphersOf(organizationId: String?): Boolean =
        sealsOwnCiphers && organizationId == null
}

/**
 * Unwraps the keys of an account as the server sends them: the stretched
 * [masterKey] unwraps the user key, which unwraps the private key, which
 * unwraps the keys of the organizations.
 *
 * The keys of an account of encryption v2 must be the ones it signed, see
 * [verifyAccountKeys].
 */
fun BitwardenKeyring.Companion.unwrap(
    codec: EncStringCodec,
    masterKey: BitwardenSymmetricKey,
    profile: ProfileEntity,
): BitwardenKeyring {
    val userKey = codec
        .open(profile.key, masterKey, NativeBitwardenContentFormat.SYMMETRIC_KEY)
        .let(BitwardenSymmetricKey::of)
    val privateKey = codec
        .open(profile.requireWrappedPrivateKey(), userKey, NativeBitwardenContentFormat.PKCS8_PRIVATE_KEY)
        .let(::AsymmetricCryptoKey)
    val organizationKeys = profile.organizations.orEmpty().associate { organization ->
        // The private key unwraps a key of an organization.
        val key = codec
            .open(organization.key, userKey, NativeBitwardenContentFormat.SYMMETRIC_KEY, privateKey)
            .let(BitwardenSymmetricKey::of)
        organization.id to key
    }
    val securityVersion = verifyAccountKeys(
        userKey = userKey,
        accountKeys = profile.accountKeys,
        base64Service = codec.base64Service,
    )
    return BitwardenKeyring(
        userKey = userKey,
        privateKey = privateKey,
        organizationKeys = organizationKeys,
        securityVersion = securityVersion,
    )
}

/** The keys of an account as the app stores them, already unwrapped and trusted. */
fun BitwardenKeyring.Companion.of(
    profile: BitwardenProfile,
    organizations: List<BitwardenOrganization>,
    base64Service: Base64Service,
): BitwardenKeyring = BitwardenKeyring(
    userKey = BitwardenSymmetricKey.of(base64Service.decode(profile.keyBase64)),
    privateKey = AsymmetricCryptoKey(base64Service.decode(profile.privateKeyBase64)),
    organizationKeys = organizations.associate { organization ->
        organization.organizationId to BitwardenSymmetricKey.of(base64Service.decode(organization.keyBase64))
    },
    securityVersion = profile.securityVersion,
)

/** The keys of an account do not match what the account signed. */
class UntrustedAccountKeysException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Verifies the keys of an account with its [userKey] and returns the
 * version of its signed security state, or `null` for an account that
 * predates account encryption v2.
 *
 * The user key of a v2 account is a COSE key. Such an account signs its
 * public key and its security state, and the unlock fails unless both are
 * present and verify. The keys of an older
 * account are not signed, so there is nothing to verify.
 */
internal fun verifyAccountKeys(
    userKey: BitwardenSymmetricKey,
    accountKeys: AccountKeysEntity?,
    base64Service: Base64Service,
): Long? {
    if (userKey !is BitwardenSymmetricKey.Cose) return null

    // The user key of a v2 account wraps its signing key as a v2 value.
    val wrappedSigningKey = accountKeys?.signatureKeyPair?.wrappedSigningKey
        ?.coseEncrypt0Base64OrNull()
    val signedPublicKey = accountKeys?.publicKeyEncryptionKeyPair?.signedPublicKey
    val signedSecurityState = accountKeys?.securityState?.securityState
    if (wrappedSigningKey == null || signedPublicKey == null || signedSecurityState == null) {
        throw UntrustedAccountKeysException(
            "The account uses encryption v2, but the server did not send " +
                "its signed keys. You might be in a man-in-the-middle attack!",
        )
    }
    return try {
        NativeCrypto.bitwarden
            .verifyAccountState(
                userKey = userKey.encoded,
                wrappedSigningKey = base64Service.decode(wrappedSigningKey),
                signedPublicKey = base64Service.decode(signedPublicKey),
                signedSecurityState = base64Service.decode(signedSecurityState),
            ).securityVersion
    } catch (e: NativeCryptoException) {
        throw UntrustedAccountKeysException(
            message = "The keys of the account do not match what the account signed " +
                "(${e.code}). You might be in a man-in-the-middle attack!",
            cause = e,
        )
    }
}
