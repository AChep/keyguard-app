package com.artemchep.keyguard.feature.send.view

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentContext
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentDisplay
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentSecrecy
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherContentItems
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherTagItems
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherUriHoldersIo
import com.artemchep.keyguard.feature.home.vault.screen.content.sshBookmarkConnectableUrlsIo
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.collections
import com.artemchep.keyguard.res.folder
import com.artemchep.keyguard.res.organization
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.icons.KeyguardOrganization
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Clock

/**
 * The rows of [content], the copy of the item of an item send: what the
 * people the send is for see, shown as the item is in the vault. The copy is
 * not an item of the vault, so its rows can only be read: nothing changes an
 * item, looks one up by the ID of the copy or runs a Watchtower check, and a
 * variable that reads its value from another item shows only that item.
 */
internal fun RememberStateFlowScope.sendItemContentItems(
    services: CipherContentServices,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    copy: CopyText,
    markdownParser: MarkdownParser,
    markdown: Boolean,
    contentColor: Color,
    disabledContentColor: Color,
    concealFields: Boolean,
    appIcons: Boolean,
    websiteIcons: Boolean,
    account: DAccount,
    ciphers: List<DSecret>,
    sendName: String,
    item: DSend.Item,
    content: DSecret,
) = flow<VaultViewItem> {
    val now = Clock.System.now()
    val cipherUris = cipherUriHoldersIo(
        linkInfoExtractors = linkInfoExtractors,
        placeholderFactories = services.placeholderFactories,
        now = now,
        cipher = content,
        urlOverrides = emptyList(),
    ).attempt().bind().getOrNull().orEmpty()
    val context = CipherContentContext(
        services = services,
        copy = copy,
        sharingScope = screenScope,
        now = now,
        account = account,
        ciphers = ciphers,
        allCollections = emptyList(),
        cipherUris = cipherUris,
        sshBookmarkConnectableUrlsIo = sshBookmarkConnectableUrlsIo(
            linkInfoExtractors = linkInfoExtractors,
            cipher = content,
        ),
        display = CipherContentDisplay(
            markdownParser = markdownParser,
            markdown = markdown,
            contentColor = contentColor,
            disabledContentColor = disabledContentColor,
            appIcons = appIcons,
            websiteIcons = websiteIcons,
            keyShortcuts = false,
            idPrefix = ITEM_CONTENT_ID_PREFIX,
        ),
        secrecy = CipherContentSecrecy(
            concealFields = concealFields,
        ),
        vault = null,
    )
    emitAll(cipherContentItems(context, content, hasWiFi = false))
    emitAll(cipherTagItems(context, content.tags))
    emitAll(sendItemPlaceItems(context, sendName, item))
}

/** The names of the places the item was in, as the copy keeps them. */
private fun RememberStateFlowScope.sendItemPlaceItems(
    context: CipherContentContext,
    sendName: String,
    item: DSend.Item,
) = flow<VaultViewItem> {
    suspend fun name(
        id: String,
        title: StringResource,
        value: String?,
        icon: ImageVector,
    ) {
        if (value.isNullOrEmpty()) return
        val model = create(
            copy = context.copy,
            id = context.display.id(id),
            title = translate(title),
            send = sendName,
            value = value,
            leading = {
                IconBox(icon)
            },
        )
        emit(model)
    }
    name("organization", Res.string.organization, item.organizationName, Icons.Outlined.KeyguardOrganization)
    name("folder", Res.string.folder, item.folderName, Icons.Outlined.Folder)
    name(
        id = "collections",
        title = Res.string.collections,
        value = item.collectionNames
            .takeIf { it.isNotEmpty() }
            ?.joinToString(),
        icon = Icons.Outlined.KeyguardCollection,
    )
}

private const val ITEM_CONTENT_ID_PREFIX = "item.content."
