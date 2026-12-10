package com.artemchep.keyguard.feature.home.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.settings.accounts.component.AccountItemAvatar
import com.artemchep.keyguard.feature.home.settings.accounts.component.accountItemBackgroundColor
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountItem
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_main_add_account_title
import com.artemchep.keyguard.res.empty_value
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.grid.GridCard
import com.artemchep.keyguard.ui.grid.GridCardContent
import com.artemchep.keyguard.ui.grid.GridCardMinCellWidth
import com.artemchep.keyguard.ui.grid.GridCardSpacing
import com.artemchep.keyguard.ui.grid.calculateSimpleGridLayoutColumnsCount
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource

/**
 * The accounts block: a grid of account cards, or the Add account row
 * if there are no accounts. Each account card and the Add account row get the [rowModifier]
 * of their key: `<item id>:<account id>` and `<item id>:add`.
 */
@Composable
fun SettingListAccountsItem(
    item: SettingsAccountsItem,
    rowModifier: @Composable (String) -> Modifier = { Modifier },
) {
    val data by item.state
    val accounts = data.items.filterIsInstance<AccountItem.Item>()
    Column {
        if (accounts.isNotEmpty()) {
            SettingListAccountGrid(
                modifier = Modifier
                    .fillMaxWidth()
                    // The same outer padding as a row of a group, so
                    // the gap to the next section matches the others.
                    .padding(
                        start = Dimens.contentPadding,
                        end = Dimens.contentPadding,
                        top = 1.dp,
                        bottom = 2.dp,
                    ),
                accounts = accounts,
                cardModifier = { accountItem ->
                    rowModifier("${item.id}:${accountItem.id}")
                },
            )
        }
        // With accounts added, the toolbar has the Add account button.
        if (accounts.isEmpty() && !data.isLoading) {
            SettingListAddAccountItem(
                modifier = rowModifier("${item.id}:add"),
                options = data.addNewAccountOptions,
            )
        }
    }
}

/**
 * The account cards in rows of equal height cells. Unlike the shared
 * grid layout, it has no spacing after the last row.
 */
@Composable
private fun SettingListAccountGrid(
    modifier: Modifier,
    accounts: List<AccountItem.Item>,
    cardModifier: @Composable (AccountItem.Item) -> Modifier,
) {
    BoxWithConstraints(
        modifier = modifier,
    ) {
        val columns = calculateSimpleGridLayoutColumnsCount(
            maxWidth = maxWidth,
            minCellWidth = GridCardMinCellWidth,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(GridCardSpacing),
        ) {
            accounts.chunked(columns).forEach { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(GridCardSpacing),
                ) {
                    row.forEach { accountItem ->
                        SettingListAccountCard(
                            modifier = cardModifier(accountItem)
                                .weight(1f)
                                .fillMaxHeight(),
                            accountItem = accountItem,
                        )
                    }
                    // Keep the cells of a short last row
                    // the same width as the others.
                    repeat(columns - row.size) {
                        Spacer(
                            modifier = Modifier
                                .weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingListAccountCard(
    modifier: Modifier,
    accountItem: AccountItem.Item,
) {
    GridCard(
        modifier = modifier
            .heightIn(min = ACCOUNT_CARD_MIN_HEIGHT)
            .then(
                if (accountItem.selecting) {
                    Modifier
                        .semantics {
                            selected = accountItem.isSelected
                        }
                } else {
                    Modifier
                },
            ),
        backgroundColor = accountItemBackgroundColor(accountItem),
        onClick = accountItem.onClick,
        onLongClick = accountItem.onLongClick,
    ) {
        SettingListAccountCardContent(accountItem)
    }
}

@Composable
private fun SettingListAccountCardContent(
    accountItem: AccountItem.Item,
) {
    GridCardContent(
        leading = {
            // Selecting replaces the check box of a row.
            AccountItemAvatar(
                item = accountItem,
                checked = accountItem.selecting && accountItem.isSelected,
            )
        },
        trailing = {
            SettingListAccountStatus(accountItem)
        },
    ) {
        SettingListAccountText(accountItem)
    }
}

@Composable
private fun SettingListAccountStatus(
    accountItem: AccountItem.Item,
) {
    when {
        accountItem.error -> {
            Icon(
                modifier = Modifier
                    .size(20.dp),
                imageVector = Icons.Outlined.ErrorOutline,
                tint = MaterialTheme.colorScheme.error,
                contentDescription = null,
            )
        }

        accountItem.syncing -> {
            KeyguardLoadingIndicator(
                modifier = Modifier
                    .size(20.dp),
                contained = true,
            )
        }
    }
}

@Composable
private fun SettingListAccountText(
    accountItem: AccountItem.Item,
) {
    val contentColor = LocalContentColor.current
    if (accountItem.title != null) {
        Text(
            text = accountItem.title,
            style = MaterialTheme.typography.titleSmall,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
        )
    } else {
        Text(
            text = stringResource(Res.string.empty_value),
            color = contentColor
                .combineAlpha(DisabledEmphasisAlpha),
            style = MaterialTheme.typography.titleSmall,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
        )
    }
    val text = accountItem.text
    if (!text.isNullOrEmpty()) {
        Text(
            text = text,
            color = contentColor
                .combineAlpha(MediumEmphasisAlpha),
            style = MaterialTheme.typography.bodySmall,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
        )
    }
}

/**
 * The Add account row: looks like a settings category, but its
 * icon has no colored tile. Opens the account types menu.
 */
@Composable
private fun SettingListAddAccountItem(
    modifier: Modifier,
    options: List<ContextItem>,
) {
    FlatDropdownSimpleExpressive(
        modifier = modifier,
        leading = {
            Box(
                modifier = Modifier
                    .size(SettingsTileSize),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                )
            }
        },
        content = {
            FlatItemTextContent(
                title = {
                    Text(
                        text = stringResource(Res.string.account_main_add_account_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
            )
        },
        dropdown = options,
    )
}

/**
 * The Add account toolbar button, shown once there are accounts.
 * Opens the account types menu.
 */
@Composable
fun SettingListAddAccountIconButton(
    modifier: Modifier,
    options: List<ContextItem>,
) {
    var expanded by remember { mutableStateOf(false) }
    IconButton(
        modifier = modifier,
        enabled = options.isNotEmpty(),
        onClick = {
            expanded = true
        },
    ) {
        Icon(
            imageVector = Icons.Outlined.Add,
            contentDescription = stringResource(Res.string.account_main_add_account_title),
        )
        KeyguardDropdownMenu(
            expanded = expanded,
            onDismissRequest = {
                expanded = false
            },
        ) {
            options.forEach { action ->
                DropdownMenuItemFlat(
                    action = action,
                )
            }
        }
    }
}

private val ACCOUNT_CARD_MIN_HEIGHT = 104.dp
