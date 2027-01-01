package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.util.webauthn.crypto.PasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignatureAlgorithm
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskey
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyPubKeyCredParams

/** A new passkey uses the first of these that the site accepts, whatever the order of the site. */
private val PREFERRED_ALGORITHMS = listOf(
    PasskeySignatureAlgorithm.ES384,
    PasskeySignatureAlgorithm.ES256,
)

/**
 * The algorithms of new passkeys, the most preferred first. The Windows provider has a copy
 * of this list in protocol.rs.
 */
val PasskeyCrypto.registrationAlgorithms: Set<PasskeySignatureAlgorithm>
    get() = PREFERRED_ALGORITHMS.intersect(supportedAlgorithms) + supportedAlgorithms

internal const val PUBLIC_KEY_CREDENTIAL_TYPE = "public-key"

private val DEFAULT_PUB_KEY_CRED_PARAMS = listOf(
    PasskeySignatureAlgorithm.ES256,
    PasskeySignatureAlgorithm.RS256,
).map { algorithm ->
    CreatePasskeyPubKeyCredParams(
        alg = algorithm.coseValue.toDouble(),
        type = PUBLIC_KEY_CREDENTIAL_TYPE,
    )
}

fun CreatePasskey.pubKeyCredParamsOrDefaults(): List<CreatePasskeyPubKeyCredParams> {
    if (pubKeyCredParams.isNotEmpty()) {
        return pubKeyCredParams
    }

    // WebAuthn create() defaults an empty pkOptions.pubKeyCredParams list
    // to public-key ES256 and RS256 before checking whether the authenticator
    // supports any allowed algorithm.
    // Spec:
    // - https://www.w3.org/TR/webauthn-3/#sctn-createCredential
    return DEFAULT_PUB_KEY_CRED_PARAMS
}

fun findPasskeyAlgorithmOrNull(
    data: CreatePasskey,
    supportedAlgorithms: Set<PasskeySignatureAlgorithm>,
): PasskeySignatureAlgorithm? {
    return findPasskeyAlgorithmOrNull(data.pubKeyCredParamsOrDefaults(), supportedAlgorithms)
}

/**
 * The algorithm of a new passkey: ES384, then ES256, then the first supported one in the
 * order of the site.
 */
fun findPasskeyAlgorithmOrNull(
    pubKeyCredParams: List<CreatePasskeyPubKeyCredParams>,
    supportedAlgorithms: Set<PasskeySignatureAlgorithm>,
): PasskeySignatureAlgorithm? {
    val accepted = pubKeyCredParams.mapNotNull { parameters ->
        supportedAlgorithms.firstOrNull { algorithm ->
            parameters.type == PUBLIC_KEY_CREDENTIAL_TYPE &&
                parameters.alg == algorithm.coseValue.toDouble()
        }
    }
    return PREFERRED_ALGORITHMS.firstOrNull { it in accepted } ?: accepted.firstOrNull()
}

fun requirePasskeyAlgorithm(
    data: CreatePasskey,
    supportedAlgorithms: Set<PasskeySignatureAlgorithm>,
): PasskeySignatureAlgorithm =
    requirePasskeyAlgorithm(data.pubKeyCredParamsOrDefaults(), supportedAlgorithms)

internal fun requirePasskeyAlgorithm(
    pubKeyCredParams: List<CreatePasskeyPubKeyCredParams>,
    supportedAlgorithms: Set<PasskeySignatureAlgorithm>,
): PasskeySignatureAlgorithm =
    findPasskeyAlgorithmOrNull(
        pubKeyCredParams = pubKeyCredParams,
        supportedAlgorithms = supportedAlgorithms,
    ) ?: throw WebAuthnNotSupportedException(
        // WebAuthn L3 create() throws NotSupportedError when no
        // pubKeyCredParams entry has type "public-key" or no listed
        // public-key algorithm is supported by the authenticator.
        // Spec:
        // - https://www.w3.org/TR/webauthn-3/#sctn-createCredential
        // - https://www.w3.org/TR/webauthn-3/#sctn-createCredential-exceptions
        message = "None of the allowed public key parameters are supported by the app.",
    )
