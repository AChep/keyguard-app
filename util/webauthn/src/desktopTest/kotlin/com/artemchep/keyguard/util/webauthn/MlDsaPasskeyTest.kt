package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyInspectionResult
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyPublicKey
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyPubKeyCredParams
import kotlinx.serialization.json.Json
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.jcajce.interfaces.MLDSAPrivateKey
import org.bouncycastle.jcajce.interfaces.MLDSAPublicKey
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MlDsaPasskeyTest {
    private val authenticator = WebAuthnAuthenticator(Json, WebAuthnAuthenticatorDataFactory(ByteArray(16)))
    private val provider = BouncyCastleProvider()

    @Test
    fun `seed-only and combined passkeys sign without registration`() {
        // RFC 9881 seed 00..1f, independently decoded and verified by Bouncy Castle.
        checkAssertion("ML-DSA-44", "MDQCAQAwCwYJYIZIAWUDBAMRBCKAIA", "a3010703382f20590520", 2420)
        checkAssertion("ML-DSA-65", "MDQCAQAwCwYJYIZIAWUDBAMSBCKAIA", "a30107033830205907a0", 3309)
    }

    private fun checkAssertion(name: String, prefix: String, coseHeader: String, size: Int) {
        val encoded = prefix + "ABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4f"
        val credential = WebAuthnCredential(
            credentialId = "b64.6NiHiekW4ZY8vYHa-ucbvA",
            keyType = "public-key",
            keyAlgorithm = name,
            keyCurve = "",
            keyValue = encoded,
            rpId = "example.com",
            discoverable = true,
            userHandle = "dXNlcg",
        )
        val der = Base64.getUrlDecoder().decode(encoded)
        val privateKey = KeyFactory.getInstance("ML-DSA", provider)
            .generatePrivate(PKCS8EncodedKeySpec(der)) as MLDSAPrivateKey
        val material = assertIs<PasskeyKeyInspectionResult.Success>(NativePasskeyCrypto.inspect(der)).keyMaterial
        try {
            val public = assertIs<PasskeyPublicKey.MlDsa>(material.publicKey)
            assertContentEquals(privateKey.publicKey.encoded, public.spki)
            assertContentEquals(coseHeader.hexToByteArray() + privateKey.publicKey.publicData, coseKeyMlDsa(public))
        } finally {
            material.clear()
        }
        assertTrue(assertIs<PasskeyPublicKey.MlDsa>(material.publicKey).raw.all { it == 0.toByte() })
        verifyAssertion(credential, privateKey.publicKey, size)

        // Build the RFC 9881 combined form independently of the native implementation.
        val algorithm = PrivateKeyInfo.getInstance(der).privateKeyAlgorithm
        val seed = DEROctetString(privateKey.seed)
        val expanded = DEROctetString(privateKey.privateData)
        val combined = PrivateKeyInfo(algorithm, DERSequence(arrayOf(seed, expanded))).encoded
        val inspected = assertIs<PasskeyKeyInspectionResult.Success>(NativePasskeyCrypto.inspect(combined))
        try {
            assertContentEquals(der, inspected.keyMaterial.privateKeyPkcs8)
        } finally {
            inspected.keyMaterial.clear()
        }
        val stored = credential.copy(keyValue = PasskeyBase64.encodeToString(combined))
        assertTrue(stored.isIndexable())
        verifyAssertion(stored, privateKey.publicKey, size)
        val expandedOnly = PrivateKeyInfo(algorithm, expanded).encoded
        val unsupported = credential.copy(keyValue = PasskeyBase64.encodeToString(expandedOnly))
        assertTrue(unsupported.isIndexable())
        assertFailsWith<WebAuthnEncodingException> {
            verifyAssertion(unsupported, privateKey.publicKey, size)
        }
    }

    private fun verifyAssertion(credential: WebAuthnCredential, publicKey: MLDSAPublicKey, size: Int) {
        val hash = ByteArray(32) { it.toByte() }
        val request = WebAuthnAssertionHashRequest(
            credential.rpId, hash, "required", WebAuthnAllowedCredentialDescriptors.NONE,
        )
        assertTrue(credential.canAnswer(request.rpId, request.allowedCredentials))
        assertTrue(!credential.copy(keyCurve = "P-256").canAnswer(request.rpId, request.allowedCredentials))
        val assertion = authenticator.getAssertion(request, credential, true)
        assertEquals(size, assertion.signature.size)
        val verifier = Signature.getInstance("ML-DSA", provider)
        verifier.initVerify(publicKey)
        verifier.update(assertion.authenticatorData + hash)
        assertTrue(verifier.verify(assertion.signature))
    }

    private fun checkRegistration(created: WebAuthnCredentialCreationResult, algorithm: Int) {
        val is44 = algorithm == -48
        assertEquals(if (is44) "ML-DSA-44" else "ML-DSA-65", created.credential.keyAlgorithm)
        assertEquals("", created.credential.keyCurve)
        val key = KeyFactory.getInstance("ML-DSA", provider)
            .generatePublic(X509EncodedKeySpec(created.publicKey)) as MLDSAPublicKey
        val header = if (is44) "a3010703382f20590520" else "a30107033830205907a0"
        val cose = header.hexToByteArray() + key.publicData
        assertContentEquals(cose, created.authenticatorData.takeLast(cose.size).toByteArray())
        verifyAssertion(created.credential, key, if (is44) 2420 else 3309)
    }

    @Test
    fun `creation policy filters ML-DSA before applying site preference`() {
        for (algorithm in listOf(-48, -49)) {
            val request = WebAuthnRegistrationRequest(
                rpId = "example.com",
                userHandle = "dXNlcg",
                pubKeyCredParams = listOf(CreatePasskeyPubKeyCredParams(algorithm.toDouble(), "public-key")),
                discoverable = true,
            )
            if (!ENABLE_ML_DSA_PASSKEY_CREATION) {
                assertFailsWith<WebAuthnNotSupportedException> { authenticator.createCredential(request, true) }
            }
            val mixed = request.copy(
                pubKeyCredParams = request.pubKeyCredParams + CreatePasskeyPubKeyCredParams(-7.0, "public-key"),
            )
            val created = authenticator.createCredential(mixed, true)
            try {
                assertEquals(if (ENABLE_ML_DSA_PASSKEY_CREATION) algorithm else -7, created.publicKeyAlgorithm)
                if (ENABLE_ML_DSA_PASSKEY_CREATION) {
                    checkRegistration(created, algorithm)
                }
            } finally {
                created.clear()
            }
        }
    }
}
