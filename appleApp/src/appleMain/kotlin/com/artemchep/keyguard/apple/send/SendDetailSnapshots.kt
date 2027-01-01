package com.artemchep.keyguard.apple.send

import com.artemchep.keyguard.apple.model.DetailReveals
import com.artemchep.keyguard.apple.model.buildVaultItemSnapshots
import com.artemchep.keyguard.apple.model.detailSnapshots
import com.artemchep.keyguard.apple.model.detailTotpSnapshots
import com.artemchep.keyguard.apple.model.toHeaderActionSnapshots
import com.artemchep.keyguard.feature.send.view.SendViewState
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Rebuilds the detail when its rows or actions change, independently of countdown ticks. */
internal fun Flow<SendViewState>.sendDetailSnapshots(
    leContext: LeContext,
) = detailSnapshots(
    version = { it.cipher?.version },
    rows = { it.cipher?.items.orEmpty() },
) { state, reveals ->
    val content = state.cipher
    val handlers = LinkedHashMap<String, () -> Unit>()
    val snapshot = buildSendDetailSnapshot(state, leContext, handlers, reveals)
    snapshot to SendDetailActions(handlers, content?.onCopy, content?.onShare, content?.onEdit)
}

/** The badge channel, shared with cipher details and keyed to the current Send. */
internal fun Flow<SendViewState>.sendDetailTotp(): Flow<SendDetailTotpSnapshot?> = map { state ->
    state.cipher?.data?.id to state.cipher?.items.orEmpty()
}.detailTotpSnapshots(::SendDetailTotpSnapshot)

private val SendViewState.cipher get() = content as? SendViewState.Content.Cipher

private suspend fun buildSendDetailSnapshot(
    state: SendViewState,
    leContext: LeContext,
    actionHandlers: LinkedHashMap<String, () -> Unit>,
    reveals: DetailReveals,
): SendDetailSnapshot {
    return when (val content = state.content) {
        is SendViewState.Content.Cipher -> {
            val data = content.data
            val items = buildVaultItemSnapshots(
                items = content.items,
                leContext = leContext,
                actionHandlers = actionHandlers,
                reveals = reveals,
            )

            val headerActions = content.actions
                .filterIsInstance<FlatItemAction>()
                .toHeaderActionSnapshots("send", leContext, actionHandlers)

            SendDetailSnapshot(
                sendId = data.id,
                title = data.name,
                typeIcon = data.type.name,
                canCopy = content.onCopy != null,
                canShare = content.onShare != null,
                canEdit = content.onEdit != null,
                isLoading = false,
                notFound = false,
                actions = headerActions,
                items = items,
            )
        }

        is SendViewState.Content.NotFound ->
            SendDetailSnapshot.empty.copy(notFound = true)

        is SendViewState.Content.Loading ->
            SendDetailSnapshot.empty.copy(isLoading = true)
    }
}
