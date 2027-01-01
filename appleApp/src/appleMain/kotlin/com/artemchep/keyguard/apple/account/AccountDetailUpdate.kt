package com.artemchep.keyguard.apple.account

import androidx.compose.ui.text.AnnotatedString
import com.artemchep.keyguard.apple.model.DetailReveals
import com.artemchep.keyguard.apple.model.VaultActionSnapshot
import com.artemchep.keyguard.apple.model.buildVaultItemSnapshots
import com.artemchep.keyguard.apple.model.detailSnapshots
import com.artemchep.keyguard.apple.model.toHeaderActionSnapshots
import com.artemchep.keyguard.feature.auth.AccountSyncState
import com.artemchep.keyguard.feature.auth.AccountViewState
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_action_show_title
import com.artemchep.keyguard.res.ready_status_beta_text
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.flow.Flow

internal class AccountDetailUpdate(
    val snapshot: AccountDetailSnapshot,
    val handlers: Map<String, () -> Unit>,
)

internal fun Flow<AccountViewState>.accountDetailSnapshots(leContext: LeContext) = detailSnapshots(
    version = { (it.content as? AccountViewState.Content.Data)?.version },
    rows = { (it.content as? AccountViewState.Content.Data)?.items.orEmpty() },
) { state, reveals ->
    val handlers = LinkedHashMap<String, () -> Unit>()
    val snapshot = buildAccountDetailSnapshot(state, leContext, handlers, reveals)
    AccountDetailUpdate(snapshot, handlers)
}

private suspend fun AccountViewState.Content.Data.detailItems(leContext: LeContext): List<VaultViewItem> {
    if (!data.type.beta) return itemsWithName
    val text = textResource(Res.string.ready_status_beta_text, leContext)
    return itemsWithName + VaultViewItem.Label("account.beta", text = AnnotatedString(text))
}

internal fun AccountViewState.Content.Data.accountMenuActions(): List<FlatItemAction> = actions.mapNotNull { action ->
    if (action !is FlatItemAction || action.onClick == null) return@mapNotNull null
    // Native menus do not consistently expose the checkmark to accessibility.
    if (action.id == "account.hideProfile" && action.selected) {
        action.copy(title = Res.string.account_action_show_title.wrap())
    } else {
        action
    }
}

private suspend fun buildAccountDetailSnapshot(
    state: AccountViewState,
    leContext: LeContext,
    actionHandlers: LinkedHashMap<String, () -> Unit>,
    reveals: DetailReveals,
): AccountDetailSnapshot = when (val content = state.content) {
    is AccountViewState.Content.Data -> {
        val data = content.data
        val items = buildVaultItemSnapshots(
            items = content.detailItems(leContext),
            leContext = leContext,
            actionHandlers = actionHandlers,
            reveals = reveals,
        )

        val headerActions = content.accountMenuActions().toHeaderActionSnapshots("account", leContext, actionHandlers)

        // Swift renders each available destination as a header button.
        val openWebVaultActionId = content.onOpenWebVault?.let {
            actionHandlers["account:openWebVault"] = it
            "account:openWebVault"
        }
        val openLocalVaultActionId = content.onOpenLocalVault?.let {
            actionHandlers["account:openLocalVault"] = it
            "account:openLocalVault"
        }

        AccountDetailSnapshot(
            loaded = true,
            notFound = false,
            syncing = content.sync?.status == AccountSyncState.Status.Syncing,
            title = content.accountName?.value ?: data.username?.takeIf { it.isNotBlank() } ?: data.host,
            host = data.host,
            email = data.username,
            accountType = data.type.name,
            openWebVaultActionId = openWebVaultActionId,
            openLocalVaultActionId = openLocalVaultActionId,
            items = items,
            actions = headerActions,
            primaryAction = buildAccountPrimaryActionSnapshot(content.primaryAction, actionHandlers),
        )
    }

    is AccountViewState.Content.NotFound ->
        AccountDetailSnapshot.empty.copy(notFound = true)

    is AccountViewState.Content.Skeleton ->
        AccountDetailSnapshot.empty
}

private fun buildAccountPrimaryActionSnapshot(
    primary: AccountViewState.Content.Data.PrimaryAction?,
    actionHandlers: MutableMap<String, () -> Unit>,
): VaultActionSnapshot? {
    val onClick = primary?.onClick ?: return null
    val actionId = "account:primary"
    actionHandlers[actionId] = onClick
    return VaultActionSnapshot(id = actionId, title = primary.text, isCopy = false)
}
