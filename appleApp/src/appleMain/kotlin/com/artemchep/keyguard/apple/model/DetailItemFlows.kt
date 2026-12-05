package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.common.usecase.GetTotpCodeWithOffset
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * States sampled by the row builder, including actions that capture the current OTP code,
 * and an attachment's download progress, offline copy and actions.
 */
internal fun List<VaultViewItem>.detailItemStateFlows(): List<Flow<Any>> = buildList {
    for (item in this@detailItemStateFlows) {
        when (item) {
            is VaultViewItem.Totp -> add(item.localStateFlow)
            is VaultViewItem.Attachment -> {
                add(item.item.statusState)
                add(item.item.actionsState)
                item.item.offlineState?.let(::add)
            }
            else -> Unit
        }
    }
}

/**
 * The separate badge channel of a detail. Only a new item or token restarts
 * generation; other row changes leave the countdown running.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Flow<Pair<String?, List<VaultViewItem>>>.detailTotpSnapshots(
    getTotpCode: GetTotpCodeWithOffset,
    snapshot: (String, Map<String, TotpFieldSnapshot>) -> T,
): Flow<T?> = map { (itemId, items) ->
    itemId to items.filterIsInstance<VaultViewItem.Totp>().map { it.id to it.totp }
}
    .distinctUntilChanged()
    .flatMapLatest { (itemId, tokens) ->
        when {
            itemId == null -> flowOf(null)
            tokens.isEmpty() -> flowOf(snapshot(itemId, emptyMap()))
            else -> combine(
                tokens.map { (id, token) ->
                    totpBadgeFlow(getTotpCode, token).map { id to it }
                },
            ) { badges -> snapshot(itemId, badges.toMap()) }
        }
    }
