package com.artemchep.keyguard.provider.keyguard.transport

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * TEST ONLY: whether a WebSocket of the connector drains now, one that no room or hold keeps any
 * more and that writes what was queued on it before it closes: its wait for them does not return
 * at once.
 */
internal suspend fun KeyguardRelayConnector.isDraining(): Boolean = coroutineScope {
    val probe = async(start = CoroutineStart.UNDISPATCHED) { awaitDrained() }
    val draining = probe.isActive
    probe.cancel()
    draining
}
