package com.artemchep.keyguard.util.networkcost

import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val THREAD_NAME = "Keyguard network cost"

/**
 * Waits on the native library's monitor, which wakes on the operating system's change
 * notifications. A daemon thread blocks in the wait while collected, so the bridge needs
 * no callbacks into the JVM. After a minute without a change the library asks again, in
 * case a notification was missed. A library that can't load reads as
 * [NetworkCost.UNKNOWN], and the flow then completes.
 */
class DesktopNetworkCostMonitor internal constructor(
    private val recheckInterval: Duration,
    private val bridge: NetworkCostBridge,
) : NetworkCostMonitor {
    constructor() : this(
        recheckInterval = 60.seconds,
        bridge = NativeNetworkCost,
    )

    override val cost: Flow<NetworkCost> = callbackFlow {
        val receiver = Receiver(bridge, recheckInterval.inWholeMilliseconds, channel)
        Thread(receiver, THREAD_NAME).apply {
            isDaemon = true
            start()
        }
        awaitClose { receiver.cancel() }
    }
        // The latest cost replaces one the collector has not taken yet.
        .conflate()
        .distinctUntilChanged()
}

/** Opens a handle and sends each cost until it is closed. */
private class Receiver(
    private val bridge: NetworkCostBridge,
    private val timeoutMillis: Long,
    private val channel: SendChannel<NetworkCost>,
) : Runnable {
    private val lock = Any()
    private var handle = 0L
    private var cancelled = false

    override fun run() {
        try {
            val handle = bridge.open()
            if (handle == 0L) {
                // Without the library there is nothing to wait on.
                channel.trySend(NetworkCost.UNKNOWN)
                return
            }
            val cancelled = synchronized(lock) {
                if (!cancelled) this.handle = handle
                cancelled
            }
            if (cancelled) {
                // Cancelled while opening: only this thread knows the handle.
                bridge.close(handle)
                return
            }
            var last = NETWORK_COST_NONE
            while (true) {
                last = bridge.waitChange(handle, last, timeoutMillis)
                if (last < 0) break
                channel.trySend(networkCostOf(last))
            }
        } finally {
            channel.close()
        }
    }

    /** Closes the handle, which wakes the thread. A handle still opening is closed by the thread. */
    fun cancel() {
        val handle = synchronized(lock) {
            cancelled = true
            handle
        }
        if (handle != 0L) bridge.close(handle)
    }
}
