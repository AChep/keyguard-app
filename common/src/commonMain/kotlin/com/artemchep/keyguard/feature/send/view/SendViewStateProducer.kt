package com.artemchep.keyguard.feature.send.view

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.outlined.Email
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.BarcodeImageFormat
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.model.readOnly
import com.artemchep.keyguard.common.service.cipherlink.CipherLink
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractorRegistry
import com.artemchep.keyguard.common.service.twofa.TwoFaService
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.DownloadAttachment
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetConcealFields
import com.artemchep.keyguard.common.usecase.GetEnvSendUrl
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.GetMarkdown
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.RetryCipher
import com.artemchep.keyguard.common.usecase.SendToolbox
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.attachments.util.createAttachmentItem
import com.artemchep.keyguard.feature.barcodetype.BarcodeTypeRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.feature.home.vault.link.cipherLinkTargetsByRemoteId
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.VaultUriIcon
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.navigateToCipher
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemPresentation
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvents
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.send.action.createSendActionOrNull
import com.artemchep.keyguard.feature.send.action.createShareAction
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.toVaultItemIcon
import com.artemchep.keyguard.feature.send.util.SendUtil
import com.artemchep.keyguard.feature.send.util.SendUtil.deleteActionOrNull
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.autoclose.launchAutoPopSelfHandler
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.KeyguardView
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import com.artemchep.keyguard.ui.text.annotate
import io.ktor.http.Url
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import org.koin.compose.currentKoinScope

@Composable
fun sendViewScreenState(
    contentColor: Color,
    disabledContentColor: Color,
    sendId: String,
    accountId: String,
) = with(currentKoinScope()) {
    sendViewScreenState(
        getAccounts = get(),
        getCanWrite = get(),
        getSends = get(),
        getCiphers = get(),
        getCollections = get(),
        getOrganizations = get(),
        getFolders = get(),
        getConcealFields = get(),
        getMarkdown = get(),
        getAppIcons = get(),
        getWebsiteIcons = get(),
        getPasswordStrength = get(),
        retryCipher = get(),
        toolbox = get(),
        downloadManager = get(),
        downloadAttachment = get(),
        tfaService = get(),
        clipboardService = get(),
        getGravatarUrl = get(),
        getEnvSendUrl = get(),
        dateFormatter = get(),
        windowCoroutineScope = get(),
        linkInfoExtractors = get<LinkInfoExtractorRegistry>().values,
        confirmationRouteFactory = get(),
        itemContentServices = cipherContentServices(),
        contentColor = contentColor,
        disabledContentColor = disabledContentColor,
        sendId = sendId,
        accountId = accountId,
    )
}

private class SendSauce(
    val send: DSend,
    val canEdit: Boolean,
    val canDelete: Boolean,
)

