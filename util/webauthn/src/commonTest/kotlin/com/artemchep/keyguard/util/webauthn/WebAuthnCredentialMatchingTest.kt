package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.util.webauthn.entity.CreatePasskey
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyPublicKeyCredentialDescriptor
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyRelyingParty
import com.artemchep.keyguard.util.webauthn.entity.CreatePasskeyUser
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WebAuthnCredentialMatchingTest {
    private val credential = WebAuthnCredential(
        credentialId = "123e4567-e89b-12d3-a456-426614174000",
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "AQID",
        rpId = "example.com",
        discoverable = true,
        userHandle = "dXNlcg",
    )
    private val encodedId = PasskeyBase64.encodeToString(PasskeyCredentialId.encode(credential.credentialId))

    @Test
    fun `provider byte IDs match equivalent vault ID encodings`() {
        val allowed = WebAuthnAllowedCredentialDescriptors.fromCredentialIds(
            listOf(PasskeyCredentialId.encode(credential.credentialId)),
        )
        for (id in listOf(credential.credentialId.uppercase(), encodedId, "b64.$encodedId")) {
            val stored = credential.copy(credentialId = id, discoverable = false)
            assertTrue(allowed.allows(stored))
            assertSame(
                stored,
                findExcludedPasskeyCredentialOrNull(setOf(credential.credentialId), credential.rpId, listOf(stored)),
            )
        }
        assertFalse(allowed.allows(credential.copy(credentialId = "%%%")))
    }

    @Test
    fun `missing and empty allow lists require discoverability`() {
        for (request in listOf("{}", """{"allowCredentials":[]}""")) {
            val allowed = parseWebAuthnAllowedCredentialDescriptors(request, Json)
            assertFalse(allowed.isAllowCredentialsSupplied)
            assertTrue(allowed.allows(credential))
            assertFalse(allowed.allows(credential.copy(discoverable = false)))
            // Without an allow list, the relying party identifies the account by its user handle.
            assertTrue(allowed.allows(credential.copy(userHandle = "dXNlcg==")))
            for (userHandle in listOf(null, "", "%%%")) {
                assertFalse(allowed.allows(credential.copy(userHandle = userHandle)), "user handle $userHandle")
            }
        }
    }

    @Test
    fun `user handles are read in any Base64 form within the WebAuthn limit`() {
        for (stored in listOf("dXNlcg", "dXNlcg==")) {
            assertContentEquals("user".encodeToByteArray(), PasskeyBase64.decodeUserHandleOrNull(stored))
        }
        for (stored in listOf("-_8Q", "+/8Q")) {
            assertContentEquals(byteArrayOf(-5, -1, 16), PasskeyBase64.decodeUserHandleOrNull(stored))
        }
        assertEquals(64, PasskeyBase64.decodeUserHandleOrNull("A".repeat(86))?.size)
        // Empty, unreadable, 66 bytes, and longer than any 64-byte encoding.
        for (stored in listOf("", "%%%", "A".repeat(88), "A".repeat(89))) {
            assertNull(PasskeyBase64.decodeUserHandleOrNull(stored), "user handle $stored")
        }
    }

    @Test
    fun `allow list matches id and type and may select non discoverable credentials`() {
        val allowed = parseWebAuthnAllowedCredentialDescriptors(
            """{"allowCredentials":[{"type":"unknown","id":"YQ"},{"type":"public-key","id":"$encodedId"}]}""",
            Json,
        )
        assertTrue(allowed.isAllowCredentialsSupplied)
        assertEquals(1, allowed.descriptors.size)
        assertTrue(allowed.allows(credential.copy(discoverable = false)))
        // The relying party already knows the account, so the user handle is optional.
        assertTrue(allowed.allows(credential.copy(userHandle = null)))
        assertFalse(allowed.allows(credential.copy(keyType = "password")))
        assertFalse(allowed.allows(credential.copy(credentialId = "YQ")))
    }

    @Test
    fun `unknown descriptor types never enable discoverable fallback`() {
        assertFailsWith<WebAuthnNotAllowedException> {
            parseWebAuthnAllowedCredentialDescriptors(
                """{"allowCredentials":[{"type":"unknown","id":"$encodedId"}]}""",
                Json,
            )
        }
    }

    @Test
    fun `all descriptor ids are decoded before matching or ignoring unknown types`() {
        for (type in listOf("public-key", "unknown")) {
            assertFailsWith<WebAuthnEncodingException> {
                parseWebAuthnAllowedCredentialDescriptors(
                    """{"allowCredentials":[{"type":"public-key","id":"$encodedId"},{"type":"$type","id":"%%%"}]}""",
                    Json,
                )
            }
            assertFailsWith<WebAuthnEncodingException> {
                findExcludedPasskeyCredentialOrNull(
                    options(
                        listOf(
                            CreatePasskeyPublicKeyCredentialDescriptor("public-key", encodedId),
                            CreatePasskeyPublicKeyCredentialDescriptor(type, "%%%"),
                        ),
                    ),
                    credential.rpId,
                    listOf(credential),
                )
            }
        }
    }

    @Test
    fun `exclusion matches type id and exact relying party`() {
        val options = options(listOf(CreatePasskeyPublicKeyCredentialDescriptor("public-key", encodedId)))
        assertSame(credential, findExcludedPasskeyCredentialOrNull(options, credential.rpId, listOf(credential)))
        assertNull(findExcludedPasskeyCredentialOrNull(options, "other.example", listOf(credential)))
        assertNull(findExcludedPasskeyCredentialOrNull(options, "login.${credential.rpId}", listOf(credential)))
        assertNull(
            findExcludedPasskeyCredentialOrNull(options, credential.rpId, listOf(credential.copy(keyType = "unknown"))),
        )
        assertNull(
            findExcludedPasskeyCredentialOrNull(options, credential.rpId, listOf(credential.copy(credentialId = "YQ"))),
        )
    }

    @Test
    fun `credential ids round trip UUID and arbitrary byte identifiers`() {
        for (id in listOf(credential.credentialId, "YQ")) {
            assertEquals(id, PasskeyCredentialId.decode(PasskeyCredentialId.encode(id)))
        }
        // Neither a UUID nor Base64url, or no bytes at all.
        for (id in listOf("%%%", "", "b64.", "b64.%%%", "b64.b64.YQ")) {
            assertNull(PasskeyCredentialId.encodeOrNull(id), "credential id $id")
        }
    }

    @Test
    fun `Bitwarden prefix identifies Base64url even when the payload looks like a UUID`() {
        // 24 zero bytes encode to 32 As, also a valid compact UUID.
        val payload = "A".repeat(32)
        assertContentEquals(ByteArray(24), PasskeyCredentialId.encode("b64.$payload"))
    }

    @Test
    fun `an index lists only credentials that answer any request for their relying party`() {
        assertTrue(credential.isIndexable())
        val excluded = listOf(
            credential.copy(rpId = " "),
            credential.copy(discoverable = false),
            credential.copy(userHandle = null),
            credential.copy(keyValue = " "),
            credential.copy(credentialId = "%%%"),
        )
        for (stored in excluded) {
            assertFalse(stored.isIndexable(), "$stored")
        }
    }

    private fun options(descriptors: List<CreatePasskeyPublicKeyCredentialDescriptor>) = CreatePasskey(
        challenge = "YQ",
        excludeCredentials = descriptors,
        pubKeyCredParams = emptyList(),
        rp = CreatePasskeyRelyingParty(credential.rpId, "Example"),
        user = CreatePasskeyUser("Yg", "alice", "Alice"),
    )
}
