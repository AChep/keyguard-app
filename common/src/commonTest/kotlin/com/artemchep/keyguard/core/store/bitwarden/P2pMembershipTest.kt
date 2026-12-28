package com.artemchep.keyguard.core.store.bitwarden

import kotlin.test.Test
import kotlin.test.assertFalse

class P2pMembershipTest {
    @Test
    fun `a membership hides its secrets from its text`() {
        val authority = P2pAuthority(
            publicKeyBase64 = "authority-public",
            saltBase64 = "authority-salt",
            kdfVersion = 1,
            sealedSeed = "sealed-seed",
        )
        val membership = P2pMembership(
            groupId = "group",
            groupKeyBase64 = "group-key",
            founderId = "device",
            device = P2pDevice(
                deviceId = "device",
                label = "Phone",
                platform = "android",
                noisePublicKeyBase64 = "noise-public",
                noisePrivateKeyBase64 = "noise-private",
                kemPublicKeyBase64 = "kem-public",
                kemPrivateKeyBase64 = "kem-private",
                signPublicKeyBase64 = "sign-public",
                signPrivateKeyBase64 = "sign-private",
                authority = authority,
            ),
            network = P2pNetwork(
                relayUrl = "wss://relay.example.com",
                accessToken = "token",
            ),
        )
        // The text of a device leaves its authority out, so check that one by itself.
        val text = "$membership $authority"
        listOf(
            "group-key",
            "noise-private",
            "kem-private",
            "sign-private",
            "sealed-seed",
            "token",
        ).forEach { secret ->
            assertFalse(secret in text, "The text shows $secret: $text")
        }
    }
}
