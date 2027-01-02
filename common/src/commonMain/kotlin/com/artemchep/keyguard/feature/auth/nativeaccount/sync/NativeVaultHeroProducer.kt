package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * Update the account summary as the token, [people] and sync [snapshots] change. The screen keeps
 * its previous summary while the local device is unavailable. [onSyncNow] starts a sync. A device is
 * added another way where the app [hasLinkedDevices], see [NativeAddDevice].
 */
internal fun RememberStateFlowScope.nativeVaultHeroFlow(
    people: Flow<NativePeopleNow>,
    snapshots: Flow<NativeSyncSnapshot>,
    tokenFlow: Flow<NativeAccountToken?>,
    hasLinkedDevices: Flow<Boolean>,
    onSyncNow: () -> Unit,
): Flow<NativeVaultHeroState?> = combine(
    nativeSyncInputsFlow(people, snapshots, tokenFlow),
    hasLinkedDevices,
) { inputs, linked ->
    val model = inputs?.let(::nativeSyncModel)
        ?: return@combine null
    nativeVaultHero(model, linked, onSyncNow)
}

private suspend fun RememberStateFlowScope.nativeVaultHero(
    model: NativeSyncModel,
    hasLinkedDevices: Boolean,
    onSyncNow: () -> Unit,
): NativeVaultHeroState {
    val summary = nativeSyncSummary(model)
    val waiting = (summary.headline as? NativeSyncHeadline.ItemsWaiting)?.let { nativeWaitCount(it.items) }
    val accountId = model.inputs.token.id
    return NativeVaultHeroState(
        route = nativeSyncRoute(model),
        health = summary.health,
        icon = summary.icon,
        title = summary.title,
        text = waiting ?: summary.text,
        peersText = summary.peersText.takeIf { waiting == null },
        lastExchangeAt = summary.lastExchangeAt.takeIf { waiting == null },
        onSyncNow = onSyncNow.takeIf { nativeSyncCanSyncNow(model) },
        addDevice = nativeSyncAddDevice(model, hasLinkedDevices),
        onDetails = {
            val route = NativeAccountSyncRoute(accountId)
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )
}
