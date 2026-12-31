package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.util.webauthn.entity.CreatePasskey
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyAuthenticatorSelection
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyPubKeyCredParams
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyRelyingParty
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyUser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeWebAuthnTest {
    @Test
    fun `binary registration signs with either vault key encoding`() {
        verifyRegistration(-7, "P-256", "SHA256withECDSA")
        if (ENABLE_ES384_PASSKEY_CREATION) {
            verifyRegistration(-35, "P-384", "SHA384withECDSA")
        }
        if (ENABLE_ES512_PASSKEY_CREATION) {
            verifyRegistration(-36, "P-521", "SHA512withECDSA")
        }
    }

    private fun verifyRegistration(algorithm: Int, curve: String, signatureAlgorithm: String) {
        val authenticator = WebAuthnAuthenticator(
            json = Json,
            authenticatorDataFactory = WebAuthnAuthenticatorDataFactory(ByteArray(16)),
        )
        val registration = authenticator.createCredential(
            WebAuthnRegistrationRequest(
                rpId = "example.com",
                userHandle = "dXNlcg",
                pubKeyCredParams = listOf(
                    CreatePasskeyPubKeyCredParams(algorithm.toDouble(), "public-key"),
                ),
                discoverable = true,
            ),
            userVerified = true,
        )
        assertEquals(algorithm, registration.publicKeyAlgorithm)
        assertEquals("ECDSA", registration.credential.keyAlgorithm)
        assertEquals(curve, registration.credential.keyCurve)
        assertTrue(registration.credential.isSignableStoredKey())
        if (algorithm == -35) {
            val point = registration.publicKey.takeLast(96).toByteArray()
            val cose = "a501020338222002215830".hexToByteArray() + point.copyOfRange(0, 48) +
                "225830".hexToByteArray() + point.copyOfRange(48, 96)
            assertContentEquals(cose, registration.authenticatorData.takeLast(cose.size).toByteArray())
        }
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(registration.publicKey))
        val privateKey = PasskeyBase64.decode(registration.credential.keyValue)
        val standardKey = try {
            Base64.getEncoder().encodeToString(privateKey)
        } finally {
            privateKey.fill(0)
        }
        val clientHash = MessageDigest.getInstance("SHA-256")
            .digest("client data from the provider".encodeToByteArray())
        for (keyValue in listOf(registration.credential.keyValue, standardKey)) {
            val assertion = authenticator.getAssertion(
                WebAuthnAssertionHashRequest(
                    rpId = "example.com",
                    clientDataHash = clientHash,
                    userVerification = "required",
                    allowedCredentials = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(emptyList()),
                ),
                credential = registration.credential.copy(keyValue = keyValue),
                userVerified = true,
            )
            val verifier = Signature.getInstance(signatureAlgorithm)
            verifier.initVerify(publicKey)
            verifier.update(assertion.authenticatorData + clientHash)
            assertTrue(verifier.verify(assertion.signature))
        }
    }

    @Test
    fun `an external P-384 or P-521 PKCS8 key in Bitwarden fields signs without registration`() {
        verifyExternalKey("P-384", "secp384r1", "SHA384withECDSA")
        verifyExternalKey("P-521", "secp521r1", "SHA512withECDSA")
    }

    private fun verifyExternalKey(curve: String, curveSpec: String, signatureAlgorithm: String) {
        val pair = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec(curveSpec))
            generateKeyPair()
        }
        val der = pair.private.encoded
        val credential = WebAuthnCredential(
            credentialId = "b64.6NiHiekW4ZY8vYHa-ucbvA",
            keyType = "public-key",
            keyAlgorithm = "ECDSA",
            keyCurve = curve,
            keyValue = try {
                Base64.getUrlEncoder().withoutPadding().encodeToString(der)
            } finally {
                der.fill(0)
            },
            rpId = "example.com",
            discoverable = true,
            userHandle = "dXNlcg",
        )
        val hash = ByteArray(32) { it.toByte() }
        val request = WebAuthnAssertionHashRequest(
            credential.rpId, hash, "required", WebAuthnAllowedCredentialDescriptors.NONE,
        )
        assertTrue(credential.canAnswer(request.rpId, request.allowedCredentials))
        val authenticator = WebAuthnAuthenticator(Json, WebAuthnAuthenticatorDataFactory(ByteArray(16)))
        val assertion = authenticator.getAssertion(request, credential, true)
        val verifier = Signature.getInstance(signatureAlgorithm)
        verifier.initVerify(pair.public)
        verifier.update(assertion.authenticatorData + hash)
        assertTrue(verifier.verify(assertion.signature))
    }

    @Test
    fun `native registration key produces an independently verified assertion`() {
        val authenticator = WebAuthnAuthenticator(
            json = Json,
            authenticatorDataFactory = WebAuthnAuthenticatorDataFactory(ByteArray(16)),
            decodeStoredPrivateKey = PasskeyBase64::decode,
        )
        val caller = WebAuthnCallerContext("https://example.com", "example.com")
        val registration = authenticator.createCredential(
            data = CreatePasskey(
                challenge = "YQ",
                pubKeyCredParams = emptyList(),
                rp = CreatePasskeyRelyingParty("example.com", "Example"),
                user = CreatePasskeyUser("dXNlcg", "alice", "Alice"),
                authenticatorSelection = CreatePasskeyAuthenticatorSelection(residentKey = "required"),
            ),
            context = caller,
            userVerified = true,
            transports = listOf("internal"),
        )
        val registeredResponse = registration.responseJson.webAuthnResponse()
        val publicKey = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(PasskeyBase64.decode(registeredResponse.getValue("publicKey").jsonPrimitive.content)),
        )
        val assertion = authenticator.getAssertion(
            request = WebAuthnAssertionRequest(
                challenge = byteArrayOf(0x62),
                userVerification = "required",
                allowedCredentials = WebAuthnAllowedCredentialDescriptors(false, emptyList()),
            ),
            context = caller,
            credential = registration.credential,
            userVerified = true,
        )
        val response = assertion.webAuthnResponse()
        val authData = PasskeyBase64.decode(response.getValue("authenticatorData").jsonPrimitive.content)
        val clientData = PasskeyBase64.decode(response.getValue("clientDataJSON").jsonPrimitive.content)
        val signature = PasskeyBase64.decode(response.getValue("signature").jsonPrimitive.content)
        val sha256 = MessageDigest.getInstance("SHA-256")
        assertContentEquals(sha256.digest("example.com".encodeToByteArray()), authData.copyOfRange(0, 32))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(publicKey)
        verifier.update(authData + sha256.digest(clientData))
        assertTrue(verifier.verify(signature))
    }
}
