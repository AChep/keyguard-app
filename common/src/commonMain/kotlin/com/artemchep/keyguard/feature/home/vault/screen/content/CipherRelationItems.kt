package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextDecoration
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.auth.AccountViewRouteFactory
import com.artemchep.keyguard.feature.home.vault.by
import com.artemchep.keyguard.feature.home.vault.link.resolveCipherRelations
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRouteFactory
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemPresentation
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.cipher_links_incoming_title
import com.artemchep.keyguard.res.cipher_links_outgoing_title
import com.artemchep.keyguard.res.tag
import com.artemchep.keyguard.res.tags
import com.artemchep.keyguard.res.vault_view_saved_to_account_name_label
import com.artemchep.keyguard.res.vault_view_saved_to_label
import com.artemchep.keyguard.ui.text.annotate
import kotlinx.coroutines.flow.flow

/** The account that owns a vault item or Send. */
internal suspend fun RememberStateFlowScope.savedToAccountLabel(
    account: DAccount,
    accountViewRouteFactory: AccountViewRouteFactory,
): VaultViewItem.Label {
    val link = SpanStyle(textDecoration = TextDecoration.Underline)
    val text = if (account.username != null) {
        annotate(
            Res.string.vault_view_saved_to_label,
            account.username to link,
            account.host to link,
        )
    } else {
        annotate(Res.string.vault_view_saved_to_account_name_label, account.host to link)
    }
    return VaultViewItem.Label(
        id = "account",
        text = text,
        onClick = {
            val route = accountViewRouteFactory.create(account.id)
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )
}

/** The tags of an item. Selecting one opens the vault filtered by it. */
internal fun RememberStateFlowScope.cipherTagItems(
    context: CipherContentContext,
    tags: List<String>,
) = flow<VaultViewItem> {
    if (tags.isEmpty()) {
        return@flow
    }
    val section = createSection(
        id = context.display.id("tags"),
        count = tags.size,
        one = Res.string.tag,
        many = Res.string.tags,
    )
    emit(section)

    val f = VaultViewItem.Tags(
        id = context.display.id("tag.0"),
        tags = tags,
        onClick = { tag ->
            action {
                val route = context.services.vaultRouteFactory.by(
                    tag = tag,
                )
                val intent = NavigationIntent.NavigateToRoute(route)
                navigate(intent)
            }
        },
    )
    emit(f)
}

/** The items that [cipher] links to, then the items that link to it. */
internal fun RememberStateFlowScope.cipherRelationItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    val display = context.display
    val cipherRelations = resolveCipherRelations(
        cipher = cipher,
        ciphers = context.ciphers,
    )
    if (cipherRelations.outgoingTargets.isNotEmpty()) {
        emit(
            VaultViewItem.Section(
                id = display.id("cipher_links.outgoing"),
                text = translate(Res.string.cipher_links_outgoing_title),
            ),
        )
        cipherRelations.outgoingTargets.forEachIndexed { index, target ->
            // A target that can not be resolved has nothing to show.
            target ?: return@forEachIndexed
            val item = createRelationItem(
                context = context,
                id = display.id("cipher_links.outgoing.$index"),
                target = target,
            )
            emit(item)
        }
    }
    if (cipherRelations.incomingSources.isNotEmpty()) {
        emit(
            VaultViewItem.Section(
                id = display.id("cipher_links.incoming"),
                text = translate(Res.string.cipher_links_incoming_title),
            ),
        )
        cipherRelations.incomingSources.forEach { source ->
            val item = createRelationItem(
                context = context,
                id = display.id("cipher_links.incoming.${source.id}"),
                target = source,
            )
            emit(item)
        }
    }
}

/** A link to the [target] item, which opens it. */
private fun RememberStateFlowScope.createRelationItem(
    context: CipherContentContext,
    id: String,
    target: DSecret,
): VaultViewItem.Link {
    val vaultViewRouteFactory = context.services.vaultViewRouteFactory
    return VaultViewItem.Link(
        id = id,
        presentation = target.toVaultItemPresentation(
            appIcons = context.display.appIcons,
            websiteIcons = context.display.websiteIcons,
        ),
        onClick = {
            navigateToCipher(vaultViewRouteFactory, target)
        },
    )
}

/** Opens the view of the [cipher]. */
internal fun RememberStateFlowScope.navigateToCipher(
    vaultViewRouteFactory: VaultViewRouteFactory,
    cipher: DSecret,
) {
    val route = vaultViewRouteFactory.create(
        itemId = cipher.id,
        accountId = cipher.accountId,
    )
    navigate(NavigationIntent.NavigateToRoute(route))
}
