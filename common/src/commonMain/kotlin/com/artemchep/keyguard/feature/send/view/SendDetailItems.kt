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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.attachments.util.createAttachmentItem
import com.artemchep.keyguard.feature.barcodetype.BarcodeTypeRoute
import com.artemchep.keyguard.feature.detail.DetailDisplay
import com.artemchep.keyguard.feature.detail.detailDateLabel
import com.artemchep.keyguard.feature.detail.detailFooterItems
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.feature.home.vault.model.VaultUriIcon
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentItems
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherLiveRows
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherRelatedItems
import com.artemchep.keyguard.feature.home.vault.screen.content.presentationActions
import com.artemchep.keyguard.feature.home.vault.screen.content.urlTitle
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemPresentation
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.send.action.createShareAction
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.access_count
import com.artemchep.keyguard.res.copy
import com.artemchep.keyguard.res.copy_url
import com.artemchep.keyguard.res.deactivated
import com.artemchep.keyguard.res.email_visibility
import com.artemchep.keyguard.res.hidden
import com.artemchep.keyguard.res.info
import com.artemchep.keyguard.res.loading
import com.artemchep.keyguard.res.notes
import com.artemchep.keyguard.res.public_url
import com.artemchep.keyguard.res.retry
import com.artemchep.keyguard.res.send_email_is_required_to_access_label
import com.artemchep.keyguard.res.send_item_changed_note
import com.artemchep.keyguard.res.send_item_content_unsupported
import com.artemchep.keyguard.res.send_item_source_missing
import com.artemchep.keyguard.res.send_password_is_required_to_access_label
import com.artemchep.keyguard.res.sends_action_disabled_note
import com.artemchep.keyguard.res.syncstatus_status_failed
import com.artemchep.keyguard.res.text
import com.artemchep.keyguard.res.uri_action_launch_browser_title
import com.artemchep.keyguard.res.vault_item_sync_failed_text
import com.artemchep.keyguard.res.vault_view_deletion_scheduled_at_label
import com.artemchep.keyguard.res.vault_view_expiration_scheduled_at_label
import com.artemchep.keyguard.res.visible
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardView
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toCollection
import kotlinx.coroutines.flow.toList

/** An item Send places its frozen copy before the live source. Only the public link changes on retry. */
internal class SendDetailItems(
    val content: CipherContentItems?,
    private val status: List<VaultViewItem>,
    private val payload: List<VaultViewItem>,
    private val details: List<VaultViewItem>,
    private val link: (SendPublicUrl) -> Flow<VaultViewItem>,
) {
    suspend fun items(
        contentRows: List<VaultViewItem>,
        publicUrl: SendPublicUrl,
    ): List<VaultViewItem> = buildList {
        addAll(status)
        if (contentRows.isNotEmpty()) {
            addAll(contentRows)
            add(VaultViewItem.Divider(id = "item.divider.content"))
        }
        addAll(payload)
        link(publicUrl).toCollection(this)
        addAll(details)
    }
}

internal suspend fun RememberStateFlowScope.sendViewItems(
    markdownParser: MarkdownParser,
    display: DetailDisplay,
    concealFields: Boolean,
    copy: CopyText,
    account: DAccount,
    send: DSend,
    related: SendRelated?,
    live: CipherLiveRows,
    onOpenSource: (() -> Unit)?,
    itemContentServices: CipherContentServices,
): SendDetailItems {
    val item = send.item
    val content = item?.content?.let { content ->
        sendItemContentItems(
            services = itemContentServices,
            copy = copy,
            markdownParser = markdownParser,
            display = display,
            concealFields = concealFields,
            account = account,
            related = related?.content ?: CipherRelatedItems(),
            live = live,
            sendName = send.name,
            item = item,
            content = content,
        )
    }
    val payload = flow {
        if (item != null) emitAll(sourceItems(item, related, display, onOpenSource))
        emitAll(payloadItems(send, copy))
    }.toList().transformShapes()
    val details = flow {
        emitAll(protectionItems(send))
        emitAll(infoItems(send, markdownParser, display.markdown))
        val formatter = itemContentServices.dateFormatter
        emitAll(
            detailFooterItems(
                account = account,
                accountViewRouteFactory = itemContentServices.accountViewRouteFactory,
                formatter = formatter,
                created = send.createdDate,
                revision = send.revisionDate,
            ),
        )
        send.expirationDate?.let {
            emit(detailDateLabel("expiration", Res.string.vault_view_expiration_scheduled_at_label, it, formatter))
        }
        send.deletedDate?.let {
            emit(detailDateLabel("deleted", Res.string.vault_view_deletion_scheduled_at_label, it, formatter))
        }
    }.toList().transformShapes()
    return SendDetailItems(content, statusItems(send).toList(), payload, details) { url ->
        publicLinkItems(url, display, account, copy)
    }
}

