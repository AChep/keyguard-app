package com.artemchep.keyguard.feature.auth.storage

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.provider.bitwarden.usecase.AccountStorage
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.KeyguardSegment
import com.artemchep.keyguard.ui.KeyguardSegmentedBarCompact
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.expandCollapse
import com.artemchep.keyguard.ui.grid.GridCard
import com.artemchep.keyguard.ui.grid.ItemGrid
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.warning
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AccountStorageScreen(route: AccountStorageRoute) {
    var expanded by rememberSaveable(route) { mutableStateOf(false) }
    AccountStorageContent(
        state = produceAccountStorageState(route).getOrNull(),
        expanded = expanded,
        onToggle = { expanded = !expanded },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountStorageContent(
    state: AccountStorageState?,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(Res.string.storage_title)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        if (state == null) {
            skeletonItems()
            return@ScaffoldLazyColumn
        }
        item("summary") { StorageLayout { stacked -> FileSummary(state, stacked) } }
        item("secondary") { SecondaryGrid(state) }
        if (state.largest.isNotEmpty()) {
            item("largest") {
                Spacer(Modifier.height(8.dp))
                ChartHeading(expanded, onToggle)
            }
            if (expanded) {
                itemGroup(state.largest) { file ->
                    StorageLayout { stacked -> FileBar(file, stacked) }
                }
            }
        }
    }
}

@Composable
private fun StorageLayout(content: @Composable (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = maxWidth - Dimens.contentPadding * 2
        content(available < 320.dp * LocalDensity.current.fontScale)
    }
}

@Composable
private fun FileSummary(state: AccountStorageState, stacked: Boolean) {
    FlatSurfaceExpressive(elevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp)) {
            Column(Modifier.padding(horizontal = Dimens.contentPadding)) {
                Text(
                    stringResource(state.type.storageTitle),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(state.total, style = MaterialTheme.typography.headlineSmall)
                if (state.parts.any { it.bytes > 0 }) {
                    Spacer(Modifier.height(12.dp))
                    AccountStorageBar(
                        state.parts,
                        modifier = Modifier.fillMaxWidth().height(12.dp).clearAndSetSemantics { },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            state.parts.forEach { part ->
                StorageRow(
                    title = stringResource(Res.string.account_storage_detail, part.title, part.count.toString()),
                    size = part.size,
                    stacked = stacked,
                    dot = part.kind.color(),
                    onClick = part.onClick,
                )
            }
        }
    }
}

@Composable
private fun SecondaryGrid(state: AccountStorageState) {
    val cells = state.organizations.map { org ->
        org.copy(
            title = stringResource(Res.string.account_storage_organization),
            subtitle = stringResource(Res.string.account_storage_detail, org.title, org.subtitle),
        )
    } + listOfNotNull(state.database, state.offline)
    if (cells.isEmpty()) return
    ItemGrid(
        // The same space to the surface above as between the cells.
        padding = PaddingValues(horizontal = Dimens.contentPadding, vertical = 6.dp),
        minCellWidth = StorageCellMinWidth,
        // A single cell takes the whole width.
        maxColumns = cells.size.coerceAtMost(2),
    ) {
        cells.forEach { cell ->
            GridCard(onClick = cell.onClick) {
                StorageCell(cell)
            }
        }
    }
}

@Composable
private fun StorageCell(cell: AccountStorageState.Row) {
    Column(Modifier.padding(horizontal = Dimens.contentPadding, vertical = 14.dp)) {
        Text(cell.title, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(cell.size, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (cell.onClick != null) ChevronIcon(Modifier.size(18.dp))
        }
        Text(
            cell.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val storageLeadingWidth = 20.dp

/** Two cells next to each other from a 352 dp window. */
private val StorageCellMinWidth = 156.dp

@Composable
private fun StorageRow(
    title: String,
    size: String,
    stacked: Boolean,
    dot: Color,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier.semantics(mergeDescendants = true) {}
                },
            )
            .heightIn(min = if (onClick != null) 48.dp else 36.dp)
            .padding(horizontal = Dimens.contentPadding, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(storageLeadingWidth)) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (stacked) Text(size, style = MaterialTheme.typography.titleSmall)
        }
        if (!stacked) {
            Spacer(Modifier.width(8.dp))
            Text(size, style = MaterialTheme.typography.titleSmall)
        }
        if (onClick != null) ChevronIcon(Modifier.size(20.dp))
    }
}

@Composable
private fun ChartHeading(expanded: Boolean, onToggle: () -> Unit) {
    FlatItemSimpleExpressive(
        rowModifier = Modifier.semantics { expandCollapse(expanded, onToggle) },
        title = {
            Text(
                stringResource(Res.string.account_storage_largest),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        trailing = {
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        onClick = onToggle,
    )
}

@Composable
private fun FileBar(file: AccountStorageState.LargestFile, stacked: Boolean) {
    FlatItemLayoutExpressive(
        onClick = file.onClick,
        trailing = { ChevronIcon() },
        content = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(storageLeadingWidth)) {
                    val icon = when (file.kind) {
                        AccountStorage.Kind.Attachment -> Icons.Outlined.AttachFile
                        AccountStorage.Kind.Trash -> Icons.Outlined.DeleteOutline
                        AccountStorage.Kind.Send -> Icons.AutoMirrored.Outlined.Send
                    }
                    Icon(
                        icon,
                        contentDescription = file.category,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    file.title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!stacked) {
                    Spacer(Modifier.width(12.dp))
                    Text(file.size, style = MaterialTheme.typography.titleSmall)
                }
            }
            if (stacked) {
                Text(
                    file.size,
                    Modifier.padding(start = storageLeadingWidth),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(file.fraction)
                        .fillMaxHeight()
                        .background(file.kind.color(), CircleShape),
                )
            }
        },
    )
}

@Composable
internal fun AccountStorageBar(
    parts: List<AccountStorageState.Part>,
    modifier: Modifier = Modifier,
) {
    val segments = parts.map { part ->
        KeyguardSegment(
            value = part.bytes.toFloat(),
            color = part.kind.color(),
            label = part.title,
            valueText = part.size,
        )
    }
    KeyguardSegmentedBarCompact(segments, modifier)
}

@Composable
private fun AccountStorage.Kind.color(): Color = when (this) {
    AccountStorage.Kind.Attachment -> MaterialTheme.colorScheme.primary
    AccountStorage.Kind.Trash -> MaterialTheme.colorScheme.warning
    AccountStorage.Kind.Send -> MaterialTheme.colorScheme.tertiary
}
