package com.artemchep.keyguard.android.ipc

import com.artemchep.keyguard.nativecrypto.NativeCryptoSsh
import com.artemchep.keyguard.nativecrypto.NativeSshKeyType
import com.artemchep.keyguard.nativecrypto.NativeSshPublicKey
import org.openintents.ssh.authentication.SshAuthenticationApi

/**
 * Glue between the shared native SSH implementation ([NativeCryptoSsh]) and
 * the OpenIntents SSH Authentication API contract. Key parsing, SPKI
 * encoding, and signing all live in the shared layer; only the API enum and
 * flag mapping is Android-specific.
 */
internal fun NativeSshPublicKey.toSshAuthenticationApiAlgorithm(): Int = when (type) {
    NativeSshKeyType.RSA -> SshAuthenticationApi.RSA
    NativeSshKeyType.ED25519 -> SshAuthenticationApi.EDDSA
    NativeSshKeyType.ECDSA_P256,
    NativeSshKeyType.ECDSA_P384,
    NativeSshKeyType.ECDSA_P521,
    -> SshAuthenticationApi.ECDSA

    // The API has no constant for it, and [NativeCryptoSsh.decodePublicKey]
    // refuses it, as Keyguard does not support its SubjectPublicKeyInfo
    // form, so such keys never reach this point.
    NativeSshKeyType.MLDSA44_ED25519 ->
        throw IllegalArgumentException("ssh-mldsa44-ed25519 has no SSH Authentication API algorithm")
}

/** Every hash selector declared by SSH Authentication API v1. */
internal val SSH_AUTHENTICATION_API_HASH_ALGORITHMS: Set<Int> = setOf(
    SshAuthenticationApi.SHA1,
    SshAuthenticationApi.SHA224,
    SshAuthenticationApi.SHA256,
    SshAuthenticationApi.SHA384,
    SshAuthenticationApi.SHA512,
    SshAuthenticationApi.RIPEMD160,
)

/**
 * Maps the OpenIntents hash selection to the ssh-agent signature flags
 * consumed by [NativeCryptoSsh.sign], or null when the key type and hash
 * combination is unsupported.
 */
internal fun sshAgentSignatureFlags(
    keyType: String,
    hashAlgorithm: Int,
): Int? = when (keyType) {
    // Ed25519 always uses its fixed internal hash behavior. The API's supported
    // hash values are accepted for compatibility but do not alter the signature.
    NativeCryptoSsh.ALGORITHM_SSH_ED25519 -> when (hashAlgorithm) {
        in SSH_AUTHENTICATION_API_HASH_ALGORITHMS -> 0
        else -> null
    }

    NativeCryptoSsh.ALGORITHM_SSH_RSA -> when (hashAlgorithm) {
        SshAuthenticationApi.SHA1 -> 0
        SshAuthenticationApi.SHA256 -> NativeCryptoSsh.AGENT_FLAG_RSA_SHA2_256
        SshAuthenticationApi.SHA512 -> NativeCryptoSsh.AGENT_FLAG_RSA_SHA2_512
        else -> null
    }

    // The curve fixes the hash (RFC 5656): SHA-256, SHA-384 or SHA-512. As
    // with Ed25519, the API's hash values are accepted but do not alter the
    // signature; another hash would only give a signature servers reject.
    NativeCryptoSsh.ALGORITHM_ECDSA_SHA2_NISTP256,
    NativeCryptoSsh.ALGORITHM_ECDSA_SHA2_NISTP384,
    NativeCryptoSsh.ALGORITHM_ECDSA_SHA2_NISTP521,
    -> when (hashAlgorithm) {
        in SSH_AUTHENTICATION_API_HASH_ALGORITHMS -> 0
        else -> null
    }

    else -> null
}

internal fun isSupportedSshAuthenticationApiVersion(version: Int): Boolean =
    version == SshAuthenticationApi.API_VERSION
