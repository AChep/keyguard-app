package com.artemchep.keyguard.feature.send.view

import androidx.compose.material.icons.Icons
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.model.readOnly
import com.artemchep.keyguard.common.service.cipherlink.CipherLink
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractorRegistry
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetConcealFields
import com.artemchep.keyguard.common.usecase.GetEnvSendUrl
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.common.usecase.SendToolbox
import com.artemchep.keyguard.common.usecase.SendUrlRequest
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.detail.DetailColors
import com.artemchep.keyguard.feature.detail.DetailDisplay
import com.artemchep.keyguard.feature.detail.bindDetail
import com.artemchep.keyguard.feature.detail.detailDisplay
import com.artemchep.keyguard.feature.detail.produceDetailState
import com.artemchep.keyguard.feature.detail.whileDetailCurrent
import com.artemchep.keyguard.feature.home.vault.link.cipherLinkLookupKey
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherLiveRows
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherRelatedItems
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherWebsites
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.detailWebsites
import com.artemchep.keyguard.feature.home.vault.screen.content.navigateToCipher
import com.artemchep.keyguard.feature.home.vault.screen.content.relatedItems
import com.artemchep.keyguard.feature.home.vault.screen.verify
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvents
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.toVaultItemIcon
import com.artemchep.keyguard.feature.send.util.SendUtil
import com.artemchep.keyguard.feature.send.util.SendUtil.deleteActionOrNull
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.send_item_open_action
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.autoclose.launchAutoPopSelfHandler
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.currentKoinScope
import org.koin.core.scope.Scope

@Composable
fun sendViewScreenState(
    contentColor: Color,
    disabledContentColor: Color,
    sendId: String,
    accountId: String,
) = with(currentKoinScope()) {
    produceDetailState(
        screen = "send_view",
        colors = DetailColors(contentColor, disabledContentColor),
        initial = SendViewState(),
    ) { colors ->
        sendViewScreenStateProducer(
            screen = this,
            colors = colors,
            sendId = sendId,
            accountId = accountId,
        )
    }
}

/** The same session dependencies serve Compose, Wear and the headless Apple screen. */
suspend fun Scope.sendViewScreenStateProducer(
    screen: RememberStateFlowScope,
    colors: Flow<DetailColors> = flowOf(DetailColors()),
    sendId: String,
    accountId: String,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>> = get<LinkInfoExtractorRegistry>().values,
): Flow<SendViewState> = screen.sendViewScreenStateProducer(
    getAccounts = get(),
    getCanWrite = get(),
    getSends = get(),
    getCiphers = get(),
    getConcealFields = get(),
    toolbox = get(),
    getEnvSendUrl = get(),
    linkInfoExtractors = linkInfoExtractors,
    confirmationRouteFactory = get(),
    itemContentServices = cipherContentServices(),
    display = detailDisplay(colors),
    sendId = sendId,
    accountId = accountId,
)

private data class SendSelection(
    val account: DAccount,
    val send: DSend,
    val canWrite: Boolean,
    val concealFields: Boolean,
)

internal data class SendRelated(
    val source: DSecret?,
    val content: CipherRelatedItems,
)

private fun DSend.related(ciphers: List<DSecret>): SendRelated {
    val sourceId = item?.itemId?.let(CipherLink::of)?.remoteCipherId
    val source = if (sourceId != null) {
        ciphers.lastOrNull {
            it.accountId == accountId && !it.deleted &&
                it.service.remote?.id?.cipherLinkLookupKey() == sourceId
        }
    } else {
        null
    }
    return SendRelated(
        source = source,
        content = item?.content?.relatedItems(ciphers, vault = false) ?: CipherRelatedItems(),
    )
}

private class SendDetail(
    val binding: DetailBinding,
    val live: CipherLiveRows,
    val selection: SendSelection,
    val link: SendLink,
    val related: StateFlow<SendRelated?>,
    val websites: Flow<CipherWebsites>,
)

