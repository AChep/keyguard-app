package com.artemchep.keyguard.feature.auth.nativeaccount.waiting

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.navigation.state.navigateToDetail
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeItemWaits
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingItem
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingList
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingSync
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.untitled
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
internal fun produceNativeWaitingState(accountId: String): NativeWaitingState = with(currentKoinScope()) {
    val waits = get<NativeItemWaits>()
    val sync = get<NativeSyncStatus>()
    val queueSyncById = get<QueueSyncById>()
    produceScreenState<NativeWaitingState>(
        initial = NativeWaitingState.Loading,
        key = "native_waiting:$accountId",
        args = arrayOf(accountId, waits, sync, queueSyncById),
    ) {
        nativeWaitingStates(
            accountId = accountId,
            items = waits.items(accountId),
            sync = sync.waitingSync(accountId),
            untitled = translate(Res.string.untitled),
            retry = { waits.retry(accountId) },
            onSyncNow = { queueSyncById(AccountId(accountId)).launchIn(appScope) },
            open = { route -> navigateToDetail(NativeItemsRoute.ROUTER_NAME, route) },
        ).flowOn(Dispatchers.Default)
    }
}

internal fun nativeWaitingStates(
    accountId: String,
    items: Flow<NativeWaitingList>,
    sync: Flow<NativeWaitingSync>,
    untitled: String,
    retry: () -> Unit,
    onSyncNow: () -> Unit,
    open: (VaultViewRoute) -> Unit,
): Flow<NativeWaitingState> {
    val rows = items.map { result ->
        when (val summary = result.summary) {
            DItemWaits.Checking -> NativeWaitingState.Loading

            DItemWaits.Unavailable -> NativeWaitingState.Failed(retry)

            DItemWaits.None -> if (result.restricted) NativeWaitingState.Restricted else NativeWaitingState.Empty

            is DItemWaits.Waiting -> {
                fun NativeWaitingItem.row() = NativeWaitingState.Row(
                    id = id,
                    title = name?.takeIf { it.isNotBlank() } ?: untitled,
                    collection = collection,
                    type = type,
                    collectionId = collectionId,
                    onClick = {
                        open(VaultViewRoute(id, accountId, expectedCollectionId = collectionId))
                    },
                )
                val (missing, earlier) = result.items.partition { it.missingValues }
                NativeWaitingState.Ready(
                    missing = missing.map { it.row() }.sortedWith(rowOrder).toImmutableList(),
                    earlier = earlier.map { it.row() }.sortedWith(rowOrder).toImmutableList(),
                    other = summary.other,
                    privateChanges = summary.privateChanges,
                    afterSync = false,
                    onSyncNow = onSyncNow,
                )
            }
        }
    }
    return flow {
        var attempted = false
        val states = combine(rows, sync) { state, status ->
            if (state is NativeWaitingState.Ready) {
                if (status.busy || status.failure != null) attempted = status.busy
                state.copy(
                    afterSync = attempted && !status.busy,
                    onSyncNow = onSyncNow.takeUnless { status.busy },
                    failure = status.failure,
                )
            } else {
                attempted = false
                state
            }
        }
        emitAll(states)
    }
}

private val rowOrder = StringComparatorIgnoreCase<NativeWaitingState.Row> { it.title }.thenBy { it.id }