@Composable
fun sendViewScreenState(
    contentColor: Color,
    disabledContentColor: Color,
    getAccounts: GetAccounts,
    getCanWrite: GetCanWrite,
    getSends: GetSends,
    getCiphers: GetCiphers,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    getFolders: GetFolders,
    getConcealFields: GetConcealFields,
    getMarkdown: GetMarkdown,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    getPasswordStrength: GetPasswordStrength,
    retryCipher: RetryCipher,
    toolbox: SendToolbox,
    downloadManager: DownloadManager,
    downloadAttachment: DownloadAttachment,
    tfaService: TwoFaService,
    clipboardService: ClipboardService,
    getGravatarUrl: GetGravatarUrl,
    getEnvSendUrl: GetEnvSendUrl,
    dateFormatter: DateFormatter,
    windowCoroutineScope: WindowCoroutineScope,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    itemContentServices: CipherContentServices,
    sendId: String,
    accountId: String,
) = produceScreenState(
    key = "send_view",
    initial = SendViewState(),
    args = arrayOf(
        getAccounts,
        getSends,
        getCiphers,
        getCollections,
        getOrganizations,
        getFolders,
        getConcealFields,
        getWebsiteIcons,
        getPasswordStrength,
        downloadAttachment,
        clipboardService,
        dateFormatter,
        windowCoroutineScope,
        linkInfoExtractors,
        sendId,
        accountId,
    ),
) {
    sendViewScreenStateProducer(
        contentColor = contentColor,
        disabledContentColor = disabledContentColor,
        getAccounts = getAccounts,
        getCanWrite = getCanWrite,
        getSends = getSends,
        getCiphers = getCiphers,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
        getFolders = getFolders,
        getConcealFields = getConcealFields,
        getMarkdown = getMarkdown,
        getAppIcons = getAppIcons,
        getWebsiteIcons = getWebsiteIcons,
        getPasswordStrength = getPasswordStrength,
        retryCipher = retryCipher,
        toolbox = toolbox,
        downloadManager = downloadManager,
        downloadAttachment = downloadAttachment,
        tfaService = tfaService,
        clipboardService = clipboardService,
        getGravatarUrl = getGravatarUrl,
        getEnvSendUrl = getEnvSendUrl,
        dateFormatter = dateFormatter,
        windowCoroutineScope = windowCoroutineScope,
        linkInfoExtractors = linkInfoExtractors,
        confirmationRouteFactory = confirmationRouteFactory,
        itemContentServices = itemContentServices,
        sendId = sendId,
        accountId = accountId,
    )
}