private class PreparedSend(
    val detail: SendDetail,
    val header: SendViewState.Content.Cipher,
    val rows: SendDetailItems,
) {
    suspend fun state(
        content: List<VaultViewItem>,
        result: SendUrlResult?,
    ): SendViewState {
        val link = detail.link.stateFor(result)
        val info = (link as? SendPublicUrl.Ready)?.let { header.data.name + ": " + it.url }
        val copy = detail.binding.copier()
        return SendViewState(
            header.copy(
                onCopy = info?.let { { copy.copy(it, hidden = false) } },
                onShare = info?.let { { detail.binding.navigate(NavigationIntent.NavigateToShare(it)) } },
                items = rows.items(content, link).transformShapes(),
            ),
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun RememberStateFlowScope.sendViewScreenStateProducer(
    display: Flow<DetailDisplay>,
    getAccounts: GetAccounts,
    getCanWrite: GetCanWrite,
    getSends: GetSends,
    getCiphers: GetCiphers,
    getConcealFields: GetConcealFields,
    toolbox: SendToolbox,
    getEnvSendUrl: GetEnvSendUrl,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    itemContentServices: CipherContentServices,
    sendId: String,
    accountId: String,
): Flow<SendViewState> {
    val markdownParser = MarkdownParser()
    val current = selectSend(
        sendId = sendId,
        accountId = accountId,
        getAccounts = getAccounts,
        getCanWrite = getCanWrite,
        getSends = getSends,
        getCiphers = getCiphers,
        getConcealFields = getConcealFields,
        linkInfoExtractors = linkInfoExtractors,
        itemContentServices = itemContentServices,
    )
    val publicUrls = current.map { it?.link }.publicUrls(screenScope, getEnvSendUrl)
    interceptSendShortcuts(current, publicUrls, confirmationRouteFactory, toolbox)
    val rows = current.flatMapLatest { detail ->
        if (detail == null) return@flatMapLatest flowOf(null)
        val prepared = combine(display, detail.related) { settings, related ->
            detail.binding.prepareSend(
                detail = detail,
                related = related,
                settings = settings,
                markdownParser = markdownParser,
                itemContentServices = itemContentServices,
                confirmationRouteFactory = confirmationRouteFactory,
                toolbox = toolbox,
            )
        }
        combine(prepared, detail.websites) { send, websites ->
            send to send.rows.content?.items(websites).orEmpty()
        }
    }
    // Keep the URL subscription alive when only write access or the access count changes.
    return combine(rows, publicUrls) { inputs, result ->
        if (inputs == null) return@combine SendViewState(SendViewState.Content.NotFound)
        val (send, content) = inputs
        send.state(content, result)
    }.whileDetailCurrent(SendViewState()) { state ->
        (state.content as? SendViewState.Content.Cipher)?.version
    }
}

private suspend fun RememberStateFlowScope.selectSend(
    sendId: String,
    accountId: String,
    getAccounts: GetAccounts,
    getCanWrite: GetCanWrite,
    getSends: GetSends,
    getCiphers: GetCiphers,
    getConcealFields: GetConcealFields,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    itemContentServices: CipherContentServices,
): StateFlow<SendDetail?> {
    val accounts = getAccounts()
        .map { accounts -> accounts.firstOrNull { it.id.id == accountId } }
        .distinctUntilChanged()
    val sends = getSends()
        .map { sends -> sends.firstOrNull { it.id == sendId && it.accountId == accountId } }
        .distinctUntilChanged()
        .shareInScreenScope()
    launchAutoPopSelfHandler(sends)

    val selection = combine(accounts, sends, getCanWrite(), getConcealFields()) { account, send, write, conceal ->
        if (account == null || send == null) null else SendSelection(account, send, write, conceal)
    }
    var previousLink: SendLink? = null
    return bindDetail(selection) { selected ->
        if (selected == null) {
            previousLink = null
            return@bindDetail null
        }
        val send = selected.send
        val request = SendUrlRequest(selected.account.sendBaseUrl, send.accessId, send.keyBase64)
        val link = previousLink?.takeIf { it.request == request } ?: SendLink(request)
        previousLink = link

        // Text and file sends never subscribe to vault items.
        val related = if (send.item != null) {
            getCiphers()
                .map { send.related(it) }
                .distinctUntilChanged()
                .stateIn(liveScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)
        } else {
            MutableStateFlow(null)
        }
        val websites = send.item?.content?.detailWebsites(
            scope = liveScope,
            linkInfoExtractors = linkInfoExtractors,
            services = itemContentServices,
            overrides = flowOf(emptyList()),
            // The saved copy never asks for the master password.
            allowSecrets = flowOf(true),
        ) ?: flowOf(CipherWebsites())
        SendDetail(this, CipherLiveRows(liveScope), selected, link, related, websites)
    }
}

private fun RememberStateFlowScope.interceptSendShortcuts(
    current: Flow<SendDetail?>,
    publicUrls: Flow<SendUrlResult?>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    toolbox: SendToolbox,
) {
    fun urlShortcut(block: DetailBinding.(String) -> Unit): Flow<(() -> Unit)?> =
        combine(current, publicUrls) { detail, result ->
            if (detail == null) return@combine null
            val url = (detail.link.stateFor(result) as? SendPublicUrl.Ready)?.url ?: return@combine null
            return@combine { detail.binding.runIfCurrent { detail.binding.block(url) } }
        }

    val delete = current.map { detail ->
        if (detail == null) return@map null
        with(detail.binding) {
            deleteActionOrNull(
                confirmationRouteFactory = confirmations(confirmationRouteFactory),
                removeSendById = toolbox.removeSendById,
                sends = listOf(detail.selection.send),
                canDelete = detail.selection.canWrite,
            )?.verify(::runIfCurrent)?.onClick
        }
    }
    interceptKeyEvents(
        KeyShortcut(key = GlobalShortcutKey.C, isCtrlPressed = true) to urlShortcut { url ->
            copier().copy(url, hidden = false, type = CopyText.Type.URL)
        },
        KeyShortcut(key = GlobalShortcutKey.F, isCtrlPressed = true, isShiftPressed = true) to urlShortcut { url ->
            navigate(NavigationIntent.NavigateToBrowser(url))
        },
        KeyShortcut(key = GlobalShortcutKey.Delete) to delete,
        KeyShortcut(key = GlobalShortcutKey.Delete, isCtrlPressed = true) to delete,
    )
}

private suspend fun DetailBinding.prepareSend(
    detail: SendDetail,
    related: SendRelated?,
    settings: DetailDisplay,
    markdownParser: MarkdownParser,
    itemContentServices: CipherContentServices,
    confirmationRouteFactory: ConfirmationRouteFactory,
    toolbox: SendToolbox,
): PreparedSend {
    val (account, send, canWrite, concealFields) = detail.selection
    val openItem: (() -> Unit)? = related?.source?.let { source ->
        {
            if (detail.related.value?.source === source) {
                navigateToCipher(itemContentServices.vaultViewRouteFactory, source)
            }
        }
    }
    val header = SendViewState.Content.Cipher(
        version = version,
        data = send,
        icon = send.toVaultItemIcon(
            appIcons = settings.appIcons,
            websiteIcons = settings.websiteIcons,
        ),
        synced = send.synced,
        actions = menu(detail.selection, openItem, confirmationRouteFactory, toolbox),
        onCopy = null,
        onShare = null,
        onEdit = if (canWrite && !send.readOnly) editAction(send) else null,
        items = emptyList(),
    )
    val rows = sendViewItems(
        markdownParser = markdownParser,
        display = settings,
        concealFields = concealFields,
        copy = copier(),
        account = account,
        send = send,
        related = related,
        live = detail.live,
        onOpenSource = openItem,
        itemContentServices = itemContentServices,
    )
    return PreparedSend(detail, header, rows)
}

private suspend fun DetailBinding.menu(
    selection: SendSelection,
    openItem: (() -> Unit)?,
    confirmationRouteFactory: ConfirmationRouteFactory,
    toolbox: SendToolbox,
): List<ContextItem> {
    val itemActions = buildContextItems {
        if (openItem != null) {
            section {
                this += FlatItemAction(
                    id = "send.item.open",
                    leading = icon(Icons.Outlined.KeyguardCipher),
                    title = Res.string.send_item_open_action.wrap(),
                    onClick = openItem,
                )
            }
        }
    }
    val sendActions = SendUtil.actions(
        confirmationRouteFactory = confirmations(confirmationRouteFactory),
        toolbox = toolbox,
        sends = listOf(selection.send),
        canEdit = selection.canWrite,
    )
    return buildContextItems(itemActions, sendActions) {}.verify(::runIfCurrent)
}

private fun DetailBinding.editAction(send: DSend): () -> Unit = {
    val route = SendAddRoute(
        args = SendAddRoute.Args(
            behavior = SendAddRoute.Args.Behavior(
                autoShowKeyboard = false,
                launchEditedCipher = false,
            ),
            type = send.type,
            initialValue = send,
        ),
    )
    navigate(NavigationIntent.NavigateToRoute(route))
}
