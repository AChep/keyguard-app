package com.artemchep.keyguard.apple.vault

import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.newDetailStateFlowScope
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.apple.dialog.DialogController
import com.artemchep.keyguard.apple.model.DetailReveals
import com.artemchep.keyguard.apple.model.buildVaultItemSnapshots
import com.artemchep.keyguard.apple.model.collectDetailOnMain
import com.artemchep.keyguard.apple.model.detailSnapshots
import com.artemchep.keyguard.apple.model.detailTotpSnapshots
import com.artemchep.keyguard.apple.model.shareDetailState
import com.artemchep.keyguard.apple.model.toHeaderActionSnapshots
import com.artemchep.keyguard.apple.model.visibleDetailState
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.service.extract.impl.LinkInfoExtractorExecute
import com.artemchep.keyguard.common.service.extract.impl.LinkInfoPlatformExtractor
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.iconKey
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState
import com.artemchep.keyguard.feature.home.vault.screen.vaultViewScreenStateProducer
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.core.scope.Scope

internal class CipherDetailController(
    private val ctx: CoreContext,
    private val dialogController: DialogController,
) {
    /**
     * Defaults to the dialog-only interceptor; [CoreControllers] replaces it with the navigation stack's
     * interceptor so full-screen routes (a folder chip, an associated login) push onto the stack instead
     * of being dropped.
     */
    var navigationInterceptorProvider: (Scope) -> ((NavigationIntent) -> Boolean) =
        { sessionKoin -> dialogController.navigationInterceptor(sessionKoin = sessionKoin) }

    private suspend fun vaultViewStateFlow(
        scope: CoroutineScope,
        sessionKoin: Scope,
        itemId: String,
        accountId: String,
        interceptor: (NavigationIntent) -> Boolean,
        visible: Flow<Boolean>,
    ): Flow<VaultViewState> = with(sessionKoin) {
        val screen = ctx.koin.newDetailStateFlowScope(
            sessionKoin = this,
            name = "vault_view",
            scope = scope,
            navigationInterceptor = interceptor,
        )
        visibleDetailState(visible, screen.keepAliveFlow, VaultViewState()) {
            vaultViewScreenStateProducer(
                screen = screen,
                mode = AppMode.Main,
                linkInfoExtractors = ctx.koin.appleCipherLinkInfoExtractors(),
                itemId = itemId,
                accountId = accountId,
            )
        }
    }

    /** Shared rows own their live data. Adapt only the values sampled by the snapshot. */
    private fun Flow<VaultViewState>.cipherDetailSnapshots(
        scope: CoroutineScope,
        leContext: LeContext,
    ) = detailSnapshots(
        version = { it.cipher?.version },
        rows = { it.cipher?.items.orEmpty() },
    ) { state, reveals ->
        val handlers = LinkedHashMap<String, () -> Unit>()
        val snapshot = buildDetailSnapshot(state, leContext, handlers, reveals, scope)
        Triple(state, snapshot, handlers)
    }

    private fun Flow<VaultViewState>.cipherDetailTotp(): Flow<VaultDetailTotpSnapshot?> = map { state ->
        state.cipher?.data?.id to state.cipher?.items.orEmpty()
    }.detailTotpSnapshots(::VaultDetailTotpSnapshot)

    /** Creates a producer and action map owned by one detail presentation. */
    fun makeSession(
        itemId: String,
        accountId: String,
    ): CipherDetailSession = CipherDetailSession { publish, publishTotp ->
        ctx.launchSessionObserver(
            onLocked = {
                publish(VaultDetailSnapshot.empty, emptyMap(), null)
                publishTotp(null)
            },
        ) { state ->
            produceDetailInto(
                scope = this,
                sessionKoin = state.sessionKoin,
                itemId = itemId,
                accountId = accountId,
                interceptor = navigationInterceptorProvider(state.sessionKoin),
                publishTotp = publishTotp,
                publish = publish,
            )
        }
    }

    /**
     * Produces one presentation's snapshots and actions without retaining them in the controller.
     * Used by both navigation entries and standalone sessions. Delivers on the main thread and
     * suspends until [scope] is cancelled (the presentation closes or the vault locks).
     */
    suspend fun produceDetailInto(
        scope: CoroutineScope,
        sessionKoin: Scope,
        itemId: String,
        accountId: String,
        interceptor: (NavigationIntent) -> Boolean,
        visible: Flow<Boolean> = flowOf(true),
        publishTotp: (VaultDetailTotpSnapshot?) -> Unit,
        publish: suspend (VaultDetailSnapshot, Map<String, () -> Unit>, favourite: (() -> Unit)?) -> Unit,
    ) {
        val leContext = ctx.koin.get<LeContext>()
        val states = vaultViewStateFlow(scope, sessionKoin, itemId, accountId, interceptor, visible)
            .shareDetailState(scope)
        scope.launch {
            states.cipherDetailTotp().collectOnMain(publishTotp)
        }
        states.cipherDetailSnapshots(scope, leContext)
            .collectDetailOnMain { (vaultState, snapshot, actionHandlers) ->
                val content = vaultState.cipher
                val favourite = content?.onFavourite?.let { onFavourite ->
                    { onFavourite(!content.data.favorite) }
                }
                publish(snapshot, actionHandlers, favourite)
            }
    }

    private suspend fun buildDetailSnapshot(
        state: VaultViewState,
        leContext: LeContext,
        actionHandlers: LinkedHashMap<String, () -> Unit>,
        reveals: DetailReveals,
        scope: CoroutineScope,
    ): VaultDetailSnapshot {
        return when (val content = state.content) {
            is VaultViewState.Content.Cipher -> {
                val data = content.data
                val items = buildVaultItemSnapshots(
                    items = content.items,
                    leContext = leContext,
                    actionHandlers = actionHandlers,
                    reveals = reveals,
                    attachmentScope = scope,
                )
                // Mirrors the Compose `VaultViewCipherTitleActions`: an edit button plus the
                // overflow menu. Registered in the same [actionHandlers] map as the field-row
                // actions, so standalone sessions and stacked entries use the same rendering.
                val editActionId = content.onEdit?.let { onEdit ->
                    "header:edit".also { id -> actionHandlers[id] = onEdit }
                }
                val actions = content.actions
                    .toHeaderActionSnapshots("header", leContext, actionHandlers)

                VaultDetailSnapshot(
                    title = data.name,
                    typeIcon = data.type.name,
                    favorite = data.favorite,
                    canToggleFavorite = content.onFavourite != null,
                    isLoading = false,
                    notFound = false,
                    cipherId = data.id,
                    items = items,
                    iconKey = content.icon.iconKey(),
                    iconPlaceholder = VaultItemIcon.TextIcon.short(data.name).text,
                    editActionId = editActionId,
                    actions = actions,
                )
            }

            is VaultViewState.Content.NotFound ->
                VaultDetailSnapshot.empty.copy(notFound = true)

            is VaultViewState.Content.Loading ->
                VaultDetailSnapshot.empty.copy(isLoading = true)
        }
    }
}

private val VaultViewState.cipher get() = content as? VaultViewState.Content.Cipher

/** Native DI cannot discover concrete bindings through the extractor interface. */
@Suppress("UNCHECKED_CAST")
internal fun Koin.appleCipherLinkInfoExtractors(): List<LinkInfoExtractor<LinkInfo, LinkInfo>> =
    listOf(
        get<LinkInfoPlatformExtractor>(),
        get<LinkInfoExtractorExecute>(),
    ) as List<LinkInfoExtractor<LinkInfo, LinkInfo>>
