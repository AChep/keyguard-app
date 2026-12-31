package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.util.webauthn.crypto.PasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignatureAlgorithm
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskey
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyPubKeyCredParams

// Temporary rollout switches. Keep the Windows provider's protocol.rs flags in sync.
const val ENABLE_ES384_PASSKEY_CREATION = true
const val ENABLE_ES512_PASSKEY_CREATION = false
const val ENABLE_ML_DSA_PASSKEY_CREATION = false

/** Registration policy only. Existing credentials use the full signing algorithm set. */
val PasskeyCrypto.registrationAlgorithms: Set<PasskeySignatureAlgorithm>
    get() = supportedAlgorithms.filterTo(linkedSetOf()) {
        when (it) {
            PasskeySignatureAlgorithm.ES256 -> true
            PasskeySignatureAlgorithm.ES384 -> ENABLE_ES384_PASSKEY_CREATION
            PasskeySignatureAlgorithm.ES512 -> ENABLE_ES512_PASSKEY_CREATION
            PasskeySignatureAlgorithm.ML_DSA_44,
            PasskeySignatureAlgorithm.ML_DSA_65,
            PasskeySignatureAlgorithm.ML_DSA_87 -> ENABLE_ML_DSA_PASSKEY_CREATION
            PasskeySignatureAlgorithm.EDDSA,
            PasskeySignatureAlgorithm.RS256 -> false
        }
    }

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

fun findPasskeyAlgorithmOrNull(
    pubKeyCredParams: List<CreatePasskeyPubKeyCredParams>,
    supportedAlgorithms: Set<PasskeySignatureAlgorithm>,
): PasskeySignatureAlgorithm? {
    return pubKeyCredParams.firstNotNullOfOrNull { parameters ->
        supportedAlgorithms.firstOrNull { algorithm ->
            parameters.type == "public-key" &&
                parameters.alg == algorithm.coseValue.toDouble()
        }
    }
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
