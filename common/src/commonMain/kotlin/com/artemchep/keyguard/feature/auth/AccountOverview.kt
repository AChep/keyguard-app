package com.artemchep.keyguard.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.NativeCollectionsCard
import com.artemchep.keyguard.feature.detail.detailRow
import com.artemchep.keyguard.feature.detail.detailRows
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
import com.artemchep.keyguard.ui.grid.gridColumnCount
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.icons.KeyguardOrganization
import com.artemchep.keyguard.ui.theme.Dimens

/** Two cards next to each other from a 352 dp window. */
private val OverviewCellMinWidth = 156.dp
private val OverviewSummaryMinWidth = 240.dp
private const val OVERVIEW_MAX_COLUMNS = 3

/** Keep warnings ahead of the grid and preserve the account's original permissions and click handlers. */
internal class AccountOverview(
    val notices: List<VaultViewItem>,
    val cardRows: List<List<VaultViewItem.Action>>,
    val rows: List<VaultViewItem>,
    val email: VaultViewItem.Value? = null,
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
    val email = items.firstOrNull { it.id == AccountItemIds.EMAIL } as? VaultViewItem.Value
    val details = if (type == AccountType.NATIVE) {
        emptyList()
    } else {
        items.filter { it.id == AccountItemIds.ERROR || it.id == AccountItemIds.SYNC_TIMESTAMP }
    }
    val notices = overviewNotices(type, items)
    val moved = (cardRows.flatten() + details + notices + listOfNotNull(email, storage))
        .mapTo(mutableSetOf()) { it.id }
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
        email = email?.let { if (it.shapeState == ShapeState.ALL) it else it.withShape(ShapeState.ALL) },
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
            val duplicate = sync.subtitle != null &&
                (sync.subtitle == overview.email?.value || sync.subtitle == data.headerName)
            val status = if (duplicate) sync.copy(subtitle = null) else sync
            ProviderSyncCard(data.data, status, overview.details)
        }
    }
    detailRows(overview.notices, data.version) { VaultViewItem(item = it) }
    if (overview.notices.isNotEmpty()) {
        item(key = "account_notices_spacing") { Spacer(Modifier.height(GridCardSpacing)) }
    }
    overview.email?.let { email ->
        detailRow(email, data.version) {
            VaultViewItem(modifier = Modifier.padding(bottom = GridCardSpacing), item = it)
        }
    }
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
        detailRow(storage, data.version) {
            Column(Modifier.padding(bottom = 12.dp)) { VaultViewItem(item = it) }
        }
    }
    detailRows(overview.rows, data.version) { AccountRow(it) }
}

@Composable
internal fun AccountRow(item: VaultViewItem) {
    when {
        item is VaultViewItem.QuickActions && item.id == AccountItemIds.EXPORTS -> HorizontalContextItems(
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            items = item.actions,
            colors = ButtonDefaults.filledTonalButtonColors(),
            elevation = null,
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
    // Three complete pairs also fit as two rows of three on larger screens.
    val rows = if (cardRows.size == OVERVIEW_MAX_COLUMNS && cardRows.all { it.size == 2 }) {
        listOf(cardRows.flatten())
    } else {
        cardRows
    }
    BoxWithConstraints(Modifier.padding(bottom = 12.dp)) {
        val density = LocalDensity.current
        val padding = Dimens.contentPadding
        val available = constraints.maxWidth - with(density) { padding.roundToPx() } * 2
        val gap = with(density) { GridCardSpacing.roundToPx() }
        Column(verticalArrangement = Arrangement.spacedBy(GridCardSpacing)) {
            rows.forEach { cards ->
                // The native summaries include device names, avatars and connection details.
                val detailed = cards.any { it.id == AccountItemIds.NATIVE_DEVICES }
                val minimum = if (detailed) OverviewSummaryMinWidth else OverviewCellMinWidth
                val single = cards.size == 1 || density.gridColumnCount(available, gap, minimum) == 1
                ItemGrid(
                    padding = PaddingValues(horizontal = padding),
                    minCellWidth = minimum,
                    maxColumns = cards.size.coerceAtMost(OVERVIEW_MAX_COLUMNS),
                ) {
                    cards.forEach { card -> OverviewCard(card, single) }
                }
            }
        }
    }
}

@Composable
private fun overviewIcon(id: String): ImageVector? {
    // At large text sizes the initials and overflow count outgrow the decorative avatars.
    val largeText = LocalDensity.current.fontScale >= 1.5f
    return when (id) {
        AccountItemIds.CIPHERS -> Icons.Outlined.KeyguardCipher
        AccountItemIds.FOLDERS -> Icons.Outlined.Folder
        AccountItemIds.STORAGE -> Icons.Outlined.AttachFile
        AccountItemIds.NATIVE_STORAGE -> Icons.Outlined.Storage
        AccountItemIds.NATIVE_DEVICES -> Icons.Outlined.Devices.takeIf { largeText }
        AccountItemIds.NATIVE_PEOPLE -> Icons.Outlined.People.takeIf { largeText }
        AccountItemIds.SENDS -> Icons.AutoMirrored.Outlined.Send
        AccountItemIds.ORGANIZATIONS -> Icons.Outlined.KeyguardOrganization
        AccountItemIds.COLLECTIONS -> Icons.Outlined.KeyguardCollection
        else -> null
    }
}

@Composable
private fun OverviewCard(
    card: VaultViewItem.Action,
    single: Boolean,
) {
    val icon = overviewIcon(card.id)
    GridCard(onClick = card.onClick) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) {
                    Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                } else {
                    card.leading?.invoke(this)
                }
                if (single) {
                    Text(
                        text = card.title,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                        style = MaterialTheme.typography.titleSmall,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                val count = card.counter
                if (count != null) {
                    Text(
                        text = count.toString(),
                        style = if (single) {
                            MaterialTheme.typography.titleMedium
                        } else {
                            MaterialTheme.typography.titleLarge
                        },
                    )
                } else {
                    card.trailing?.invoke(this)
                }
            }
            if (!single) {
                Text(
                    modifier = Modifier.padding(top = 6.dp),
                    text = card.title,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            card.text?.let { detail ->
                Text(
                    modifier = if (single) Modifier.padding(top = 4.dp) else Modifier,
                    text = detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
