package com.artemchep.keyguard.util.networkcost

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_t
import platform.darwin.dispatch_queue_create

/** Follows the default network path through Network.framework. */
class AppleNetworkCostMonitor : NetworkCostMonitor {
    override val cost: Flow<NetworkCost> = callbackFlow {
        // A serial queue: updates arrive in order.
        val queue = dispatch_queue_create("com.artemchep.keyguard.network-cost", null)
        val monitor = nw_path_monitor_create()
        nw_path_monitor_set_queue(monitor, queue)
        // The monitor sends the current path first, then each change.
        nw_path_monitor_set_update_handler(monitor) { path ->
            trySend(pathCost(path))
        }
        nw_path_monitor_start(monitor)
        awaitClose {
            nw_path_monitor_cancel(monitor)
        }
    }
        // Only the latest cost matters.
        .conflate()
        .distinctUntilChanged()
}

private fun pathCost(path: nw_path_t): NetworkCost = networkCost(
    satisfied = nw_path_get_status(path) == nw_path_status_satisfied,
    expensive = nw_path_is_expensive(path),
    constrained = nw_path_is_constrained(path),
)

/**
 * Cellular and personal hotspots are expensive; Low Data Mode makes a path constrained.
 * A path that can't carry traffic says nothing about cost.
 */
internal fun networkCost(
    satisfied: Boolean,
    expensive: Boolean,
    constrained: Boolean,
): NetworkCost = when {
    !satisfied -> NetworkCost.UNKNOWN
    expensive || constrained -> NetworkCost.METERED
    else -> NetworkCost.UNMETERED
}
