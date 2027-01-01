package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.util.webauthn.crypto.PasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyError
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyInspectionResult
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyMaterial
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyPublicKey
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignResult
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignatureAlgorithm
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskey
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyAuthenticatorSelection
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyPubKeyCredParams
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyPublicKeyCredentialDescriptor
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyRelyingParty
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyUser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebAuthnAuthenticatorTest {
    @Test
    fun `registration writes the COSE key of every algorithm and clears the generated one`() {
        val coseKeys = mapOf(
            PasskeySignatureAlgorithm.ES256 to "a5010203262001215820" + "11".repeat(32) + "225820" + "22".repeat(32),
            PasskeySignatureAlgorithm.ES384 to "a501020338222002215830" + "11".repeat(48) + "225830" + "22".repeat(48),
            PasskeySignatureAlgorithm.ES512 to "a501020338232003215842" + "11".repeat(66) + "225842" + "22".repeat(66),
            PasskeySignatureAlgorithm.ML_DSA_44 to "a3010703382f20590520" + "11".repeat(1312),
            PasskeySignatureAlgorithm.ML_DSA_65 to "a30107033830205907a0" + "11".repeat(1952),
            PasskeySignatureAlgorithm.ML_DSA_87 to "a3010703383120590a20" + "11".repeat(2592),
            PasskeySignatureAlgorithm.EDDSA to "a4010103272006215820" + "11".repeat(32),
            PasskeySignatureAlgorithm.RS256 to "a401030339010020590100" + "11".repeat(256) + "2143010001",
        )
        for (algorithm in PasskeySignatureAlgorithm.entries) {
            val fixture = Fixture()
            val request = creationOptions().toRegistrationRequest(caller.rpId).copy(
                pubKeyCredParams = listOf(CreatePasskeyPubKeyCredParams(algorithm.coseValue.toDouble(), "public-key")),
            )
            val result = fixture.authenticator.createCredential(request, true)
            assertEquals(algorithm.coseValue, result.publicKeyAlgorithm)
            val profile = PasskeyKeyProfile.fromStored(result.credential.keyAlgorithm, result.credential.keyCurve)
            assertEquals(algorithm, profile?.signatureAlgorithm)
            val authData = result.authenticatorData
            assertEquals(coseKeys[algorithm], authData.copyOfRange(71, authData.size).toHexString(), algorithm.coseName)
            val key = fixture.crypto.generated
            val public = when (val publicKey = key.publicKey) {
                is PasskeyPublicKey.Ec -> publicKey.x + publicKey.y
                is PasskeyPublicKey.MlDsa -> publicKey.raw
                is PasskeyPublicKey.Ed25519 -> publicKey.raw
                is PasskeyPublicKey.Rsa -> publicKey.modulus + publicKey.exponent
            }
            assertTrue((key.privateKeyPkcs8 + public).all { it == 0.toByte() }, algorithm.coseName)
        }
    }

    @Test
    fun `binary assertion names the account only after user verification`() {
        val request = WebAuthnAssertionHashRequest(
            caller.rpId,
            ByteArray(32),
            "preferred",
            WebAuthnAllowedCredentialDescriptors.fromCredentialIds(emptyList()),
        )
        val stored = credential().copy(userName = "alice", userDisplayName = null)
        val verified = Fixture().authenticator.getAssertion(request, stored, userVerified = true)
        assertEquals("alice", verified.userName)
        assertEquals("", verified.userDisplayName)
        val unverified = Fixture().authenticator.getAssertion(request, stored, userVerified = false)
        assertNull(unverified.userName)
        assertNull(unverified.userDisplayName)
    }

    @Test
    fun `binary assertion rechecks RP and allow list before signing`() {
        val fixture = Fixture()
        val request = WebAuthnAssertionHashRequest(
            caller.rpId, ByteArray(32), "preferred",
            WebAuthnAllowedCredentialDescriptors.fromCredentialIds(emptyList()),
        )
        val rejected = listOf(
            credential().copy(rpId = "other.example"),
            credential().copy(discoverable = false),
        )
        for (credential in rejected) {
            assertFailsWith<WebAuthnNotAllowedException> {
                fixture.authenticator.getAssertion(request, credential, true)
            }
        }
        val explicit = request.copy(
            allowedCredentials = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(
                listOf(PasskeyCredentialId.encode(credentialId)),
            ),
        )
        assertFailsWith<WebAuthnNotAllowedException> {
            fixture.authenticator.getAssertion(explicit, credential().copy(credentialId = "YQ"), true)
        }
        assertEquals(0, fixture.decodeCalls)
        assertEquals(0, fixture.crypto.signCalls)
        fixture.authenticator.getAssertion(explicit, credential().copy(discoverable = false), true)
        assertEquals(1, fixture.crypto.signCalls)
    }

    @Test
    fun `registration preserves response fields and clears generated key buffers`() {
        val fixture = Fixture()
        val result = fixture.authenticator.createCredential(
            data = creationOptions(),
            context = caller,
            userVerified = true,
            transports = listOf("internal", "usb"),
        )
        val credential = result.credential
        assertEquals(credentialId, credential.credentialId)
        assertEquals("AQID", credential.keyValue)
        assertEquals("ECDSA", credential.keyAlgorithm)
        assertEquals("P-256", credential.keyCurve)
        assertEquals("example.com", credential.rpId)
        assertEquals("dXNlcg", credential.userHandle)
        assertEquals(0, credential.counter)
        assertTrue(credential.discoverable)
        assertFalse(credential.toString().contains(credential.keyValue))

        val body = Json.parseToJsonElement(result.responseJson).jsonObject
        assertEquals(body["id"], body["rawId"])
        assertEquals("cross-platform", body.getValue("authenticatorAttachment").jsonPrimitive.content)
        assertEquals("public-key", body.getValue("type").jsonPrimitive.content)
        val response = body.getValue("response").jsonObject
        assertEquals(
            listOf("internal", "usb"),
            response.getValue("transports").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("-7", response.getValue("publicKeyAlgorithm").jsonPrimitive.content)
        assertEquals("BAUG", response.getValue("publicKey").jsonPrimitive.content)
        val clientData = Json.parseToJsonElement(response.decodeBytes("clientDataJSON").decodeToString()).jsonObject
        assertEquals("webauthn.create", clientData.getValue("type").jsonPrimitive.content)
        assertEquals("YQ", clientData.getValue("challenge").jsonPrimitive.content)
        assertEquals(caller.origin, clientData.getValue("origin").jsonPrimitive.content)
        assertEquals(caller.androidPackageName, clientData.getValue("androidPackageName").jsonPrimitive.content)

        val authData = response.decodeBytes("authenticatorData")
        assertEquals(0x5d, authData[32].toInt())
        assertContentEquals(ByteArray(4), authData.copyOfRange(33, 37))
        assertContentEquals(ByteArray(16) { 0x7f }, authData.copyOfRange(37, 53))
        assertContentEquals(PasskeyCredentialId.encode(credentialId), authData.copyOfRange(55, 71))
        assertContentEquals(webAuthnNoneAttestationObject(authData), response.decodeBytes("attestationObject"))
        fixture.crypto.generated.let { key ->
            assertTrue(key.privateKeyPkcs8.all { it == 0.toByte() })
            val publicKey = key.publicKey as PasskeyPublicKey.EcP256
            assertTrue((publicKey.x + publicKey.y + publicKey.spki).all { it == 0.toByte() })
        }
    }

    @Test
    fun `unsupported parameters and excluded credentials fail before key generation`() {
        val fixture = Fixture()
        // PS256 and RS384.
        val unsupported = listOf(-37.0, -258.0).map { CreatePasskeyPubKeyCredParams(it, "public-key") }
        assertFailsWith<WebAuthnNotSupportedException> {
            fixture.create(creationOptions().copy(pubKeyCredParams = unsupported))
        }
        assertFailsWith<WebAuthnInvalidStateException> {
            fixture.authenticator.createCredential(
                data = creationOptions().copy(
                    excludeCredentials = listOf(
                        CreatePasskeyPublicKeyCredentialDescriptor(
                            "public-key",
                            PasskeyBase64.encodeToString(PasskeyCredentialId.encode(credentialId)),
                        ),
                    ),
                ),
                context = caller,
                userVerified = true,
                transports = listOf("internal"),
                credentials = listOf(credential()),
            )
        }
        assertEquals(0, fixture.crypto.generateCalls)

        // Another algorithm of the site is used, even if it comes later.
        val es256 = CreatePasskeyPubKeyCredParams(-7.0, "public-key")
        val created = fixture.create(creationOptions().copy(pubKeyCredParams = unsupported + es256))
        assertEquals("ECDSA", created.credential.keyAlgorithm)
    }

    @Test
    fun `assertion signs authenticator data with supplied client hash and clears owned buffers`() {
        val fixture = Fixture()
        val clientHash = ByteArray(32) { 0x33 }
        val body = Json.parseToJsonElement(fixture.assertion(credential(counter = 7), clientHash)).jsonObject
        val response = body.getValue("response").jsonObject
        val authData = response.decodeBytes("authenticatorData")
        assertEquals(37, authData.size)
        assertEquals(0x1d, authData[32].toInt())
        assertContentEquals(byteArrayOf(0, 0, 0, 7), authData.copyOfRange(33, 37))
        assertContentEquals(authData + clientHash, fixture.crypto.signedDataCopy)
        assertContentEquals(byteArrayOf(1, 2, 3), fixture.crypto.signedKeyCopy)
        assertEquals("MAA", response.getValue("signature").jsonPrimitive.content)
        assertEquals("dXNlcg", response.getValue("userHandle").jsonPrimitive.content)
        assertEquals(0, fixture.clientHashCalls)
        assertContentEquals(ByteArray(32) { 0x33 }, clientHash)
        fixture.assertCleared()
    }

    @Test
    fun `assertion hashes client data when caller supplies no hash`() {
        val fixture = Fixture()
        val body = Json.parseToJsonElement(fixture.assertion()).jsonObject
        val response = body.getValue("response").jsonObject
        assertEquals(1, fixture.clientHashCalls)
        assertContentEquals(response.decodeBytes("clientDataJSON"), fixture.hashedClientData)
        assertContentEquals(ByteArray(32) { 0x44 }, fixture.crypto.signedDataCopy.takeLast(32).toByteArray())
    }

    @Test
    fun `web callers omit android package and unreadable user handles`() {
        // An allow list already identifies the account, so the user handle is optional.
        val allowed = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(
            listOf(PasskeyCredentialId.encode(credentialId)),
        )
        for (userHandle in listOf(null, "", "%%%")) {
            val fixture = Fixture()
            val response = fixture.assertion(
                credential().copy(userHandle = userHandle),
                context = caller.copy(androidPackageName = null),
                allowed = allowed,
            ).webAuthnResponse()
            val clientData = Json.parseToJsonElement(response.decodeBytes("clientDataJSON").decodeToString()).jsonObject
            assertFalse("androidPackageName" in clientData)
            assertFalse("userHandle" in response)
        }
    }

    @Test
    fun `user handles are sent canonically and required without an allow list`() {
        for (stored in listOf("dXNlcg==", "dXNlcg")) {
            val response = Fixture().assertion(credential().copy(userHandle = stored)).webAuthnResponse()
            assertEquals("dXNlcg", response.getValue("userHandle").jsonPrimitive.content)
        }
        // Refused before signing: the relying party could not identify the account.
        for (userHandle in listOf(null, "", "%%%")) {
            val fixture = Fixture()
            assertFailsWith<WebAuthnNotAllowedException> {
                fixture.assertion(credential().copy(userHandle = userHandle))
            }
            assertEquals(0, fixture.crypto.signCalls)
        }
    }

    @Test
    fun `null zero and negative stored counters remain zero`() {
        for (counter in listOf(null, 0, -1)) {
            val response = Fixture().assertion(credential(counter)).webAuthnResponse()
            val authData = response.decodeBytes("authenticatorData")
            assertContentEquals(ByteArray(4), authData.copyOfRange(33, 37))
        }
    }

    @Test
    fun `key size and profile are checked before storage decoding`() {
        val unsupported = listOf(
            credential().copy(keyValue = "x".repeat(PasskeyBase64.MAX_ENCODED_KEY_CHARS + 1)),
            credential().copy(keyCurve = "secp256k1"),
        )
        for (credential in unsupported) {
            val fixture = Fixture()
            assertFailsWith<WebAuthnEncodingException> { fixture.assertion(credential) }
            assertEquals(0, fixture.decodeCalls)
            assertEquals(0, fixture.crypto.signCalls)
        }
    }

    @Test
    fun `storage decoder failure is an encoding error`() {
        val fixture = Fixture(decodeFails = true)
        assertFailsWith<WebAuthnEncodingException> { fixture.assertion() }
        assertEquals(0, fixture.crypto.signCalls)
    }

    @Test
    fun `crypto errors and exceptions clear decoded keys and signing payload`() {
        for (throws in listOf(false, true)) {
            val fixture = Fixture()
            fixture.crypto.failSigning = true
            fixture.crypto.throwSigning = throws
            assertFailsWith<IllegalStateException> { fixture.assertion() }
            fixture.assertCleared()
        }
    }

    @Test
    fun `Bitwarden exchange passkeys answer with the original credential ID`() {
        val wireId = "6NiHiekW4ZY8vYHa-ucbvA"
        val stored = credential().copy(credentialId = "b64.$wireId")
        val explicit = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(
            listOf(PasskeyBase64.decode(wireId)),
        )
        for (allowed in listOf(WebAuthnAllowedCredentialDescriptors.NONE, explicit)) {
            assertTrue(stored.canAnswer(caller.rpId, allowed))
            val assertion = Fixture().assertion(stored, allowed = allowed)
            val body = Json.parseToJsonElement(assertion).jsonObject
            assertEquals(wireId, body.getValue("id").jsonPrimitive.content)
            assertEquals(wireId, body.getValue("rawId").jsonPrimitive.content)
        }
    }

    @Test
    fun `canAnswer agrees with every check before the key is read`() {
        val explicit = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(
            listOf(PasskeyCredentialId.encode(credentialId)),
        )
        val credentials = listOf(
            credential(),
            credential().copy(credentialId = credentialId.uppercase()),
            credential().copy(rpId = "other.example"),
            credential().copy(discoverable = false),
            credential().copy(userHandle = null),
            credential().copy(keyCurve = "P-384"),
            credential().copy(keyCurve = "P-521"),
            credential().copy(keyCurve = "secp256k1"),
            credential().copy(keyAlgorithm = "ML-DSA-44", keyCurve = ""),
            credential().copy(keyAlgorithm = "ML-DSA-65", keyCurve = ""),
            credential().copy(keyAlgorithm = "ML-DSA-87", keyCurve = ""),
            credential().copy(keyAlgorithm = "ML-DSA-44", keyCurve = "P-256"),
            credential().copy(keyAlgorithm = "EdDSA", keyCurve = "Ed25519"),
            credential().copy(keyAlgorithm = "EdDSA", keyCurve = ""),
            credential().copy(keyAlgorithm = "RSASSA-PKCS1-v1_5", keyCurve = ""),
            credential().copy(keyAlgorithm = "RSA", keyCurve = ""),
            credential().copy(keyValue = ""),
            credential().copy(keyValue = "x".repeat(PasskeyBase64.MAX_ENCODED_KEY_CHARS + 1)),
            credential().copy(credentialId = "%%%"),
            credential().copy(credentialId = ""),
        )
        for (allowed in listOf(WebAuthnAllowedCredentialDescriptors.NONE, explicit)) {
            for (credential in credentials) {
                val fixture = Fixture()
                val signed = runCatching { fixture.assertion(credential, allowed = allowed) }
                    .onFailure { assertTrue(it is WebAuthnNotAllowedException || it is WebAuthnEncodingException) }
                    .isSuccess
                assertEquals(signed, credential.canAnswer(caller.rpId, allowed), "$credential, $allowed")
                if (!signed) assertEquals(0, fixture.decodeCalls)
                if (signed) {
                    val profile = PasskeyKeyProfile.fromStored(credential.keyAlgorithm, credential.keyCurve)
                    assertEquals(profile?.signatureAlgorithm, fixture.crypto.signedAlgorithm)
                }
            }
        }
    }

    private class Fixture(decodeFails: Boolean = false) {
        val crypto = RecordingCrypto()
        var decodeCalls = 0
        var clientHashCalls = 0
        var hashedClientData = byteArrayOf()
        val authenticator = WebAuthnAuthenticator(
            json = Json,
            authenticatorDataFactory = WebAuthnAuthenticatorDataFactory(
                ByteArray(16) { 0x7f },
                hashSha256 = { ByteArray(32) },
            ),
            decodeStoredPrivateKey = {
                decodeCalls++
                if (decodeFails) null else byteArrayOf(1, 2, 3)
            },
            passkeyCrypto = crypto,
            generateCredentialId = { credentialId },
            hashSha256 = {
                clientHashCalls++
                hashedClientData = it.copyOf()
                ByteArray(32) { 0x44 }
            },
            randomBytes = { length -> ByteArray(length) { 0x5a } },
        )

        fun create(options: CreatePasskey) =
            authenticator.createCredential(options, caller, true, listOf("internal"))

        fun assertion(
            credential: WebAuthnCredential = credential(),
            clientHash: ByteArray? = null,
            context: WebAuthnCallerContext = caller,
            allowed: WebAuthnAllowedCredentialDescriptors = WebAuthnAllowedCredentialDescriptors(false, emptyList()),
        ) = authenticator.getAssertion(
            WebAuthnAssertionRequest(
                byteArrayOf(0x61),
                "preferred",
                allowed,
            ),
            context,
            credential,
            userVerified = true,
            clientDataHash = clientHash,
        )

        fun assertCleared() {
            assertTrue(crypto.signedKey.all { it == 0.toByte() })
            assertTrue(crypto.signedData.all { it == 0.toByte() })
            assertTrue(crypto.signature.all { it == 0.toByte() })
        }
    }

    private class RecordingCrypto : PasskeyCrypto {
        override val supportedAlgorithms = PasskeySignatureAlgorithm.entries.toSet()
        var generateCalls = 0
        var signCalls = 0
        var signedAlgorithm: PasskeySignatureAlgorithm? = null
        var failSigning = false
        var throwSigning = false
        lateinit var generated: PasskeyKeyMaterial
        var signedKey = byteArrayOf()
        var signedData = byteArrayOf()
        var signedKeyCopy = byteArrayOf()
        var signedDataCopy = byteArrayOf()
        var signature = byteArrayOf()

        override fun generate(algorithm: PasskeySignatureAlgorithm): PasskeyKeyMaterial {
            generateCalls++
            val spki = byteArrayOf(4, 5, 6)
            val key = when (algorithm) {
                PasskeySignatureAlgorithm.ES256 ->
                    PasskeyPublicKey.EcP256(ByteArray(32) { 0x11 }, ByteArray(32) { 0x22 }, spki)
                PasskeySignatureAlgorithm.ES384 ->
                    PasskeyPublicKey.EcP384(ByteArray(48) { 0x11 }, ByteArray(48) { 0x22 }, spki)
                PasskeySignatureAlgorithm.ES512 ->
                    PasskeyPublicKey.EcP521(ByteArray(66) { 0x11 }, ByteArray(66) { 0x22 }, spki)
                PasskeySignatureAlgorithm.ML_DSA_44 ->
                    PasskeyPublicKey.MlDsa(PasskeyKeyProfile.ML_DSA_44, ByteArray(1312) { 0x11 }, spki)
                PasskeySignatureAlgorithm.ML_DSA_65 ->
                    PasskeyPublicKey.MlDsa(PasskeyKeyProfile.ML_DSA_65, ByteArray(1952) { 0x11 }, spki)
                PasskeySignatureAlgorithm.ML_DSA_87 ->
                    PasskeyPublicKey.MlDsa(PasskeyKeyProfile.ML_DSA_87, ByteArray(2592) { 0x11 }, spki)
                PasskeySignatureAlgorithm.EDDSA ->
                    PasskeyPublicKey.Ed25519(ByteArray(32) { 0x11 }, spki)
                PasskeySignatureAlgorithm.RS256 ->
                    PasskeyPublicKey.Rsa(ByteArray(256) { 0x11 }, byteArrayOf(1, 0, 1), spki)
            }
            return PasskeyKeyMaterial(byteArrayOf(1, 2, 3), key).also { generated = it }
        }

        override fun inspect(privateKeyPkcs8: ByteArray): PasskeyKeyInspectionResult = error("Unused")

        override fun sign(
            algorithm: PasskeySignatureAlgorithm,
            privateKeyPkcs8: ByteArray,
            data: ByteArray,
        ): PasskeySignResult {
            signCalls++
            signedAlgorithm = algorithm
            signedKey = privateKeyPkcs8
            signedData = data
            signedKeyCopy = privateKeyPkcs8.copyOf()
            signedDataCopy = data.copyOf()
            if (throwSigning) error("Signing failed")
            if (failSigning) return PasskeySignResult.Error(PasskeyKeyError.MALFORMED)
            signature = byteArrayOf(0x30, 0)
            return PasskeySignResult.Success(signature)
        }
    }

    private companion object {
        const val credentialId = "123e4567-e89b-12d3-a456-426614174000"
        val caller = WebAuthnCallerContext("https://example.com", "example.com", "com.example.app")

        fun creationOptions() = CreatePasskey(
            challenge = "YQ",
            pubKeyCredParams = listOf(CreatePasskeyPubKeyCredParams(-7.0, "public-key")),
            rp = CreatePasskeyRelyingParty("example.com", "Example"),
            user = CreatePasskeyUser("dXNlcg", "alice", "Alice"),
            authenticatorSelection = CreatePasskeyAuthenticatorSelection(residentKey = "preferred"),
        )

        fun credential(counter: Int? = 0) = WebAuthnCredential(
            credentialId, "public-key", "ECDSA", "P-256", "AQID", "example.com", true,
            counter = counter,
            userHandle = "dXNlcg",
        )
    }
}
