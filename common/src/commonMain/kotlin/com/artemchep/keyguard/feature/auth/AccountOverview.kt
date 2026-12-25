package com.artemchep.keyguard.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.NativeCollectionsCard
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.component.HorizontalContextItems
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.ui.InfoNote
import com.artemchep.keyguard.ui.grid.GridCard
import com.artemchep.keyguard.ui.grid.GridCardSpacing
import com.artemchep.keyguard.ui.grid.ItemGrid
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.icons.KeyguardOrganization
import com.artemchep.keyguard.ui.theme.Dimens

/** Two cards next to each other from a 352 dp window. */
private val OverviewCellMinWidth = 156.dp

/** Keep warnings ahead of the grid and preserve the account's original permissions and click handlers. */
internal class AccountOverview(
    val notices: List<VaultViewItem>,
    val cardRows: List<List<VaultViewItem.Action>>,
    val rows: List<VaultViewItem>,
    val storage: VaultViewItem.Action? = null,
    val details: List<VaultViewItem> = emptyList(),
)

internal fun accountOverview(
    type: AccountType,
    items: List<VaultViewItem>,
): AccountOverview {
    val actions = items.filterIsInstance<VaultViewItem.Action>().associateBy { it.id }
    val cardRows = overviewCards(type, actions)
    if (cardRows.isEmpty()) return AccountOverview(emptyList(), emptyList(), items)

    val storage = actions[AccountItemIds.STORAGE]?.takeIf { type == AccountType.KEEPASS }
    val details = if (type == AccountType.NATIVE) {
        emptyList()
    } else {
        items.filter {
            when (it.id) {
                AccountItemIds.ERROR, AccountItemIds.SYNC_TIMESTAMP, AccountItemIds.EMAIL -> true
                else -> false
            }
        }
    }
    val notices = overviewNotices(type, items)
    val moved = cardRows.flatten().mapTo(mutableSetOf()) { it.id }
    details.mapTo(moved) { it.id }
    notices.mapTo(moved) { it.id }
    if (storage != null) moved += storage.id
    if (AccountItemIds.STORAGE in moved) moved += AccountItemIds.SECTION_STORAGE
    if (AccountItemIds.NATIVE_STORAGE in moved) moved += AccountItemIds.SECTION_NATIVE_STORAGE
    if (type == AccountType.KEEPASS) moved += AccountItemIds.VERSION_SERVER
    // Watchtower belongs to the same group as the remaining profile actions.
    moved += AccountItemIds.WATCHTOWER_SECTION
    moved += AccountItemIds.SECTION_NATIVE_DEVICES
    moved += AccountItemIds.SECTION_NATIVE_SHARING
    val rows = items.filterNot { it.id in moved }
    return AccountOverview(
        notices = notices.transformShapes(),
        cardRows = cardRows,
        rows = rows.filterIndexed { index, item ->
            item !is VaultViewItem.Section || (index < rows.lastIndex && rows[index + 1] !is VaultViewItem.Section)
        }.transformShapes(),
        storage = storage,
        details = details.transformShapes(),
    )
}

private fun overviewCards(
    type: AccountType,
    actions: Map<String, VaultViewItem.Action>,
): List<List<VaultViewItem.Action>> {
    // Keep each pair together even while the file statistics are loading.
    return buildList {
        add(listOfNotNull(actions[AccountItemIds.CIPHERS], actions[AccountItemIds.FOLDERS]))
        when (type) {
            AccountType.NATIVE -> add(
                listOfNotNull(
                    actions[AccountItemIds.NATIVE_DEVICES],
                    actions[AccountItemIds.NATIVE_PEOPLE] ?: actions[AccountItemIds.NATIVE_STORAGE],
                ),
            )

            AccountType.BITWARDEN -> {
                add(listOfNotNull(actions[AccountItemIds.SENDS], actions[AccountItemIds.STORAGE]))
                add(listOfNotNull(actions[AccountItemIds.ORGANIZATIONS], actions[AccountItemIds.COLLECTIONS]))
            }

            AccountType.KEEPASS -> Unit
        }
    }.filter { it.isNotEmpty() }
}

