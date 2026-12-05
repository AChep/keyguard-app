package com.artemchep.keyguard.util.networkcost

import kotlinx.coroutines.flow.Flow

/** Reports the cost of the device's default network. */
interface NetworkCostMonitor {
    /**
     * The current cost, then each change. The flow is cold and never fails:
     * a failure reads as [NetworkCost.UNKNOWN].
     */
    val cost: Flow<NetworkCost>
}
