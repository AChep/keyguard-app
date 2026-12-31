package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeHashAlgorithm
import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyPublicKey
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignResult
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignatureAlgorithm
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.uuid.Uuid

/**
 * Registration and assertion operations, invoked after provider consent and RP validation.
 * [decodeStoredPrivateKey] returns caller-owned bytes or null for an invalid encoding;
 * the authenticator clears those bytes after signing, including on failure.
 */
class WebAuthnAuthenticator(
    private val json: Json,
    private val authenticatorDataFactory: WebAuthnAuthenticatorDataFactory,
    // Storage encodings differ from WebAuthn's base64url wire encoding.
    private val decodeStoredPrivateKey: (String) -> ByteArray? = PasskeyBase64::decodeStoredKeyOrNull,
    private val passkeyCrypto: PasskeyCrypto = NativePasskeyCrypto,
    private val generateCredentialId: () -> String = { Uuid.random().toString() },
    private val hashSha256: (ByteArray) -> ByteArray = NativeCrypto.primitives::sha256,
    private val hmacSha256: (key: ByteArray, data: ByteArray) -> ByteArray = { key, data ->
        NativeCrypto.primitives.hmac(key, data, NativeHashAlgorithm.SHA_256)
    },
    private val randomBytes: (Int) -> ByteArray = NativeCrypto.primitives::randomBytes,
) {
    val registrationAlgorithms: Set<PasskeySignatureAlgorithm> = passkeyCrypto.registrationAlgorithms

    /** A copy of the AAGUID in this authenticator's attested credential data. */
    fun aaguid(): ByteArray = authenticatorDataFactory.aaguid()

    fun createCredential(
        data: CreatePasskey,
        context: WebAuthnCallerContext,
        userVerified: Boolean,
        transports: List<String>,
        credentials: List<WebAuthnCredential> = emptyList(),
    ): WebAuthnRegistrationResult {
        val result = createCredential(data.toRegistrationRequest(context.rpId), userVerified, credentials)
        return try {
            val clientData = clientDataJsonBytes(json, "webauthn.create", data.challenge, context)
            val response = registrationResponseJson(
                clientData = clientData,
                authenticatorData = result.authenticatorData,
                attestationObject = result.attestationObject,
                publicKeyAlgorithm = result.publicKeyAlgorithm,
                publicKey = result.publicKey,
                transports = transports,
            )
            val clientExtensionResults = if (result.prfEnabled) {
                prfClientExtensionResults(enabled = true, results = result.prfResults)
            } else {
                JsonObject(emptyMap())
            }
            WebAuthnRegistrationResult(
                responseJson = json.encodeToString(
                    credentialResponseJson(result.credentialId, response, clientExtensionResults),
                ),
                credential = result.credential,
            )
        } finally {
            result.clear()
        }
    }

    fun createCredential(
        request: WebAuthnRegistrationRequest,
        userVerified: Boolean,
        credentials: List<WebAuthnCredential> = emptyList(),
        authenticatorExtensions: ((WebAuthnPrfValues?) -> ByteArray?)? = null,
    ): WebAuthnCredentialCreationResult {
        val algorithm = requirePasskeyAlgorithm(
            pubKeyCredParams = request.pubKeyCredParams,
            supportedAlgorithms = registrationAlgorithms,
        )
        requireNoExcludedPasskeyCredential(
            excludedCredentialIds = request.excludedCredentialIds,
            rpId = request.rpId,
            credentials = credentials,
        )

        val key = generateRegistrationKey(algorithm)
        val credentialId = generateCredentialId()
        val credentialIdBytes = PasskeyCredentialId.encode(credentialId)
        val userVerifiedFlag = webAuthnUserVerifiedFlag(
            requirement = request.userVerification,
            userVerified = userVerified,
        )
        // Keep the PRF secret stable across devices even if a site
        // first requests the extension after registration.
        val prfSecret = randomBytes(WEBAUTHN_PRF_SECRET_BYTES)
        var results: WebAuthnPrfValues? = null
        var succeeded = false
        return try {
            results = request.prf?.let { prf -> evaluatePrf(prfSecret, prf.eval, prf.salted) }
            val authData = authenticatorDataFactory.encodeAuthenticatorData(
                rpId = request.rpId,
                signCount = 0,
                credentialId = credentialIdBytes,
                credentialPublicKey = key.cosePublicKey,
                attestation = request.attestation,
                userVerified = userVerifiedFlag,
                userPresent = true,
                extensions = authenticatorExtensions?.invoke(results),
            )
            WebAuthnCredentialCreationResult(
                credential = key.toCredential(
                    request = request,
                    credentialId = credentialId,
                    prfSecret = PasskeyBase64.encodeToString(prfSecret),
                ),
                credentialId = credentialIdBytes,
                authenticatorData = authData,
                attestationObject = webAuthnNoneAttestationObject(authData),
                publicKeyAlgorithm = algorithm.coseValue,
                publicKey = key.spkiPublicKey,
                prfEnabled = request.prf != null,
                prfResults = results,
            ).also { succeeded = true }
        } finally {
            prfSecret.fill(0)
            if (!succeeded) results?.clear()
        }
    }

    fun getAssertion(
        request: WebAuthnAssertionRequest,
        context: WebAuthnCallerContext,
        credential: WebAuthnCredential,
        userVerified: Boolean,
        clientDataHash: ByteArray? = null,
    ): String {
        requireCredentialRpIdMatchesRequest(
            credential = credential,
            rpId = context.rpId,
        )
        requireCredentialAllowed(
            credential = credential,
            allowCredentials = request.allowedCredentials,
        )

        val clientData = clientDataJsonBytes(
            json = json,
            type = "webauthn.get",
            challenge = PasskeyBase64.encodeToString(request.challenge),
            context = context,
        )
        val prf = request.prf?.let { inputs ->
            PasskeyCredentialId.encodeOrNull(credential.credentialId)
                ?.let(inputs::valuesFor)
        }
        val result = getAssertion(
            request = WebAuthnAssertionHashRequest(
                rpId = context.rpId,
                clientDataHash = clientDataHash ?: hashSha256(clientData),
                userVerification = request.userVerification,
                allowedCredentials = request.allowedCredentials,
                prf = prf,
            ),
            credential = credential,
            userVerified = userVerified,
        )
        return try {
            val response = assertionResponseJson(
                clientDataJson = PasskeyBase64.encodeToString(clientData),
                authenticatorData = PasskeyBase64.encodeToString(result.authenticatorData),
                signature = PasskeyBase64.encodeToString(result.signature),
                userHandle = result.userHandle,
            )
            val clientExtensionResults = if (request.prf != null) {
                prfClientExtensionResults(enabled = null, results = result.prfResults)
            } else {
                JsonObject(emptyMap())
            }
            json.encodeToString(credentialResponseJson(result.credentialId, response, clientExtensionResults))
        } finally {
            result.clear()
        }
    }

    fun getAssertion(
        request: WebAuthnAssertionHashRequest,
        credential: WebAuthnCredential,
        userVerified: Boolean,
        authenticatorExtensions: ((WebAuthnPrfValues?) -> ByteArray?)? = null,
        userPresent: Boolean = true,
    ): WebAuthnAssertionResult {
        requireCredentialRpIdMatchesRequest(credential, request.rpId)
        requireCredentialAllowed(credential, request.allowedCredentials)

        val credentialIdBytes = PasskeyCredentialId.encodeOrNull(credential.credentialId)
            ?: throw WebAuthnEncodingException("The stored passkey credential ID is malformed.")

        // Modern Bitwarden seems to use 0 for passkeys without a signature
        // counter. Non-zero counters are legacy; we preserve them but
        // do not increment them because keeping counters monotonic
        // across devices requires sync coordination.
        val counter = (credential.counter ?: 0).coerceAtLeast(0)
        val userVerifiedFlag = webAuthnUserVerifiedFlag(
            requirement = request.userVerification,
            userVerified = userVerified,
        )
        // Evaluate PRF first: authenticator extension outputs are part of the signed data.
        val results = assertionPrf(credential, request)
        var succeeded = false
        return try {
            val authData = authenticatorDataFactory.encodeAuthenticatorData(
                rpId = request.rpId,
                signCount = counter,
                credentialId = credentialIdBytes,
                credentialPublicKey = null,
                userVerified = userVerifiedFlag,
                userPresent = userPresent,
                extensions = authenticatorExtensions?.invoke(results),
            )
            WebAuthnAssertionResult(
                credentialId = credentialIdBytes,
                authenticatorData = authData,
                signature = signAssertion(credential, authData, request.clientDataHash),
                // Readable whenever there is no allow list: requireCredentialAllowed checked it.
                userHandle = credential.userHandleBytes(),
                prfResults = results,
                userName = if (userVerifiedFlag) credential.userName.orEmpty() else null,
                userDisplayName = if (userVerifiedFlag) credential.userDisplayName.orEmpty() else null,
            ).also { succeeded = true }
        } finally {
            if (!succeeded) results?.clear()
        }
    }

    private fun assertionPrf(
        credential: WebAuthnCredential,
        request: WebAuthnAssertionHashRequest,
    ): WebAuthnPrfValues? = credential.prfSecret
        ?.takeIf { request.prf != null }
        ?.let(PasskeyBase64::decodePrfSecretOrNull)
        ?.let { secret ->
            try {
                evaluatePrf(secret, request.prf, request.prfSalted)
            } finally {
                secret.fill(0)
            }
        }

    /**
     * A credential has a single PRF, which "MUST be independent of the state
     * of user verification" (WebAuthn L3 §10.1.4): the inputs are evaluated
     * even when the authenticator data does not report a verified user.
     */
    private fun evaluatePrf(
        secret: ByteArray,
        values: WebAuthnPrfValues?,
        salted: Boolean,
    ): WebAuthnPrfValues? = values?.evaluate(secret, salted, hmacSha256, hashSha256)

    private fun generateRegistrationKey(algorithm: PasskeySignatureAlgorithm): RegistrationKey {
        val material = passkeyCrypto.generate(algorithm)
        try {
            val publicKey = material.publicKey
            check(publicKey.profile.signatureAlgorithm == algorithm)
            val coseKey = when (publicKey) {
                is PasskeyPublicKey.EcP256 -> coseKeyEs256(publicKey.x, publicKey.y)
                is PasskeyPublicKey.EcP384 -> coseKeyEs384(publicKey.x, publicKey.y)
                is PasskeyPublicKey.EcP521 -> coseKeyEs512(publicKey.x, publicKey.y)
                is PasskeyPublicKey.MlDsa -> coseKeyMlDsa(publicKey)
                is PasskeyPublicKey.Ed25519 -> coseKeyEdDsa(publicKey.raw)
                is PasskeyPublicKey.Rsa -> coseKeyRs256(publicKey.modulus, publicKey.exponent)
            }
            return RegistrationKey(
                profile = material.profile,
                encodedPrivateKey = PasskeyBase64.encodeToString(material.privateKeyPkcs8),
                cosePublicKey = coseKey,
                spkiPublicKey = publicKey.spki.copyOf(),
            )
        } finally {
            material.clear()
        }
    }

    private fun requireSignatureAlgorithm(credential: WebAuthnCredential): PasskeySignatureAlgorithm =
        credential.storedSignatureAlgorithm()
            ?.takeIf { it in passkeyCrypto.supportedAlgorithms }
            ?: throw storedPasskeyKeyEncodingError()

    private fun signAssertion(
        credential: WebAuthnCredential,
        authenticatorData: ByteArray,
        clientDataHash: ByteArray,
    ): ByteArray {
        val algorithm = requireSignatureAlgorithm(credential)
        val privateKeyPkcs8 = decodeStoredPrivateKey(credential.keyValue)
            ?: throw storedPasskeyKeyEncodingError()
        val dataToSign = authenticatorData + clientDataHash
        val result = try {
            passkeyCrypto.sign(
                algorithm = algorithm,
                privateKeyPkcs8 = privateKeyPkcs8,
                data = dataToSign,
            )
        } finally {
            privateKeyPkcs8.fill(0)
            dataToSign.fill(0)
        }
        return when (result) {
            is PasskeySignResult.Success -> result.signature
            is PasskeySignResult.Error -> throw storedPasskeyKeyEncodingError()
        }
    }
}