private fun overviewNotices(
    type: AccountType,
    items: List<VaultViewItem>,
): List<VaultViewItem> = if (type == AccountType.NATIVE) {
    items.takeWhile { it is VaultViewItem.Label || it is VaultViewItem.Error }
} else {
    items.filter {
        it is VaultViewItem.InactiveTotp ||
            (it is VaultViewItem.Action && it.id == AccountItemIds.AUTH_REQUESTS && (it.counter ?: 0) > 0)
    }
}

internal fun LazyListScope.accountOverview(
    data: AccountViewState.Content.Data,
    overview: AccountOverview,
) {
    data.sync?.let { sync ->
        item(key = "account_sync") {
            ProviderSyncCard(data.data, sync, overview.details)
        }
    }
    items(overview.notices, key = { it.id }) { VaultViewItem(item = it) }
    if (overview.cardRows.isNotEmpty()) {
        item(key = "account_overview") { OverviewGrid(overview.cardRows) }
    }
    data.nativeCollections?.let { collections ->
        item(key = "native_collections") {
            Column {
                NativeCollectionsCard(collections)
                Section(divider = false)
            }
        }
    }
    overview.storage?.let { storage ->
        item(key = storage.id) {
            Column(Modifier.padding(bottom = 12.dp)) { VaultViewItem(item = storage) }
        }
    }
    items(overview.rows, key = { it.id }) { AccountRow(it) }
}

@Composable
internal fun AccountRow(item: VaultViewItem) {
    when {
        item is VaultViewItem.QuickActions && item.id == AccountItemIds.EXPORTS -> HorizontalContextItems(
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            items = item.actions,
            titleMaxLines = 3,
        )

        item is VaultViewItem.Label && item.id == AccountItemIds.KEPT_HELP -> {
            InfoNote(modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)) {
                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        else -> VaultViewItem(item = item)
    }
}

@Composable
private fun OverviewGrid(cardRows: List<List<VaultViewItem.Action>>) {
    Column(
        modifier = Modifier.padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(GridCardSpacing),
    ) {
        // A grid for each row: a card alone in its row takes the full width.
        cardRows.forEach { cards ->
            ItemGrid(
                padding = PaddingValues(horizontal = Dimens.contentPadding),
                minCellWidth = OverviewCellMinWidth,
                maxColumns = cards.size,
            ) {
                cards.forEach { card -> OverviewCard(card) }
            }
        }
    }
}

@Composable
private fun OverviewCard(card: VaultViewItem.Action) {
    GridCard(onClick = card.onClick) {
        val count = card.counter
        if (count != null) {
            CountCard(card, count)
        } else {
            SummaryCard(card)
        }
    }
}

@Composable
private fun CountCard(
    card: VaultViewItem.Action,
    count: Int,
) {
    Row(
        modifier = Modifier.padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val vector = when (card.id) {
            AccountItemIds.CIPHERS -> Icons.Outlined.KeyguardCipher
            AccountItemIds.FOLDERS -> Icons.Outlined.Folder
            AccountItemIds.SENDS -> Icons.AutoMirrored.Outlined.Send
            AccountItemIds.ORGANIZATIONS -> Icons.Outlined.KeyguardOrganization
            AccountItemIds.COLLECTIONS -> Icons.Outlined.KeyguardCollection
            else -> null
        }
        if (vector != null) {
            Icon(
                imageVector = vector,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        } else {
            card.leading?.invoke(this)
        }
        Column {
            Text(count.toString(), style = MaterialTheme.typography.titleLarge)
            Text(
                text = card.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SummaryCard(card: VaultViewItem.Action) {
    Column(Modifier.padding(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            card.leading?.invoke(this)
            Spacer(Modifier.weight(1f))
            card.trailing?.invoke(this)
        }
        Spacer(Modifier.height(10.dp))
        Text(card.title, style = MaterialTheme.typography.titleMedium)
        card.text?.let { detail ->
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
