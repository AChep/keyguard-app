package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.cli.agent.CliAgentMessages
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("TooManyFunctions")
class BrowserExtensionServiceTest {
    @Test
    fun `a stream is refused while the integration is off, or unsupported`() = serviceTest { fixture ->
        fixture.service.setEnabled(false)
        assertEquals("integration_disabled", fixture.open(fixture.openRequest()))
        // The integration off comes first.
        assertEquals("integration_disabled", fixture.open(fixture.openRequest(hostRevision = 2)))

        fixture.service.setEnabled(true)
        fixture.service.configureRuntime(supported = false)
        assertEquals("integration_disabled", fixture.open(fixture.openRequest()))

        // The connector retries every 2 seconds: no retry reaches the request log.
        repeat(3) { fixture.open(fixture.openRequest()) }
        delay(100)
        assertTrue(fixture.recorded().isEmpty())
    }

    @Test
    fun `a connector of another revision must be updated`() = serviceTest { fixture ->
        for (revision in listOf(0, 2)) {
            assertEquals("update_required", fixture.open(fixture.openRequest(hostRevision = revision)))
        }
        // Before the session cap.
        repeat(8) { fixture.open(fixture.openRequest()) }
        assertEquals("update_required", fixture.open(fixture.openRequest(hostRevision = 2)))
    }

    @Test
    fun `an origin the agent should have refused is invalid`() = serviceTest { fixture ->
        assertEquals("invalid_request", fixture.open(fixture.openRequest(origin = "https://example.com/")))
    }

    @Test
    fun `the app serves at most 8 sessions`() = serviceTest { fixture ->
        val streams = List(8) {
            val answer = fixture.service.open(fixture.openRequest())
            assertIs<CliAgentMessages.Response.Kind.BrowserOpen>(answer.response)
            assertNotNull(answer.upgrade)
        }
        assertEquals(8, fixture.service.state.value.sessions.size)
        assertEquals("too_many_sessions", fixture.open(fixture.openRequest()))

        // A stream that is never served frees its slot as it closes.
        streams.first().close()
        assertEquals(7, fixture.service.state.value.sessions.size)
        assertNull(fixture.open(fixture.openRequest()))
    }

    @Test
    fun `the session shows the caller and the verified host`() = serviceTest { fixture ->
        val answer = fixture.service.open(fixture.openRequest(origin = FIREFOX_ORIGIN))
        val session = fixture.service.state.value.sessions.single()
        assertEquals(FIREFOX_ORIGIN, session.origin)
        assertEquals("Google Chrome", session.caller.appName)
        assertEquals(42, session.caller.pid)
        assertTrue(session.verifiedHost)
        assertNull(session.pairingId)
        assertNotNull(answer.upgrade).close()
        assertTrue(fixture.service.state.value.sessions.isEmpty())
    }

    @Test
    fun `a session without a caller shows no browser`() = serviceTest { fixture ->
        val answer = fixture.service.open(fixture.openRequest(caller = null))
        val session = fixture.service.state.value.sessions.single()
        assertEquals(BrowserCaller(), session.caller)
        assertTrue(session.verifiedHost)
        assertNotNull(answer.upgrade).close()
    }

    @Test
    fun `a WebSocket stream is refused while WebSocket is off`() = serviceTest { fixture ->
        assertEquals("integration_disabled", fixture.open(fixture.webSocketRequest()))
        // Native messaging is on.
        assertNull(fixture.open(fixture.openRequest()))

        fixture.service.setWebSocketEnabled(true)
        assertTrue(fixture.webSocket.value)
        assertNull(fixture.open(fixture.webSocketRequest()))

        // The integration off turns WebSocket off as well.
        fixture.service.setEnabled(false)
        assertEquals("integration_disabled", fixture.open(fixture.webSocketRequest()))
    }

    @Test
    fun `the origin of a stream must have the form of its transport`() = serviceTest { fixture ->
        fixture.service.setWebSocketEnabled(true)
        for (origin in listOf(
            CHROME_ORIGIN,
            FIREFOX_ORIGIN,
            "chrome-extension://pbgoonibllaljhcpadklliddccmhdehh/",
            // The agent passes Safari's origin without its host.
            "safari-web-extension://01234567-89AB-4CDE-8F01-23456789ABCD",
        )) {
            assertEquals("invalid_request", fixture.open(fixture.webSocketRequest(origin)), origin)
        }
        for (origin in listOf(CHROME_WS_ORIGIN, FIREFOX_WS_ORIGIN, SAFARI_WS_ORIGIN)) {
            assertEquals("invalid_request", fixture.open(fixture.openRequest(origin)), origin)
        }
        assertTrue(fixture.service.state.value.sessions.isEmpty())
    }

