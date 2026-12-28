package com.artemchep.keyguard.provider.keyguard

import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelayEligibilityTest {
    @Test
    fun `only a purchase enables the hosted relay`() {
        val hosted = listOf(
            null,
            "",
            "  ",
            KeyguardRelayDefaults.RELAY_URL,
            "https://relay.keyguard.dev/v1/ws/",
            "wss://RELAY.KEYGUARD.DEV./",
            " wss://relay.keyguard.dev:443 ",
            "wss://relay.keyguard.dev:8443/another/path",
            "ws://relay.keyguard.dev",
            "wss://relay。keyguard.dev",
            "wss://ｒelay.keyguard.dev",
            "wss://relay%2Ekeyguard.dev",
            "wss://relay%E3%80%82keyguard.dev",
            "wss://relay%EF%BC%8Ekeyguard.dev",
            "wss://%EF%BD%92elay.keyguard.dev",
            "wss://relay.keyguard.dev%E3%80%82",
        )
        Premium.entries.forEach { premium ->
            hosted.forEach { relay ->
                assertEquals(
                    premium == Premium.PURCHASED,
                    canPairThroughRelay(premium, relay),
                    "$premium, $relay",
                )
            }
        }
    }

    @Test
    fun `every status can use a self-hosted relay`() {
        val custom = listOf(
            "wss://relay.example.com",
            "wss://münchen.example.com",
            "wss://m%C3%BCnchen.example.com",
            " https://Relay.Example.com:8443/custom/v1/ws/ ",
            "ws://127.0.0.1:7400",
            "http://localhost:7400",
            "wss://[::1]:7400",
        )
        Premium.entries.forEach { premium ->
            custom.forEach { relay ->
                assertTrue(canPairThroughRelay(premium, relay), "$premium, $relay")
            }
        }
    }

    @Test
    fun `invalid relay URLs do not grant eligibility`() {
        val invalid = listOf(
            "relay.example.com",
            "ftp://relay.example.com",
            "wss://",
            "wss:///missing-host",
            "wss://:443",
            "wss://relay example.com",
            "wss://relay.example.com:not-a-port",
            "wss://relay.keyguard.dev%20",
            "wss://relay.keyguard.dev%00",
            "wss://relay.keyguard.dev%2f",
            "wss://relay.keyguard.dev%3A443",
            "wss://relay%252Ekeyguard.dev",
        )
        invalid.forEach { relay -> assertNull(relayHostOrNull(relay), relay) }
        listOf(Premium.NONE, Premium.INCLUDED).forEach { premium ->
            invalid.forEach { relay ->
                assertFalse(canPairThroughRelay(premium, relay), "$premium, $relay")
            }
        }
    }
}
