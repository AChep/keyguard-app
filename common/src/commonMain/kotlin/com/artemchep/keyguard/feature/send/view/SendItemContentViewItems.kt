package com.artemchep.keyguard.feature.send.view

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.detail.DetailDisplay
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentContext
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentItems
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentSecrecy
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherLiveRows
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherRelatedItems
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherContentItems
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherTagItems
import com.artemchep.keyguard.feature.home.vault.screen.content.forContent
import com.artemchep.keyguard.feature.home.vault.screen.content.parseGpgKeyInfo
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
internal suspend fun RememberStateFlowScope.sendItemContentItems(
    services: CipherContentServices,
    copy: CopyText,
    markdownParser: MarkdownParser,
    display: DetailDisplay,
    concealFields: Boolean,
    account: DAccount,
    related: CipherRelatedItems,
    live: CipherLiveRows,
    sendName: String,
    item: DSend.Item,
    content: DSecret,
): CipherContentItems {
    val context = CipherContentContext(
        services = services,
        copy = copy,
        dragScope = screenScope,
        live = live,
        now = Clock.System.now(),
        account = account,
        related = related,
        gpgKeyInfo = content.parseGpgKeyInfo(services.gpgPublicKeyParser),
        display = display.forContent(
            markdownParser = markdownParser,
            keyShortcuts = false,
            idPrefix = ITEM_CONTENT_ID_PREFIX,
        ),
        secrecy = CipherContentSecrecy(
            concealFields = concealFields,
        ),
        vault = null,
    )
    return cipherContentItems(
        context = context,
        cipher = content,
        hasWiFi = false,
        trailing = flow {
            emitAll(cipherTagItems(context, content.tags))
            emitAll(sendItemPlaceItems(context, sendName, item))
        },
    )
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
        val model = sendValueItem(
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
