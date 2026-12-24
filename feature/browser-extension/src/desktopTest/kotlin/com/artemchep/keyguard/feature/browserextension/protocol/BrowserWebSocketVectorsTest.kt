package com.artemchep.keyguard.feature.browserextension.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The app against the origins of `browserExtension/protocol/vectors/websocket.json`,
 * which the agent and the extension check too. The app checks only the form
 * of an origin; which extensions a channel allows is the agent's to check.
 */
class BrowserWebSocketVectorsTest {
    private val file = run {
        val text = requireNotNull(javaClass.getResource("/vectors/websocket.json")) {
            "Missing websocket.json"
        }.readText()
        Json.parseToJsonElement(text).jsonObject
    }

    @Test
    fun `the origins of the vectors have the form of WebSocket`() {
        val origins = file.getValue("origins").jsonObject
        val sessionOrigins = file.getValue("session_origins").jsonObject
        for ((name, cases) in origins) {
            for (header in cases.jsonObject.strings("valid")) {
                // The app gets the origin that the agent passes.
                val origin = sessionOrigins[header]?.jsonPrimitive?.content
                if (origin != null) {
                    assertFalse(BrowserOrigin.isValidWebSocket(header), "$name $header")
                }
                val session = origin ?: header
                assertTrue(BrowserOrigin.isValidWebSocket(session), "$name $session")
                assertEquals(BrowserTransport.WEBSOCKET, BrowserOrigin.transportOf(session), session)
                // Never an origin of native messaging.
                assertFalse(BrowserOrigin.isValid(session), session)
            }
            for (origin in cases.jsonObject.strings("invalid")) {
                // Of the form, but not an extension of the channel, or the
                // origin that the agent passes for Safari: only the agent refuses it.
                val allowlistOnly = CHROMIUM_WEBSOCKET_FORM.matches(origin) ||
                    origin == BrowserOrigin.SAFARI_WEBSOCKET
                assertEquals(allowlistOnly, BrowserOrigin.isValidWebSocket(origin), "$name $origin")
                if (!allowlistOnly && !BrowserOrigin.isValid(origin)) {
                    assertNull(BrowserOrigin.transportOf(origin), origin)
                }
            }
        }
    }

    @Test
    fun `the pairing window lasts as the vectors say`() {
        val seconds = file.getValue("pairing_window_seconds").jsonPrimitive.long
        assertEquals(seconds * 1000, BrowserProtocol.WEBSOCKET_PAIRING_WINDOW_MS)
    }

    private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private companion object {
        /** The form of a Chromium origin over WebSocket, apart from the code under test. */
        val CHROMIUM_WEBSOCKET_FORM = Regex("chrome-extension://[a-p]{32}")
    }
}
