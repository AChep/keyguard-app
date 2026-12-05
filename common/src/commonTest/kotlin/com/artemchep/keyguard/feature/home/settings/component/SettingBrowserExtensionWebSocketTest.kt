package com.artemchep.keyguard.feature.home.settings.component

import com.artemchep.keyguard.common.service.browser.BrowserExtensionService
import com.artemchep.keyguard.common.service.browser.BrowserExtensionState
import com.artemchep.keyguard.common.service.browser.BrowserWebSocketListener
import com.artemchep.keyguard.common.service.browser.UnsupportedBrowserExtension
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.browser_extension_websocket_failed
import com.artemchep.keyguard.res.browser_extension_websocket_listening
import com.artemchep.keyguard.res.browser_extension_websocket_port_in_use
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

class SettingBrowserExtensionWebSocketTest {
    private val on = BrowserExtensionState(
        enabled = true,
        supported = true,
    )

    private val time = TestTimeSource()

    private val until = time.markNow() + 5.minutes

    private fun TestScope.providers(
        state: BrowserExtensionState,
    ): List<SettingComponent> {
        val service = object : BrowserExtensionService by UnsupportedBrowserExtension {
            override val state = MutableStateFlow(state)
        }
        val windowCoroutineScope = object : WindowCoroutineScope, CoroutineScope by backgroundScope {}
        return listOf(
            settingBrowserExtensionWebSocketProvider(
                browserExtensionService = service,
                windowCoroutineScope = windowCoroutineScope,
            ),
            settingBrowserExtensionWebSocketPairingProvider(
                browserExtensionService = service,
            ),
        )
    }

    @Test
    fun `hidden while the integration needs no agent`() = runTest {
        listOf(
            BrowserExtensionState(),
            BrowserExtensionState(enabled = true, supported = false, webSocket = true),
            BrowserExtensionState(enabled = false, supported = true, webSocket = true),
        ).forEach { state ->
            providers(state).forEach { provider ->
                assertNull(provider.first(), "$state")
            }
        }
    }

    @Test
    fun `shown and searchable while the integration is on`() = runTest {
        providers(on).forEach { provider ->
            val item = assertNotNull(provider.first())
            assertEquals(browserExtensionPlatformClasses, item.platformClasses)
            assertEquals("autofill", item.search?.group)
        }
    }

    @Test
    fun `switch shows the listener only while WebSocket is on`() {
        val listener = BrowserWebSocketListener(BrowserWebSocketListener.Status.LISTENING, 27584)
        assertEquals(
            BrowserWebSocketSwitchModel(checked = false, status = null),
            on.copy(webSocketListener = listener).toWebSocketSwitchModel(),
        )
        assertEquals(
            BrowserWebSocketSwitchModel(checked = true, status = null),
            on.copy(webSocket = true).toWebSocketSwitchModel(),
        )
        assertEquals(
            BrowserWebSocketSwitchModel(checked = true, status = listener.toStatus()),
            on.copy(webSocket = true, webSocketListener = listener).toWebSocketSwitchModel(),
        )
    }

    @Test
    fun `status text per listener state`() {
        fun status(status: BrowserWebSocketListener.Status) =
            BrowserWebSocketListener(status, 27585).toStatus()

        assertEquals(
            BrowserWebSocketStatus(Res.string.browser_extension_websocket_listening, 27585, warning = false),
            status(BrowserWebSocketListener.Status.LISTENING),
        )
        assertEquals(
            BrowserWebSocketStatus(Res.string.browser_extension_websocket_port_in_use, 27585, warning = true),
            status(BrowserWebSocketListener.Status.PORT_IN_USE),
        )
        assertEquals(
            BrowserWebSocketStatus(Res.string.browser_extension_websocket_failed, 27585, warning = true),
            status(BrowserWebSocketListener.Status.FAILED),
        )
        assertNull(status(BrowserWebSocketListener.Status.STOPPED))
    }

    @Test
    fun `pairing action states`() {
        // WebSocket off: the action shows, but can't open the window.
        assertEquals(
            BrowserWebSocketPairingModel.Closed(available = false),
            on.toWebSocketPairingModel(),
        )
        assertEquals(
            BrowserWebSocketPairingModel.Closed(available = true),
            on.copy(webSocket = true).toWebSocketPairingModel(),
        )
        assertEquals(
            BrowserWebSocketPairingModel.Open(until),
            on.copy(webSocket = true, webSocketPairingUntil = until).toWebSocketPairingModel(),
        )
        // A window left over from before WebSocket was turned off isn't shown as open.
        assertEquals(
            BrowserWebSocketPairingModel.Closed(available = false),
            on.copy(webSocketPairingUntil = until).toWebSocketPairingModel(),
        )
        // Nor is one that ended before the state cleared it.
        time += 5.minutes
        assertEquals(
            BrowserWebSocketPairingModel.Closed(available = true),
            on.copy(webSocket = true, webSocketPairingUntil = until).toWebSocketPairingModel(),
        )
    }
}
