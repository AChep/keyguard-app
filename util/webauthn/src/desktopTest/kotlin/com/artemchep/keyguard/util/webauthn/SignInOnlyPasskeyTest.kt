package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyInspectionResult
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyPublicKey
import kotlinx.serialization.json.Json
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** EdDSA and RS256 passkeys made by another app, here the JDK, which also verifies the signatures. */
class SignInOnlyPasskeyTest {
    private val authenticator = WebAuthnAuthenticator(Json, WebAuthnAuthenticatorDataFactory(ByteArray(16)))

    @Test
    fun `an Ed25519 passkey signs in with EdDSA`() {
        val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        checkSignIn(keyPair, PasskeyKeyProfile.ED25519, verifier = "Ed25519", signatureSize = 64)
    }

    @Test
    fun `an RSA passkey of 2048 or 3072 bits signs in with RS256`() {
        for (bits in listOf(2048, 3072)) {
            checkSignIn(rsaKeyPair(bits), PasskeyKeyProfile.RSA, "SHA256withRSA", signatureSize = bits / 8)
        }
    }

    @Test
    fun `a passkey of another RSA size or stored under another algorithm does not sign in`() {
        val rsa1024 = credential(rsaKeyPair(bits = 1024), PasskeyKeyProfile.RSA)
        val ed25519 = credential(KeyPairGenerator.getInstance("Ed25519").generateKeyPair(), PasskeyKeyProfile.RSA)
        val rsa = credential(rsaKeyPair(bits = 2048), PasskeyKeyProfile.ED25519)
        for (credential in listOf(rsa1024, ed25519, rsa)) {
            assertFailsWith<WebAuthnEncodingException> { authenticator.getAssertion(request, credential, true) }
        }
    }

    private fun checkSignIn(
        keyPair: KeyPair,
        profile: PasskeyKeyProfile,
        verifier: String,
        signatureSize: Int,
    ) {
        val inspection = NativePasskeyCrypto.inspect(keyPair.private.encoded)
        val material = assertIs<PasskeyKeyInspectionResult.Success>(inspection).keyMaterial
        assertEquals(profile, material.profile)
        val publicKey = assertIs<PasskeyPublicKey.SignInOnly>(material.publicKey)
        assertContentEquals(keyPair.public.encoded, publicKey.spki)
        material.clear()
        assertTrue((material.privateKeyPkcs8 + publicKey.spki).all { it == 0.toByte() })

        val credential = credential(keyPair, profile)
        assertTrue(credential.canAnswer(request.rpId, request.allowedCredentials))
        val assertion = authenticator.getAssertion(request, credential, true)
        assertEquals(signatureSize, assertion.signature.size)
        val signature = Signature.getInstance(verifier)
        signature.initVerify(keyPair.public)
        signature.update(assertion.authenticatorData + request.clientDataHash)
        assertTrue(signature.verify(assertion.signature))
    }

    private fun rsaKeyPair(bits: Int): KeyPair = KeyPairGenerator.getInstance("RSA")
        .apply { initialize(bits) }
        .generateKeyPair()

    private fun credential(
        keyPair: KeyPair,
        profile: PasskeyKeyProfile,
    ) = WebAuthnCredential(
        credentialId = "b64.6NiHiekW4ZY8vYHa-ucbvA",
        keyType = "public-key",
        keyAlgorithm = profile.keyAlgorithm,
        keyCurve = profile.keyCurve,
        keyValue = PasskeyBase64.encodeToString(keyPair.private.encoded),
        rpId = "example.com",
        discoverable = true,
        userHandle = "dXNlcg",
    )

    private val request = WebAuthnAssertionHashRequest(
        rpId = "example.com",
        clientDataHash = ByteArray(32) { it.toByte() },
        userVerification = "required",
        allowedCredentials = WebAuthnAllowedCredentialDescriptors.NONE,
    )
}
