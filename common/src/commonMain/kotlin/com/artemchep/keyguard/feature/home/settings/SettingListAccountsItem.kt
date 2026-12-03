package com.artemchep.keyguard.feature.home.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.settings.accounts.component.AccountItemAvatar
import com.artemchep.keyguard.feature.home.settings.accounts.component.accountItemBackgroundColor
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountItem
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.expressiveInnerCornerSize
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_main_add_account_title
import com.artemchep.keyguard.res.empty_value
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource

/**
 * The accounts block: a grid of account cells followed by the Add account cell.
 * The cells of a short last row stretch to fill it. Each account cell and the Add
 * account cell get the [rowModifier] of their key: `<item id>:<account id>` and
 * `<item id>:add`.
 */
@Composable
fun SettingListAccountsItem(
    item: SettingsAccountsItem,
    rowModifier: @Composable (String) -> Modifier = { Modifier },
) {
    val data by item.state
    val accounts = data.items.filterIsInstance<AccountItem.Item>()
    // The last cell, null, is the Add account cell.
    val rows = (accounts + null).chunked(ACCOUNT_GRID_COLUMNS)
    Column(
        modifier = Modifier
            .padding(
                start = Dimens.contentPadding,
                end = Dimens.contentPadding,
                top = 1.dp,
                bottom = 2.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(ACCOUNT_GRID_SPACING),
    ) {
        rows.forEachIndexed { rowIndex, row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ACCOUNT_GRID_SPACING),
            ) {
                row.forEachIndexed { columnIndex, accountItem ->
                    val shape = accountGridCellShape(
                        row = rowIndex,
                        column = columnIndex,
                        rowCount = rows.size,
                        columnCount = row.size,
                    )
                    val cellModifier = Modifier
                        .weight(1f)
                    if (accountItem != null) {
                        SettingListAccountCell(
                            modifier = cellModifier
                                .then(rowModifier("${item.id}:${accountItem.id}")),
                            accountItem = accountItem,
                            shape = shape,
                        )
                    } else {
                        SettingListAddAccountCell(
                            modifier = cellModifier
                                .then(rowModifier("${item.id}:add")),
                            options = data.addNewAccountOptions,
                            shape = shape,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingListAccountCell(
    modifier: Modifier,
    accountItem: AccountItem.Item,
    shape: Shape,
) {
    FlatItemLayoutExpressive(
        modifier = modifier,
        backgroundColor = accountItemBackgroundColor(accountItem),
        padding = accountGridCellMargin,
        shape = shape,
        contentPadding = accountGridCellPadding,
        leadingSpacing = ACCOUNT_GRID_LEADING_SPACING,
        rowModifier = if (accountItem.selecting) {
            Modifier
                .semantics {
                    selected = accountItem.isSelected
                }
        } else {
            Modifier
        },
        leading = {
            // Selecting replaces the check box of a row.
            AccountItemAvatar(
                item = accountItem,
                checked = accountItem.selecting && accountItem.isSelected,
            )
        },
        trailing = when {
            accountItem.error -> {
                // composable
                {
                    Icon(
                        modifier = Modifier
                            .size(20.dp),
                        imageVector = Icons.Outlined.ErrorOutline,
                        tint = MaterialTheme.colorScheme.error,
                        contentDescription = null,
                    )
                }
            }

            accountItem.syncing -> {
                // composable
                {
                    KeyguardLoadingIndicator(
                        modifier = Modifier
                            .size(20.dp),
                        contained = true,
                    )
                }
            }

            else -> null
        },
        content = {
            SettingListAccountText(accountItem)
        },
        onClick = accountItem.onClick,
        onLongClick = accountItem.onLongClick,
    )
}

@Composable
private fun ColumnScope.SettingListAccountText(
    accountItem: AccountItem.Item,
) {
    FlatItemTextContent(
        title = {
            if (accountItem.title != null) {
                AccountCellTitle(accountItem.title)
            } else {
                AccountCellTitle(
                    text = AnnotatedString(stringResource(Res.string.empty_value)),
                    color = LocalContentColor.current
                        .combineAlpha(DisabledEmphasisAlpha),
                )
            }
        },
        text = accountItem.text
            ?.takeIf { it.isNotEmpty() }
            ?.let {
                // composable
                {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                    )
                }
            },
    )
}

@Composable
private fun SettingListAddAccountCell(
    modifier: Modifier,
    options: List<ContextItem>,
    shape: Shape,
) {
    FlatDropdownSimpleExpressive(
        modifier = modifier,
        padding = accountGridCellMargin,
        shape = shape,
        contentPadding = accountGridCellPadding,
        leadingSpacing = ACCOUNT_GRID_LEADING_SPACING,
        leading = {
            Avatar {
                Icon(
                    modifier = Modifier
                        .align(Alignment.Center),
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                )
            }
        },
        content = {
            FlatItemTextContent(
                title = {
                    AccountCellTitle(
                        text = AnnotatedString(stringResource(Res.string.account_main_add_account_title)),
                    )
                },
            )
        },
        dropdown = options,
    )
}

@Composable
private fun AccountCellTitle(
    text: AnnotatedString,
    color: Color = Color.Unspecified,
) {
    Text(
        text = text,
        color = color,
        style = MaterialTheme.typography.titleSmall,
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
    )
}

/**
 * The shape of a cell of the account grid: the outer corners of
 * the grid are large, the inner ones are small.
 */
@Composable
private fun accountGridCellShape(
    row: Int,
    column: Int,
    rowCount: Int,
    columnCount: Int,
): Shape {
    val outer = MaterialTheme.shapes.large
    if (!LocalExpressive.current) {
        return outer
    }
    val inner = expressiveInnerCornerSize
    val top = row == 0
    val bottom = row == rowCount - 1
    val start = column == 0
    val end = column == columnCount - 1
    return outer.copy(
        topStart = if (top && start) outer.topStart else inner,
        topEnd = if (top && end) outer.topEnd else inner,
        bottomStart = if (bottom && start) outer.bottomStart else inner,
        bottomEnd = if (bottom && end) outer.bottomEnd else inner,
    )
}

private const val ACCOUNT_GRID_COLUMNS = 2

// Matches the gap between the rows of a group.
private val ACCOUNT_GRID_SPACING = 3.dp

private val ACCOUNT_GRID_LEADING_SPACING = 12.dp

// The grid spaces the cells itself.
private val accountGridCellMargin = PaddingValues(0.dp)

private val accountGridCellPadding = PaddingValues(
    horizontal = 12.dp,
    vertical = 10.dp,
)