suspend fun RememberStateFlowScope.sendViewScreenStateProducer(
    contentColor: Color,
    disabledContentColor: Color,
    getAccounts: GetAccounts,
    getCanWrite: GetCanWrite,
    getSends: GetSends,
    getCiphers: GetCiphers,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    getFolders: GetFolders,
    getConcealFields: GetConcealFields,
    getMarkdown: GetMarkdown,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    getPasswordStrength: GetPasswordStrength,
    retryCipher: RetryCipher,
    toolbox: SendToolbox,
    downloadManager: DownloadManager,
    downloadAttachment: DownloadAttachment,
    tfaService: TwoFaService,
    clipboardService: ClipboardService,
    getGravatarUrl: GetGravatarUrl,
    getEnvSendUrl: GetEnvSendUrl,
    dateFormatter: DateFormatter,
    windowCoroutineScope: WindowCoroutineScope,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    itemContentServices: CipherContentServices,
    sendId: String,
    accountId: String,
): Flow<SendViewState> {
    val copy = copier()

    val markdown = getMarkdown().first()
    val markdownParser = MarkdownParser()

    val accountFlow = getAccounts()
        .map { accounts ->
            accounts
                .firstOrNull { it.id.id == accountId }
        }
        .distinctUntilChanged()
    val secretFlow = getSends()
        .map { secrets ->
            secrets
                .firstOrNull { it.id == sendId && it.accountId == accountId }
        }
        .distinctUntilChanged()
    launchAutoPopSelfHandler(secretFlow)

    // The items of the account: the item of an item send was copied from
    // one of them, and the copy may link to others. Other sends need none.
    val ciphersFlow = secretFlow
        .map { send -> send?.item != null }
        .distinctUntilChanged()
        .flatMapLatest { hasItem ->
            if (!hasItem) {
                return@flatMapLatest flowOf(emptyList())
            }
            getCiphers()
                .map { ciphers ->
                    ciphers.filter { it.accountId == accountId }
                }
                .distinctUntilChanged()
        }

    val sendExtraFlow = combine(
        secretFlow,
        getCanWrite(),
    ) { send, hasWriteAccess ->
        send
            ?: return@combine null

        // Find sends that have some limitations
        val canEdit = hasWriteAccess
        val canDelete = hasWriteAccess

        SendSauce(
            send = send,
            canEdit = canEdit,
            canDelete = canDelete,
        )
    }

    fun pairUnlessEmpty(
        value: String?,
        type: CopyText.Type,
    ): Pair<String, CopyText.Type>? {
        if (value.isNullOrEmpty()) {
            return null
        }
        return value to type
    }

    interceptKeyEvents(
        // Ctrl+C: Copy the public URL
        KeyShortcut(
            key = GlobalShortcutKey.C,
            isCtrlPressed = true,
        ) to secretFlow
            .map { send ->
                send
                    ?: return@map null

                val url = getEnvSendUrl(send)
                    .attempt()
                    .bind()
                    .getOrNull()
                val primaryFieldPair =
                    pairUnlessEmpty(url, CopyText.Type.URL)
                if (primaryFieldPair == null) {
                    return@map null
                }

                // lambda
                {
                    val (value, type) = primaryFieldPair
                    copy.copy(value, false, type)
                }
            },
        // Ctrl+Shift+F: Open website
        KeyShortcut(
            key = GlobalShortcutKey.F,
            isCtrlPressed = true,
            isShiftPressed = true,
        ) to secretFlow
            .map { send ->
                send
                    ?: return@map null

                val shortcutIntent = getEnvSendUrl(send)
                    .attempt()
                    .bind()
                    .map { url ->
                        NavigationIntent.NavigateToBrowser(url)
                    }
                    .getOrNull()
                    ?: return@map null
                // lambda
                {
                    navigate(shortcutIntent)
                }
            },
        // Delete: Ask to move an item to trash
        KeyShortcut(
            key = GlobalShortcutKey.Delete,
        ) to sendExtraFlow
            .map { sendExtra ->
                sendExtra
                    ?: return@map null

                val action = flow<FlatItemAction> {
                    val deleteAction = deleteActionOrNull(
                        confirmationRouteFactory = confirmationRouteFactory,
                        removeSendById = toolbox.removeSendById,
                        sends = listOf(sendExtra.send),
                        canDelete = sendExtra.canDelete,
                    )
                    if (deleteAction != null) {
                        emit(deleteAction)
                    }
                }.firstOrNull()
                    ?.onClick
                    ?: return@map null
                // lambda
                shortcut@{
                    action()
                }
            },
        // Ctrl+Delete: Ask to delete an item
        KeyShortcut(
            key = GlobalShortcutKey.Delete,
            isCtrlPressed = true,
        ) to sendExtraFlow
            .map { sendExtra ->
                sendExtra
                    ?: return@map null

                val action = flow<FlatItemAction> {
                    val deleteAction = deleteActionOrNull(
                        confirmationRouteFactory = confirmationRouteFactory,
                        removeSendById = toolbox.removeSendById,
                        sends = listOf(sendExtra.send),
                        canDelete = sendExtra.canDelete,
                    )
                    if (deleteAction != null) {
                        emit(deleteAction)
                    }
                }.firstOrNull()
                    ?.onClick
                    ?: return@map null
                // lambda
                shortcut@{
                    action()
                }
            },
    )

    return combine(
        accountFlow,
        secretFlow,
        getConcealFields(),
        getAppIcons(),
        getWebsiteIcons(),
        getCanWrite(),
        ciphersFlow,
    ) { array ->
        val accountOrNull = array[0] as DAccount?
        val secretOrNull = array[1] as DSend?
        val concealFields = array[2] as Boolean
        val appIcons = array[3] as Boolean
        val websiteIcons = array[4] as Boolean
        val canAddSecret = array[5] as Boolean
        @Suppress("UNCHECKED_CAST")
        val ciphers = array[6] as List<DSecret>
        // The vault item that the item of an item send was copied
        // from, if it is still in the vault.
        val sourceOrNull = secretOrNull?.item?.itemId
            ?.let(CipherLink::of)
            ?.let { link ->
                cipherLinkTargetsByRemoteId(
                    ciphers = ciphers,
                    accountId = accountId,
                )[link.remoteCipherId]?.cipher
            }

        val content = when {
            accountOrNull == null || secretOrNull == null -> SendViewState.Content.NotFound
            else -> {
                val icon = secretOrNull.toVaultItemIcon(
                    appIcons = appIcons,
                    websiteIcons = websiteIcons,
                )
                val url = getEnvSendUrl(secretOrNull)
                    .attempt()
                    .bind()
                    .getOrNull()
                val info = if (url != null) {
                    buildString {
                        append(secretOrNull.name)
                        append(": ")
                        append(url)
                    }
                } else {
                    null
                }

                val openItem = sourceOrNull?.let { source ->
                    val vaultViewRouteFactory = itemContentServices.vaultViewRouteFactory
                    // lambda
                    {
                        navigateToCipher(vaultViewRouteFactory, source)
                    }
                }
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
                    confirmationRouteFactory = confirmationRouteFactory,
                    toolbox = toolbox,
                    sends = listOf(secretOrNull),
                    canEdit = canAddSecret,
                )
                val actions = buildContextItems(itemActions, sendActions) {}
                SendViewState.Content.Cipher(
                    data = secretOrNull,
                    icon = icon,
                    synced = secretOrNull.synced,
                    actions = actions,
                    onCopy = if (info != null) {
                        // lambda
                        {
                            copy.copy(info, hidden = false)
                        }
                    } else {
                        null
                    },
                    onShare = if (info != null) {
                        // lambda
                        {
                            val intent = NavigationIntent.NavigateToShare(info)
                            navigate(intent)
                        }
                    } else {
                        null
                    },
                    // Keyguard shows item sends, but does not change them.
                    onEdit = if (secretOrNull.readOnly) {
                        null
                    } else {
                        // lambda
                        {
                            val route = SendAddRoute(
                                args = SendAddRoute.Args(
                                    behavior = SendAddRoute.Args.Behavior(
                                        // When you edit a send, you do not know what field
                                        // user is targeting, so it's better to not show the
                                        // keyboard automatically.
                                        autoShowKeyboard = false,
                                        launchEditedCipher = false,
                                    ),
                                    type = secretOrNull.type,
                                    initialValue = secretOrNull,
                                ),
                            )
                            val intent = NavigationIntent.NavigateToRoute(route)
                            navigate(intent)
                        }
                    },
                    items = sendViewItems(
                        markdownParser = markdownParser,
                        canEdit = canAddSecret,
                        contentColor = contentColor,
                        disabledContentColor = disabledContentColor,
                        tfaService = tfaService,
                        retryCipher = retryCipher,
                        markdown = markdown,
                        concealFields = concealFields,
                        websiteIcons = websiteIcons,
                        downloadManager = downloadManager,
                        getGravatarUrl = getGravatarUrl,
                        getEnvSendUrl = getEnvSendUrl,
                        copy = copy,
                        dateFormatter = dateFormatter,
                        account = accountOrNull,
                        send = secretOrNull,
                        source = sourceOrNull,
                        ciphers = ciphers,
                        appIcons = appIcons,
                        onOpenSource = openItem,
                        itemContentServices = itemContentServices,
                        linkInfoExtractors = linkInfoExtractors,
                    ).toList().transformShapes(),
                )
            }
        }
        SendViewState(
            content = content,
        )
    }
}