    @Test
    fun `a WebSocket stream has no connector revision, browser or verified host`() = serviceTest { fixture ->
        fixture.service.setWebSocketEnabled(true)
        val answer = fixture.service.open(fixture.webSocketRequest(FIREFOX_WS_ORIGIN))
        val session = fixture.service.state.value.sessions.single()
        assertEquals(FIREFOX_WS_ORIGIN, session.origin)
        assertEquals(BrowserTransport.WEBSOCKET, session.transport)
        assertEquals(BrowserCaller(), session.caller)
        assertFalse(session.verifiedHost)
        assertNotNull(answer.upgrade).close()

        // Native messaging still checks its connector.
        assertEquals("update_required", fixture.open(fixture.openRequest(hostRevision = 0)))
    }

    @Test
    fun `a Safari stream has the origin of every Safari extension`() = serviceTest { fixture ->
        fixture.service.setWebSocketEnabled(true)
        val answer = fixture.service.open(fixture.webSocketRequest(SAFARI_WS_ORIGIN))
        val session = fixture.service.state.value.sessions.single()
        assertEquals("safari-web-extension://", session.origin)
        assertEquals(BrowserTransport.WEBSOCKET, session.transport)
        assertNotNull(answer.upgrade).close()
    }

    @Test
    fun `WebSocket and native messaging count their sessions apart`() = serviceTest { fixture ->
        fixture.service.setWebSocketEnabled(true)
        val webSocket = List(4) { assertNotNull(fixture.service.open(fixture.webSocketRequest()).upgrade) }
        assertEquals("too_many_sessions", fixture.open(fixture.webSocketRequest()))

        // All 8 native messaging sessions remain.
        repeat(8) { assertNull(fixture.open(fixture.openRequest())) }
        assertEquals("too_many_sessions", fixture.open(fixture.openRequest()))
        assertEquals("too_many_sessions", fixture.open(fixture.webSocketRequest()))

        webSocket.first().close()
        assertEquals("too_many_sessions", fixture.open(fixture.openRequest()))
        assertNull(fixture.open(fixture.webSocketRequest()))
    }

    @Test
    fun `turning WebSocket off ends the WebSocket sessions only`() = serviceTest { fixture ->
        fixture.service.setWebSocketEnabled(true)
        val native = fixture.connect()
        native.hello()
        val webSocket = fixture.connect(request = fixture.webSocketRequest())
        webSocket.hello()

        fixture.service.setWebSocketEnabled(false)
        assertFalse(fixture.webSocket.value)
        webSocket.awaitEnd()
        assertEquals("unpaired", native.call("""{"id":2,"type":"unlock"}""").string("error"))
        assertEquals(
            listOf(BrowserTransport.NATIVE_MESSAGING),
            fixture.service.state.value.sessions.map { it.transport },
        )
    }

    @Test
    fun `the agent learns the transports at once when its revision is stale`() = serviceTest { fixture ->
        val off = fixture.transports(previous = "")
        assertFalse(off.websocket)

        fixture.service.setWebSocketEnabled(true)
        val on = fixture.transports(previous = off.revision)
        assertTrue(on.websocket)
        assertTrue(on.revision != off.revision)

        // Off again with the integration.
        fixture.service.setEnabled(false)
        assertEquals(off, fixture.transports(previous = on.revision))
    }

    @Test
    fun `the agent waits for the transports to change`() = serviceTest { fixture ->
        val off = fixture.transports(previous = "")
        coroutineScope {
            // Runs until it suspends, waiting for a change.
            val watch = async(start = CoroutineStart.UNDISPATCHED) { fixture.transports(previous = off.revision) }
            assertTrue(watch.isActive)

            fixture.service.setWebSocketEnabled(true)
            val on = withTimeout(TIMEOUT) { watch.await() }
            assertTrue(on.websocket)
        }
    }

