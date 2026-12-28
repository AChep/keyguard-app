package com.artemchep.keyguard.util.webauthn

import kotlin.test.Test
import kotlin.test.assertFailsWith

/** WebAuthn Level 3 authentication coverage for exact RP ID scoping. */
class WebAuthnAssertionCredentialTest {
    // Spec coverage: Sections 5.1.4.2 and 6.3.3 bind
    // authenticatorGetAssertion to exactly one request RP ID. Section 6.1
    // defines rpIdHash inside authenticator data; Section 6.3.3 signs
    // authenticatorData || clientDataHash.
    @Test
    fun `assertion credential scope rejects different rp id`() {
        assertFailsWith<WebAuthnNotAllowedException> {
            requireCredentialRpIdMatchesRequest(
                credential = credential(
                    rpId = "example.com",
                ),
                rpId = "login.example.com",
            )
        }
    }

    private fun credential(
        rpId: String,
    ) = WebAuthnCredential(
        credentialId = "credential-id",
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "key-value",
        rpId = rpId,
        rpName = null,
        counter = 0,
        userHandle = "dXNlcg",
        userName = "user-name",
        userDisplayName = "User Name",
        discoverable = true,

    )
}