/** The rows of the detail of [send]. */
internal fun RememberStateFlowScope.sendViewItems(
    markdownParser: MarkdownParser,
    canEdit: Boolean,
    contentColor: Color,
    disabledContentColor: Color,
    tfaService: TwoFaService,
    retryCipher: RetryCipher,
    markdown: Boolean,
    concealFields: Boolean,
    websiteIcons: Boolean,
    downloadManager: DownloadManager,
    getGravatarUrl: GetGravatarUrl,
    getEnvSendUrl: GetEnvSendUrl,
    copy: CopyText,
    dateFormatter: DateFormatter,
    account: DAccount,
    send: DSend,
    source: DSecret?,
    ciphers: List<DSecret>,
    appIcons: Boolean,
    onOpenSource: (() -> Unit)?,
    itemContentServices: CipherContentServices,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
) = flow<VaultViewItem> {
    if (send.hasError) {
        emit(
            VaultViewItem.Info(
                id = "sync_error",
                name = translate(Res.string.syncstatus_status_failed),
                message = translate(Res.string.vault_item_sync_failed_text),
            ),
        )
    }
    if (send.disabled) {
        val model = VaultViewItem.Info(
            id = "disabled",
            name = translate(Res.string.deactivated),
            message = translate(Res.string.sends_action_disabled_note),
        )
        emit(model)
    }

    val item = send.item
    if (item != null) {
        // What the people the send is for see comes first, then the item
        // it was copied from, then what is known of the send itself.
        val itemContent = item.content
        val content = if (itemContent != null) {
            sendItemContentItems(
                services = itemContentServices,
                linkInfoExtractors = linkInfoExtractors,
                copy = copy,
                markdownParser = markdownParser,
                markdown = markdown,
                contentColor = contentColor,
                disabledContentColor = disabledContentColor,
                concealFields = concealFields,
                appIcons = appIcons,
                websiteIcons = websiteIcons,
                account = account,
                ciphers = ciphers,
                sendName = send.name,
                item = item,
                content = itemContent,
            ).toList()
        } else {
            emptyList()
        }
        if (content.isNotEmpty()) {
            content.forEach { emit(it) }
            emit(VaultViewItem.Divider(id = "item.divider.content"))
        }

        // Show the item as it is in the vault, if it is still there, or
        // else as it was copied.
        val presentation = (source ?: itemContent)
            ?.toVaultItemPresentation(
                appIcons = appIcons,
                websiteIcons = websiteIcons,
            )
        if (presentation != null) {
            val link = VaultViewItem.Link(
                id = "item.link",
                presentation = presentation,
                elevation = 1.dp,
                onClick = onOpenSource,
            )
            emit(link)
        }
        if (itemContent == null) {
            val model = VaultViewItem.Info(
                id = "item.unsupported",
                name = translate(Res.string.send_item_content_unsupported),
            )
            emit(model)
        }
        if (source == null) {
            val model = VaultViewItem.Label(
                id = "item.missing",
                text = AnnotatedString(translate(Res.string.send_item_source_missing)),
            )
            emit(model)
        } else {
            val copiedRevisionDate = item.itemRevisionDate
            if (copiedRevisionDate != null && source.revisionDate > copiedRevisionDate) {
                val model = VaultViewItem.Label(
                    id = "item.changed",
                    text = AnnotatedString(translate(Res.string.send_item_changed_note)),
                )
                emit(model)
            }
        }
        emit(VaultViewItem.Divider(id = "item.divider.item"))
    }

    val text = send.text
    if (text != null) {
        val model = create(
            copy = copy,
            id = "text.text",
            title = translate(Res.string.text),
            send = send.name,
            value = text.text.orEmpty(),
            elevated = true,
        )
        emit(model)
    }

    val file = send.file
    if (file != null) {
        val actualItem = createAttachmentItem(
            attachment = file,
        )
        val model = VaultViewItem.Attachment(
            id = "file.file",
            item = actualItem,
        )
        emit(model)
    }

    val url = aaaa(
        disabledContentColor = disabledContentColor,
        websiteIcons = websiteIcons,
        getEnvSendUrl = getEnvSendUrl,
        id = "url.url",
        accountId = account.accountId(),
        send = send,
        copy = copy,
    )
    if (url != null) {
        val section = VaultViewItem.Section(
            id = "url",
            text = translate(Res.string.public_url),
        )
        emit(section)
        emit(url)

        if (send.hasEmailProtection) {
            val emailProtectionLabel = VaultViewItem.Label(
                id = "url.email",
                text = AnnotatedString(
                    text = translate(Res.string.send_email_is_required_to_access_label),
                ),
            )
            emit(emailProtectionLabel)
            // Then we want to show all the emails that
            // have access to this send.
            val emailProtectionsBadges = VaultViewItem.QuickBadges(
                id = "url.email.all",
                actions = buildList {
                    val sortedEmails = send.emails.sorted()
                    sortedEmails.forEach { email ->
                        this += VaultViewItem.QuickBadges.Item(
                            title = TextHolder.Value(email),
                        )
                    }
                }.toImmutableList(),
            )
            emit(emailProtectionsBadges)
        }
        if (send.hasPassword) {
            val w = VaultViewItem.Label(
                id = "url.password",
                text = AnnotatedString(
                    text = translate(Res.string.send_password_is_required_to_access_label),
                ),
            )
            emit(w)
        }
    }

    val section = VaultViewItem.Section(
        id = "iiinfo",
        text = translate(Res.string.info),
    )
    emit(section)

    val accessCount = send.accessCount
    val w = VaultViewItem.Value(
        id = "info",
        title = translate(Res.string.access_count),
        value = "$accessCount" + send.maxAccessCount?.let { " / $it" }.orEmpty(),
        leading = {
            IconBox(Icons.Outlined.KeyguardView)
        },
    )
    emit(w)

    val w22 = VaultViewItem.Value(
        id = "info.email",
        title = translate(Res.string.email_visibility),
        value = if (send.hideEmail) {
            translate(Res.string.hidden)
        } else {
            translate(Res.string.visible)
        },
        leading = {
            IconBox(Icons.Outlined.Email)
        },
    )
    emit(w22)

    if (send.notes.isNotEmpty()) {
        val section = VaultViewItem.Section(
            id = "note",
            text = translate(Res.string.notes),
        )
        emit(section)
        val content = VaultViewItem.Note.Content.of(
            parser = markdownParser,
            markdown = markdown,
            text = send.notes,
        )
        val note = VaultViewItem.Note(
            id = "note.text",
            content = content,
        )
        emit(note)
    }

    val s = VaultViewItem.Spacer(
        id = "end.spacer",
        height = 24.dp,
    )
    emit(s)
    val x = VaultViewItem.Label(
        id = "account",
        text = if (account.username != null) {
            annotate(
                Res.string.vault_view_saved_to_label,
                account.username to SpanStyle(
                    color = contentColor,
                ),
                account.host to SpanStyle(
                    color = contentColor,
                ),
            )
        } else {
            annotate(
                Res.string.vault_view_saved_to_account_name_label,
                account.host to SpanStyle(
                    color = contentColor,
                ),
            )
        },
    )
    emit(x)
    val createdDate = send.createdDate
    if (createdDate != null) {
        val w = VaultViewItem.Label(
            id = "created",
            text = AnnotatedString(
                translate(
                    Res.string.vault_view_created_at_label,
                    dateFormatter.formatDateTime(createdDate),
                ),
            ),
        )
        emit(w)
    }

    val a = VaultViewItem.Label(
        id = "revision",
        text = AnnotatedString(
            translate(
                Res.string.vault_view_revision_label,
                dateFormatter.formatDateTime(send.revisionDate),
            ),
        ),
    )
    emit(a)
    val expirationDate = send.expirationDate
    if (expirationDate != null) {
        val b = VaultViewItem.Label(
            id = "expiration",
            text = AnnotatedString(
                translate(
                    Res.string.vault_view_expiration_scheduled_at_label,
                    dateFormatter.formatDateTime(expirationDate),
                ),
            ),
        )
        emit(b)
    }
    val deletedDate = send.deletedDate
    if (deletedDate != null) {
        val b = VaultViewItem.Label(
            id = "deleted",
            text = AnnotatedString(
                translate(
                    Res.string.vault_view_deletion_scheduled_at_label,
                    dateFormatter.formatDateTime(deletedDate),
                ),
            ),
        )
        emit(b)
    }
}

