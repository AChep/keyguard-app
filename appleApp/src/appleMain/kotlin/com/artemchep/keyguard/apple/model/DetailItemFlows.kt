package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.detail.DetailVersion
import com.artemchep.keyguard.feature.detail.detailCodeFlow
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Build once, on the first visit. Keep the access monitor alive while covered, but
 * release row observers, actions and visibility-dependent work until the next visit.
 */
internal fun <T> visibleDetailState(
    visible: Flow<Boolean>,
    keepAlive: Flow<Unit>,
    empty: T,
    create: suspend () -> Flow<T>,
): Flow<T> = channelFlow {
    // A push during initial selection must not leave a second access monitor on return.
    val content = async(start = CoroutineStart.LAZY) { create() }
    visible.distinctUntilChanged().collectLatest { shown ->
        if (!shown) {
            send(empty)
            return@collectLatest
        }
        val rows = content.await()
        coroutineScope {
            launch { keepAlive.collect() }
            rows.collect { send(it) }
        }
    }
}

/**
 * States sampled by the row builder, including actions that capture the current OTP code,
 * and changes of attachment status or actions. Byte progress has its own row subscription.
 */
internal fun List<VaultViewItem>.detailItemStateFlows(): List<Flow<Any>> = buildList {
    for (item in this@detailItemStateFlows) {
        when (item) {
            is VaultViewItem.Totp -> add(item.localStateFlow)
            is VaultViewItem.Value -> item.avatar?.let { avatar -> add(avatar.map { Unit }) }
            is VaultViewItem.Attachment -> {
                val status = item.item.statusState.map {
                    if (it is AttachmentItem.Status.Loading) AttachmentItem.Status.Loading(null, null) else it
                }
                add(status.distinctUntilChanged())
                add(item.item.actionsState)
                item.item.offlineState?.let { offline ->
                    val saved = offline.map {
                        if (it is OfflineAttachmentStatus.Saving) OfflineAttachmentStatus.Saving() else it
                    }
                    add(saved.distinctUntilChanged())
                }
            }
            else -> Unit
        }
    }
}

/** The row and countdown channels observe the same producer for the life of the presentation. */
internal fun <T : Any> Flow<T>.shareDetailState(scope: CoroutineScope): Flow<T> =
    stateIn(scope, SharingStarted.Eagerly, null).filterNotNull()

internal class VersionedDetail<T>(
    val value: T,
    val isCurrent: () -> Boolean,
)

/** A version can retire after the upstream check while its update is queued for Main. */
internal suspend fun <T> Flow<VersionedDetail<T>>.collectDetailOnMain(
    publish: suspend (T) -> Unit,
) = collectOnMain { update ->
    if (update.isCurrent()) publish(update.value)
}

/**
 * Snapshots of a detail, rebuilt when its rows or reveals change. A new version starts
 * with everything concealed, and a retired one can not publish what it still builds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <S, T> Flow<S>.detailSnapshots(
    version: (S) -> DetailVersion?,
    rows: (S) -> List<VaultViewItem>,
    build: suspend (S, DetailReveals) -> T,
): Flow<VersionedDetail<T>> = flow {
    var previous = DetailReveals(null)
    emitAll(
        this@detailSnapshots.flatMapLatest { state ->
            val current = version(state)
            if (previous.version !== current) previous = DetailReveals(current)
            val reveals = previous
            combine(rows(state).detailItemStateFlows() + reveals.ids) {
                VersionedDetail(build(state, reveals), reveals.isCurrent)
            }.filter { it.isCurrent() }
        },
    )
}

/**
 * The separate badge channel of a detail. Only a new item or code source restarts
 * observation; other row changes leave the countdown running.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Flow<Pair<String?, List<VaultViewItem>>>.detailTotpSnapshots(
    snapshot: (String, Map<String, TotpFieldSnapshot>) -> T,
): Flow<T?> = map { (itemId, items) ->
    itemId to items.filterIsInstance<VaultViewItem.Totp>().map { it.id to it.localStateFlow }
}
    .distinctUntilChanged()
    .flatMapLatest { (itemId, sources) ->
        when {
            itemId == null -> flowOf(null)
            sources.isEmpty() -> flowOf(snapshot(itemId, emptyMap()))
            else -> combine(
                sources.map { (id, source) ->
                    source.detailCodeFlow().map { id to it.toFieldSnapshot() }
                },
            ) { badges -> snapshot(itemId, badges.toMap()) }
        }
    }