/** Check metadata and bound the input before decoding the stored PKCS#8 key. */
fun WebAuthnCredential.isSignableStoredKey(): Boolean = storedSignatureAlgorithm() != null

private fun WebAuthnCredential.storedSignatureAlgorithm(): PasskeySignatureAlgorithm? {
    if (keyType != PUBLIC_KEY_CREDENTIAL_TYPE ||
        keyValue.length > PasskeyBase64.MAX_ENCODED_KEY_CHARS || keyValue.isBlank()
    ) {
        return null
    }
    return PasskeyKeyProfile.fromStored(keyAlgorithm, keyCurve)?.signatureAlgorithm
}

private fun storedPasskeyKeyEncodingError() = WebAuthnEncodingException(
    message = "The stored passkey key is malformed or unsupported.",
)

private class RegistrationKey(
    private val profile: PasskeyKeyProfile,
    private val encodedPrivateKey: String,
    val cosePublicKey: ByteArray,
    val spkiPublicKey: ByteArray,
) {
    fun toCredential(
        request: WebAuthnRegistrationRequest,
        credentialId: String,
        prfSecret: String?,
    ): WebAuthnCredential {
        return WebAuthnCredential(
            credentialId = credentialId,
            keyType = "public-key",
            keyAlgorithm = profile.keyAlgorithm,
            keyCurve = profile.keyCurve,
            keyValue = encodedPrivateKey,
            rpId = request.rpId,
            rpName = request.rpName,
            counter = 0,
            userHandle = request.userHandle,
            userName = request.userName,
            userDisplayName = request.userDisplayName,
            discoverable = request.discoverable,
            prfSecret = prfSecret,
        )
    }
}