suspend fun RememberStateFlowScope.create(
    copy: CopyText,
    id: String,
    title: String?,
    send: String,
    value: String,
    badge: VaultViewItem.Value.Badge? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    private: Boolean = false,
    hidden: Boolean = false,
    monospace: Boolean = false,
    colorize: Boolean = false,
    elevated: Boolean = false,
): VaultViewItem {
    val dropdown = if (!hidden) {
        buildContextItems {
            section {
                this += copy.FlatItemAction(
                    id = "send.value.copy",
                    title = Res.string.copy.wrap(),
                    value = value,
                    hidden = private,
                )
            }
            section {
                this += LargeTypeRoute.showInLargeTypeActionOrNull(
                    translator = this@create,
                    text = value,
                    colorize = colorize,
                    navigate = ::navigate,
                )
                this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                    translator = this@create,
                    text = value,
                    colorize = colorize,
                    navigate = ::navigate,
                )
                this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                    translator = this@create,
                    data = value,
                    format = BarcodeImageFormat.QR_CODE,
                    navigate = ::navigate,
                )
                this += createShareAction(
                    translator = this@create,
                    text = value,
                    navigate = ::navigate,
                )
                this += createSendActionOrNull(
                    translator = this@create,
                    name = send,
                    text = value,
                    navigate = ::navigate,
                )
            }
        }
    } else {
        emptyList()
    }
    return VaultViewItem.Value(
        id = id,
        elevation = if (elevated) 1.dp else 0.dp,
        title = title,
        value = value,
        visibility = Visibility(
            concealed = private,
            hidden = hidden,
        ),
        monospace = monospace,
        colorize = colorize,
        leading = leading,
        badge = badge,
        dropdown = dropdown,
    )
}

