package com.artemchep.keyguard.common.service.attachment.offline

import kotlinx.coroutines.flow.Flow

/**
 * Decides whether the copies the setting that keeps every attachment
 * offline makes may download on the current network. The pins by hand
 * download on any network.
 */
interface OfflineAttachmentNetworkGate {
    /**
     * `true` while the copies of the setting may download: on any network
     * if the setting allows any, else while the network is not metered.
     * While the setting is off it downloads nothing: the gate is closed
     * and watches no network.
     *
     * A network of unknown cost, or no network, keeps the last decision
     * made from a known cost, so losing mobile data does not start fetches
     * that fail. With no known cost yet it counts as unmetered, so a
     * platform that never knows the cost downloads as before. The setting
     * that turns on keeps the gate closed until the first cost is known.
     *
     * The current value first, then each change. Never fails.
     */
    val allowsRuleFetches: Flow<Boolean>
}
