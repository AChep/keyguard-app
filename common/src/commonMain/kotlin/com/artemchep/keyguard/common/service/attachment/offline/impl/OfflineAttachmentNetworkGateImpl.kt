package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentNetworkGate
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineNetwork
import com.artemchep.keyguard.util.networkcost.NetworkCost
import com.artemchep.keyguard.util.networkcost.NetworkCostMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.shareIn

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineAttachmentNetworkGateImpl(
    /** The vault session's scope, which shares the gate between its users. */
    scope: CoroutineScope,
    getAttachmentsOfflineAll: GetAttachmentsOfflineAll,
    getAttachmentsOfflineNetwork: GetAttachmentsOfflineNetwork,
    networkCostMonitor: NetworkCostMonitor,
) : OfflineAttachmentNetworkGate {
    companion object {
        /** Keeps the watch between the one-off reads of the fetches and the reconciler. */
        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }

    /**
     * One watch of the network for the fetcher, the reconciler and every
     * status, so Android registers one network callback, not one per row.
     * It watches only while the setting is on and allows unmetered
     * networks only.
     */
    override val allowsRuleFetches: Flow<Boolean> = combine(
        getAttachmentsOfflineAll(),
        getAttachmentsOfflineNetwork(),
        ::Pair,
    )
        .distinctUntilChanged()
        .flatMapLatest { (offlineAll, network) ->
            if (!offlineAll) {
                // A setting that is off downloads nothing. A closed gate
                // also keeps a fetch from starting while the setting
                // turns off, or before the first cost once it turns on.
                return@flatMapLatest flowOf(false)
            }
            when (network) {
                // Watches no network: it does not matter.
                AttachmentsOfflineNetwork.ANY -> flowOf(true)
                AttachmentsOfflineNetwork.UNMETERED -> networkCostMonitor.cost.allowsUnmetered()
            }
        }
        .distinctUntilChanged()
        // Drops the decision once the watch stops, so a new
        // listener never starts with an old network. Turning
        // the setting off stops the watch at once.
        .shareIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(
                stopTimeoutMillis = STOP_TIMEOUT_MILLIS,
                replayExpirationMillis = 0L,
            ),
            replay = 1,
        )
}

/**
 * Whether an unmetered network is in use. An unknown cost keeps the last
 * decision made from a known one, and counts as unmetered before that.
 */
private fun Flow<NetworkCost>.allowsUnmetered(): Flow<Boolean> = flow {
    var allowed = true
    collect { cost ->
        when (cost) {
            NetworkCost.UNMETERED -> allowed = true
            NetworkCost.METERED -> allowed = false
            NetworkCost.UNKNOWN -> Unit
        }
        emit(allowed)
    }
}