private suspend fun RememberStateFlowScope.aaaa(
    disabledContentColor: Color,
    websiteIcons: Boolean,
    getEnvSendUrl: GetEnvSendUrl,
    id: String,
    accountId: String,
    send: DSend,
    copy: CopyText,
): VaultViewItem.Uri? {
    val url = getEnvSendUrl(send)
        .attempt()
        .bind()
        .getOrNull()
        ?: return null
    val dropdown = buildContextItems {
        section {
            this += copy.FlatItemAction(
                id = "send.url.copy",
                title = Res.string.copy_url.wrap(),
                value = url,
            )
        }
        section {
            this += FlatItemAction(
                id = "send.url.launchBrowser",
                icon = Icons.AutoMirrored.Outlined.Launch,
                title = Res.string.uri_action_launch_browser_title.wrap(),
                text = TextHolder.Value(url),
                trailing = {
                    ChevronIcon()
                },
                onClick = {
                    val intent = NavigationIntent.NavigateToBrowser(url)
                    navigate(intent)
                },
            )
        }
        section {
            this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                translator = this@aaaa,
                data = url,
                disallowFormatSelection = true,
                navigate = ::navigate,
            )
            this += createShareAction(
                translator = this@aaaa,
                text = url,
                navigate = ::navigate,
            )
        }
    }
    val faviconUrl = FaviconUrl(
        serverId = accountId,
        url = url,
    ).takeIf { websiteIcons }
    return VaultViewItem.Uri(
        id = id,
        iconSource = VaultUriIcon.Website(FaviconUrl(serverId = accountId, url = url), websiteIcons),
        icon = {
            FaviconIcon(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape),
                imageModel = { faviconUrl },
            )
        },
        title = buildAnnotatedString {
            append(url)

            val host = Url(url).host
            val hostIndex = url.indexOf(host)
            if (hostIndex != -1) {
                addStyle(
                    style = SpanStyle(
                        color = disabledContentColor,
                    ),
                    start = 0,
                    end = hostIndex,
                )
                addStyle(
                    style = SpanStyle(
                        color = disabledContentColor,
                    ),
                    start = hostIndex + host.length,
                    end = url.length,
                )
            }
        },
        dropdown = dropdown,
    )
}