    @Test
    fun `the listener status of the agent shows in the state`() = serviceTest { fixture ->
        assertNull(fixture.service.state.value.webSocketListener)
        fixture.service.listenerStatus(
            CliAgentMessages.BrowserListenerStatusRequest(
                status = CliAgentMessages.BrowserListenerStatus.PORT_IN_USE,
                port = 27584,
            ),
        )
        assertEquals(
            BrowserWebSocketListener(BrowserWebSocketListener.Status.PORT_IN_USE, port = 27584),
            fixture.service.state.value.webSocketListener,
        )
        // An unknown status is no status.
        fixture.service.listenerStatus(CliAgentMessages.BrowserListenerStatusRequest())
        assertNull(fixture.service.state.value.webSocketListener)

        // A stopped or restarting agent reports nothing until its listener changes.
        fixture.service.listenerStatus(
            CliAgentMessages.BrowserListenerStatusRequest(
                status = CliAgentMessages.BrowserListenerStatus.LISTENING,
                port = 27584,
            ),
        )
        fixture.service.onAgentStatus(ready = true)
        assertEquals(BrowserWebSocketListener.Status.LISTENING, fixture.service.state.value.webSocketListener?.status)
        fixture.service.onAgentStatus(ready = false)
        assertNull(fixture.service.state.value.webSocketListener)
    }

    @Test
    fun `the WebSocket pairing window opens only while WebSocket is on`() = serviceTest { fixture ->
        fixture.service.openWebSocketPairingWindow()
        assertNull(fixture.service.state.value.webSocketPairingUntil)

        fixture.openWebSocketPairing()
        assertNotNull(fixture.service.state.value.webSocketPairingUntil)
        fixture.service.closeWebSocketPairingWindow()
        assertNull(fixture.service.state.value.webSocketPairingUntil)

        // Turning WebSocket off closes it.
        fixture.service.openWebSocketPairingWindow()
        assertNotNull(fixture.service.state.value.webSocketPairingUntil)
        fixture.service.setWebSocketEnabled(false)
        withTimeout(TIMEOUT) {
            fixture.service.state.first { it.webSocketPairingUntil == null }
        }
    }

    @Test
    fun `the removed connectors are stored and show in the state`() = serviceTest { fixture ->
        val chrome = setOf(BrowserConnectorBrowser.CHROME, BrowserConnectorBrowser.BRAVE)
        val all = chrome + BrowserConnectorBrowser.FIREFOX
        fixture.service.setConnectorsRemoved(chrome, removed = true)
        fixture.service.setConnectorsRemoved(setOf(BrowserConnectorBrowser.FIREFOX), removed = true)
        assertEquals(all, fixture.removedConnectors.value)
        fixture.awaitRemovedConnectors(all)

        fixture.service.setConnectorsRemoved(chrome, removed = false)
        val firefox = setOf(BrowserConnectorBrowser.FIREFOX)
        assertEquals(firefox, fixture.removedConnectors.value)
        fixture.awaitRemovedConnectors(firefox)
    }

    /** Waits for the state to show [expected]; the store's own update may come a moment later. */
    private suspend fun BrowserFixture.awaitRemovedConnectors(expected: Set<BrowserConnectorBrowser>) {
        withTimeout(TIMEOUT) {
            service.state.first { it.removedConnectors == expected }
        }
    }

    /**
     * The error code of the agent's request, `null` once a stream is open. An
     * open stream keeps its slot; a refused one comes without a stream.
     */
    private suspend fun BrowserFixture.open(request: CliAgentMessages.BrowserOpenRequest): String? {
        val answer = service.open(request)
        return when (val response = answer.response) {
            is CliAgentMessages.Response.Kind.Error -> response.value.code.also { assertNull(answer.upgrade) }
            is CliAgentMessages.Response.Kind.BrowserOpen -> null
            else -> error("Unexpected $response")
        }
    }

    /** The agent's long poll of the transports. */
    private suspend fun BrowserFixture.transports(previous: String): CliAgentMessages.BrowserTransportsResponse =
        assertIs<CliAgentMessages.Response.Kind.BrowserTransports>(service.transports(previous).response).value

    private fun serviceTest(block: suspend (BrowserFixture) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fixture = BrowserFixture(scope)
            // The setting loads on another thread.
            fixture.service.state.first { it.needsAgent }
            block(fixture)
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }
}
