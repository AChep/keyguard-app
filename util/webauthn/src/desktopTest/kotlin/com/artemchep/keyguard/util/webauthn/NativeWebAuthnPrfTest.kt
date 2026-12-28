package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeHashAlgorithm
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskey
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyAuthenticatorSelection
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyExtensions
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyPubKeyCredParams
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyRelyingParty
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyUser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class NativeWebAuthnPrfTest {
    /** https://www.w3.org/TR/webauthn-3/#sctn-test-vectors-prf */
    @Test
    fun `evaluates the W3C test vectors`() {
        val secret = W3C_SECRET.hexToByteArray()
        val first = W3C_FIRST_INPUT.hexToByteArray()
        val second = W3C_SECOND_INPUT.hexToByteArray()

        assertEquals(
            W3C_FIRST_OUTPUT,
            webAuthnPrf(secret, first, ::hmacSha256, NativeCrypto.primitives::sha256).toHexString(),
        )
        assertEquals(
            W3C_SECOND_OUTPUT,
            webAuthnPrf(secret, second, ::hmacSha256, NativeCrypto.primitives::sha256).toHexString(),
        )
    }

    @Test
    fun `registration and assertion derive the same outputs`() {
        val authenticator = WebAuthnAuthenticator(
            json = Json,
            authenticatorDataFactory = WebAuthnAuthenticatorDataFactory(ByteArray(16)),
        )
        val caller = WebAuthnCallerContext("https://example.com", "example.com")
        val input = PasskeyBase64.encodeToString("salt".encodeToByteArray())
        val registration = authenticator.createCredential(
            data = CreatePasskey(
                challenge = "YQ",
                pubKeyCredParams = listOf(CreatePasskeyPubKeyCredParams(-7.0, "public-key")),
                rp = CreatePasskeyRelyingParty("example.com", "Example"),
                user = CreatePasskeyUser("dXNlcg", "alice", "Alice"),
                authenticatorSelection = CreatePasskeyAuthenticatorSelection(residentKey = "required"),
                extensions = CreatePasskeyExtensions(
                    prf = Json.parseToJsonElement("""{"eval":{"first":"$input"}}"""),
                ),
            ),
            context = caller,
            userVerified = true,
            transports = listOf("internal"),
        )
        val storedSecret = PasskeyBase64.decode(requireNotNull(registration.credential.prfSecret))
        assertEquals(WEBAUTHN_PRF_SECRET_BYTES, storedSecret.size)

        fun assertPrf(
            credential: WebAuthnCredential,
            values: WebAuthnPrfValues,
        ): JsonObject = authenticator.getAssertion(
            request = WebAuthnAssertionRequest(
                challenge = byteArrayOf(0x62),
                userVerification = "required",
                allowedCredentials = WebAuthnAllowedCredentialDescriptors.NONE,
                prf = WebAuthnPrfAssertionInputs(eval = values),
            ),
            context = caller,
            credential = credential,
            userVerified = true,
        ).prfResults()

        val registered = registration.responseJson.prfResults().decodeBytes("first")
        assertContentEquals(jdkPrf(storedSecret, "salt"), registered)
        assertContentEquals(
            registered,
            assertPrf(registration.credential, WebAuthnPrfValues(PasskeyBase64.decode(input))).decodeBytes("first"),
        )

        // The authenticator uses its default hash and HMAC, so pin them to the W3C vectors too.
        val vectors = assertPrf(
            credential = registration.credential.copy(
                prfSecret = PasskeyBase64.encodeToString(W3C_SECRET.hexToByteArray()),
            ),
            values = WebAuthnPrfValues(
                first = W3C_FIRST_INPUT.hexToByteArray(),
                second = W3C_SECOND_INPUT.hexToByteArray(),
            ),
        )
        assertEquals(W3C_FIRST_OUTPUT, vectors.decodeBytes("first").toHexString())
        assertEquals(W3C_SECOND_OUTPUT, vectors.decodeBytes("second").toHexString())
    }

    private fun jdkPrf(secret: ByteArray, input: String): ByteArray {
        val salt = MessageDigest.getInstance("SHA-256")
            .digest("WebAuthn PRF\u0000$input".encodeToByteArray())
        return Mac.getInstance("HmacSHA256")
            .apply { init(SecretKeySpec(secret, "HmacSHA256")) }
            .doFinal(salt)
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray) =
        NativeCrypto.primitives.hmac(key, data, NativeHashAlgorithm.SHA_256)

    private fun String.prfResults(): JsonObject = Json.parseToJsonElement(this).jsonObject
        .getValue("clientExtensionResults").jsonObject
        .getValue("prf").jsonObject
        .getValue("results").jsonObject

    private companion object {
        const val W3C_SECRET = "437e065e723a98b2f08f39d8baf7c53ecb3c363c5e5104bdaaf5d5ca2e028154"
        const val W3C_FIRST_INPUT = "576562417574686e20505246207465737420766563746f727302"
        const val W3C_FIRST_OUTPUT = "3c33e07d202c3b029cc21f1722767021bf27d595933b3d2b6a1b9d5dddc77fae"
        const val W3C_SECOND_INPUT = "576562417574686e20505246207465737420766563746f727303"
        const val W3C_SECOND_OUTPUT = "a62a8773b19cda90d7ed4ef72a80a804320dbd3997e2f663805ad1fd3293d50b"
    }
}