private fun RememberStateFlowScope.statusItems(send: DSend) = flow {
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
}

private fun RememberStateFlowScope.sourceItems(
    item: DSend.Item,
    related: SendRelated?,
    display: DetailDisplay,
    onOpenSource: (() -> Unit)?,
) = flow<VaultViewItem> {
    val source = related?.source
    val itemContent = item.content
    // Show the item as it is in the vault, if it is still there, or
    // else as it was copied.
    val presentation = (source ?: itemContent)
        ?.toVaultItemPresentation(
            appIcons = display.appIcons,
            websiteIcons = display.websiteIcons,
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
    if (related != null && source == null) {
        val model = VaultViewItem.Label(
            id = "item.missing",
            text = AnnotatedString(translate(Res.string.send_item_source_missing)),
        )
        emit(model)
    } else if (source != null) {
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

private fun RememberStateFlowScope.payloadItems(
    send: DSend,
    copy: CopyText,
) = flow<VaultViewItem> {
    send.text?.let {
        emit(
            sendValueItem(
                copy = copy,
                id = "text.text",
                title = translate(Res.string.text),
                send = send.name,
                value = it.text.orEmpty(),
                elevated = true,
            ),
        )
    }
    send.file?.let {
        emit(VaultViewItem.Attachment(id = "file.file", item = createAttachmentItem(attachment = it)))
    }
}

private fun RememberStateFlowScope.publicLinkItems(
    publicUrl: SendPublicUrl,
    display: DetailDisplay,
    account: DAccount,
    copy: CopyText,
) = flow<VaultViewItem> {
    emit(VaultViewItem.Section(id = "url", text = translate(Res.string.public_url)))
    val urlItem = when (publicUrl) {
        SendPublicUrl.Pending -> VaultViewItem.Label(
            id = "url.pending",
            text = AnnotatedString(translate(Res.string.loading)),
        )

        is SendPublicUrl.Failed -> VaultViewItem.Button(
            id = "url.retry",
            text = translate(Res.string.retry),
            onClick = publicUrl.retry,
        )

        is SendPublicUrl.Ready -> sendUrlItem(publicUrl, display, account, copy)
    }
    emit(urlItem)
}

private fun RememberStateFlowScope.protectionItems(send: DSend) = flow<VaultViewItem> {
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

private fun RememberStateFlowScope.infoItems(
    send: DSend,
    markdownParser: MarkdownParser,
    markdown: Boolean,
) = flow<VaultViewItem> {
    val section = VaultViewItem.Section(
        id = "iiinfo",
        text = translate(Res.string.info),
    )
    emit(section)

    val accessCount = send.accessCount
    val count = VaultViewItem.Value(
        id = "info",
        title = translate(Res.string.access_count),
        value = "$accessCount" + send.maxAccessCount?.let { " / $it" }.orEmpty(),
        leading = {
            IconBox(Icons.Outlined.KeyguardView)
        },
    )
    emit(count)

    val email = VaultViewItem.Value(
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
    emit(email)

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
}

internal suspend fun RememberStateFlowScope.sendValueItem(
    copy: CopyText,
    id: String,
    title: String,
    send: String,
    value: String,
    elevated: Boolean = false,
    leading: (@Composable RowScope.() -> Unit)? = null,
) = VaultViewItem.Value(
    id = id,
    elevation = if (elevated) 1.dp else 0.dp,
    title = title,
    value = value,
    leading = leading,
    dropdown = buildContextItems {
        section {
            this += copy.FlatItemAction(
                id = "send.value.copy",
                title = Res.string.copy.wrap(),
                value = value,
                hidden = false,
            )
        }
        section {
            presentationActions(this@sendValueItem, value, sendName = send)
        }
    },
)

private suspend fun RememberStateFlowScope.sendUrlItem(
    link: SendPublicUrl.Ready,
    display: DetailDisplay,
    account: DAccount,
    copy: CopyText,
): VaultViewItem.Uri {
    val url = link.url
    val favicon = FaviconUrl(serverId = account.accountId(), url = url)
    val image = favicon.takeIf { display.websiteIcons }
    return VaultViewItem.Uri(
        id = "url.url",
        iconSource = VaultUriIcon.Website(favicon, display.websiteIcons),
        icon = {
            FaviconIcon(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape),
                imageModel = { image },
            )
        },
        title = urlTitle(url, link.host, display.colors.disabled),
        dropdown = sendUrlDropdown(copy, url),
    )
}

private suspend fun RememberStateFlowScope.sendUrlDropdown(
    copy: CopyText,
    url: String,
) = buildContextItems {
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
            translator = this@sendUrlDropdown,
            data = url,
            disallowFormatSelection = true,
            navigate = ::navigate,
        )
        this += createShareAction(
            translator = this@sendUrlDropdown,
            text = url,
            navigate = ::navigate,
        )
    }
}
