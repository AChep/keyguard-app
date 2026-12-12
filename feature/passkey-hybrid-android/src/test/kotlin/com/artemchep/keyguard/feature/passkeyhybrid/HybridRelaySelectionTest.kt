package com.artemchep.keyguard.feature.passkeyhybrid

import com.artemchep.keyguard.common.model.PasskeyRelayServer
import com.artemchep.keyguard.util.fidohybrid.HybridRelay
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HybridRelaySelectionTest {
    @Test
    fun selectionMapsToTheDisplayedProvider() {
        val google = HybridRelaySelection(PasskeyRelayServer.Google) { error("Unexpected write") }
        val apple = HybridRelaySelection(PasskeyRelayServer.Apple) { error("Unexpected write") }
        val custom = HybridRelaySelection(PasskeyRelayServer.Custom(511)) { error("Unexpected write") }
        custom.onSelect(PasskeyRelayServer.Custom(511))
        assertEquals(511, custom.relay?.domainId)
        assertEquals("cable.3nfla3itbwmsb.com", custom.relay?.host)
        google.onSelect(PasskeyRelayServer.Google)
        assertEquals(HybridRelay.GOOGLE, google.relay)
        assertEquals(HybridRelay.APPLE, apple.relay)
    }

    @Test
    fun keyguardUsesTheRegisteredTunnelDomain() {
        val selection = HybridRelaySelection(PasskeyRelayServer.KEYGUARD) { error("Unexpected write") }
        selection.onSelect(PasskeyRelayServer.Custom(273))
        assertEquals(273, selection.relay?.domainId)
        assertEquals("cable.jnwz4h3bvoead.com", selection.relay?.host)
    }

    @Test
    fun scanCannotUsePreviousRelayWhileSaving() {
        val write = Job()
        val selection = HybridRelaySelection(PasskeyRelayServer.Google) {
            assertEquals(PasskeyRelayServer.Apple, it)
            write
        }
        selection.onSelect(PasskeyRelayServer.Apple)
        assertNull(selection.relay)
        write.cancel()
        assertEquals(HybridRelay.GOOGLE, selection.relay)
    }
}
