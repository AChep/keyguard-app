package com.artemchep.keyguard.feature.browserextension.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowserProtocolTest {
    @Test
    fun `the prologue binds the origin`() {
        val prologue = BrowserProtocol.prologue("chrome-extension://abcdefghijklmnopabcdefghijklmnop/")
        assertContentEquals(
            "keyguard-browser/v1\nchrome-extension://abcdefghijklmnopabcdefghijklmnop/".encodeToByteArray(),
            prologue,
        )
        // 20 bytes, ending in a line feed, then the origin.
        assertEquals(0x0a, prologue[19].toInt())
    }

    @Test
    fun `a session takes the lower of both sides' highest versions if the app speaks it`() {
        assertEquals(null, BrowserProtocol.negotiate(1))
        assertEquals(2, BrowserProtocol.negotiate(2))
        assertEquals(2, BrowserProtocol.negotiate(3))
        // The extension's highest, the app's versions, the version of the session.
        for ((extensionMax, versions, expected) in listOf(
            Triple(1, 1..1, 1),
            // A future extension against this app.
            Triple(5, 1..1, 1),
            Triple(0, 1..1, null),
            Triple(1, 1..2, 1),
            // An extension older than the oldest version of the app.
            Triple(1, 2..3, null),
            Triple(3, 1..2, 2),
        )) {
            assertEquals(expected, BrowserProtocol.negotiate(extensionMax, versions), "$extensionMax vs $versions")
        }
    }

    @Test
    fun `chromium origins and firefox ids are valid`() {
        for (origin in listOf(
            "chrome-extension://abcdefghijklmnopabcdefghijklmnop/",
            "keyguard@artemchep.com",
            "{8a3b1c2d-4e5f-6a7b-8c9d-0e1f2a3b4c5d}",
            "a".repeat(255),
        )) {
            assertTrue(BrowserOrigin.isValid(origin), origin)
        }
    }

    @Test
    fun `other origins are invalid`() {
        for (origin in listOf(
            "",
            "chrome-extension://abcdefghijklmnopabcdefghijklmno/",
            "chrome-extension://abcdefghijklmnopabcdefghijklmnopa/",
            "chrome-extension://abcdefghijklmnopabcdefghijklmnoq/",
            "chrome-extension://ABCDEFGHIJKLMNOPABCDEFGHIJKLMNOP/",
            "chrome-extension://abcdefghijklmnopabcdefghijklmnop",
            "a".repeat(256),
            "with space",
            "with/slash",
            "ключ",
            "tab\t",
        )) {
            assertFalse(BrowserOrigin.isValid(origin), origin)
        }
    }

    @Test
    fun `the form of an origin tells its transport`() {
        assertEquals(
            BrowserTransport.NATIVE_MESSAGING,
            BrowserOrigin.transportOf("chrome-extension://abcdefghijklmnopabcdefghijklmnop/"),
        )
        assertEquals(BrowserTransport.NATIVE_MESSAGING, BrowserOrigin.transportOf("browser@keyguard.dev"))
        // Any extension of the form: the agent checks which may connect.
        assertEquals(
            BrowserTransport.WEBSOCKET,
            BrowserOrigin.transportOf("chrome-extension://abcdefghijklmnopabcdefghijklmnop"),
        )
        assertEquals(BrowserTransport.WEBSOCKET, BrowserOrigin.transportOf("moz-extension://a"))
        assertNull(BrowserOrigin.transportOf("moz-extension://a/"))
        assertNull(BrowserOrigin.transportOf("chrome-extension://abcdefghijklmnopabcdefghijklmnoq"))
        // Safari's origin reaches the app without its host, as the agent passes it.
        assertEquals(BrowserTransport.WEBSOCKET, BrowserOrigin.transportOf("safari-web-extension://"))
        assertNull(BrowserOrigin.transportOf("safari-web-extension://01234567-89AB-4CDE-8F01-23456789ABCD"))
        assertNull(BrowserOrigin.transportOf("safari-web-extension:/"))
        assertNull(BrowserOrigin.transportOf("SAFARI-WEB-EXTENSION://"))
    }

    @Test
    fun `only the WebSocket origins of Firefox and Safari name no extension`() {
        assertTrue(BrowserOrigin.namesNoExtension("moz-extension://0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"))
        assertTrue(BrowserOrigin.namesNoExtension("safari-web-extension://"))
        assertFalse(BrowserOrigin.namesNoExtension("safari-web-extension://01234567-89AB-4CDE-8F01-23456789ABCD"))
        assertFalse(BrowserOrigin.namesNoExtension("chrome-extension://abcdefghijklmnopabcdefghijklmnop"))
        assertFalse(BrowserOrigin.namesNoExtension("browser@keyguard.dev"))
        // Never an origin of native messaging.
        assertFalse(BrowserOrigin.isValid(BrowserOrigin.SAFARI_WEBSOCKET))
    }

    @Test
    fun `the gates of README section 4`() {
        // paired, authorized, unlocked; a session is authorized only once paired.
        val sessions = listOf(
            Triple(false, false, false),
            Triple(false, false, true),
            Triple(true, false, false),
            Triple(true, false, true),
            Triple(true, true, false),
            Triple(true, true, true),
        )
        val invalid = BrowserError.INVALID_REQUEST
        val unpaired = BrowserError.UNPAIRED
        val unauthorized = BrowserError.UNAUTHORIZED
        val locked = BrowserError.VAULT_LOCKED
        val expected = mapOf(
            BrowserGate.NONE to listOf(null, null, null, null, null, null),
            BrowserGate.UNPAIRED to listOf(null, null, invalid, invalid, invalid, invalid),
            BrowserGate.PAIRED to listOf(unpaired, unpaired, null, null, null, null),
            BrowserGate.AUTHORIZED to listOf(unpaired, unpaired, unauthorized, unauthorized, null, null),
            BrowserGate.UNLOCKED to listOf(unpaired, unpaired, unauthorized, unauthorized, locked, null),
            BrowserGate.APPROVAL to listOf(unpaired, unpaired, unauthorized, unauthorized, locked, null),
        )
        assertEquals(BrowserGate.entries.toSet(), expected.keys)
        for ((gate, errors) in expected) {
            val actual = sessions.map { (paired, authorized, unlocked) -> gate.check(paired, authorized, unlocked) }
            assertEquals(errors, actual, gate.name)
        }
    }

    @Test
    fun `the static key alone reaches no request of the vault`() {
        val static = BrowserRequestType.entries.filter { type ->
            type.gate.check(paired = true, authorized = false, unlocked = true) == null
        }
        assertEquals(
            listOf(
                BrowserRequestType.HELLO,
                BrowserRequestType.CANCEL,
                BrowserRequestType.AUTHORIZE_COMMIT,
                BrowserRequestType.AUTHORIZE_REVEAL,
                BrowserRequestType.AUTHORIZE,
            ),
            static,
        )
    }

    @Test
    fun `requests are looked up by their wire names`() {
        assertEquals(BrowserRequestType.PAIR_COMMIT, BrowserRequestType.of("pair_commit"))
        assertEquals(BrowserCapability.PASSKEYS, BrowserRequestType.of("passkey_get")?.capability)
        // A passkey request on a locked vault shows the unlock prompt first.
        assertEquals(BrowserGate.AUTHORIZED, BrowserRequestType.of("passkey_create")?.gate)
        assertNull(BrowserRequestType.of("delete_everything"))
    }
}
