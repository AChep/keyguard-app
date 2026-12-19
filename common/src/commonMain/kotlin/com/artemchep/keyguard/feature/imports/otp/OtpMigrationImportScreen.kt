package com.artemchep.keyguard.feature.imports.otp

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.imports.ImportNoteRow
import com.artemchep.keyguard.feature.qr.rememberScanQrActions
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AnimatedTotalCounterBadge
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.KeyguardTwoFa
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.warning
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtpMigrationImportScreen(
    args: OtpMigrationImportRoute.Args,
) {
    val state = produceOtpMigrationImportState(
        args = args,
    )
    val scrollBehavior = ToolbarBehavior.behavior()
    val sources = rememberOtpMigrationSources(
        onScanned = state.onScanned,
        onPasteLink = state.onPasteLink,
    )
    val fabState = if (state.onImport != null || state.isImporting) {
        FabState(
            onClick = state.onImport,
            model = null,
        )
    } else {
        null
    }
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            OtpMigrationToolbar(
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = rememberUpdatedState(fabState),
        floatingActionButton = {
            OtpMigrationFab(
                isImporting = state.isImporting,
                importCount = state.summary.count,
            )
        },
    ) {
        otpMigrationContent(
            state = state,
            sources = sources,
        )
    }
}

@Composable
private fun FabScope.OtpMigrationFab(
    isImporting: Boolean,
    importCount: Int,
) {
    DefaultFab(
        icon = {
            Crossfade(
                modifier = Modifier
                    .size(24.dp),
                targetState = isImporting,
            ) { importing ->
                if (importing) {
                    KeyguardLoadingIndicator()
                } else {
                    BadgedBox(
                        badge = {
                            AnimatedTotalCounterBadge(
                                count = importCount,
                            )
                        },
                    ) {
                        Icon(Icons.Outlined.SystemUpdateAlt, null)
                    }
                }
            }
        },
        text = {
            Text(
                text = stringResource(Res.string.import_confirm_button),
            )
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OtpMigrationToolbar(
    scrollBehavior: TopAppBarScrollBehavior,
) {
    LargeToolbar(
        title = {
            Text(
                text = stringResource(Res.string.import_source_google_authenticator_title),
            )
        },
        navigationIcon = {
            NavigationIcon()
        },
        scrollBehavior = scrollBehavior,
    )
}

/**
 * The ways to add a QR code: the ones the platform can
 * read a QR code with, and pasting its link.
 */
@Composable
private fun rememberOtpMigrationSources(
    onScanned: ((String) -> Unit)?,
    onPasteLink: (() -> Unit)?,
): List<ContextItem> {
    val scanActions = rememberScanQrActions(
        onValueChange = onScanned,
    )
    return remember(scanActions, onPasteLink) {
        buildList {
            addAll(scanActions)
            if (onPasteLink != null) {
                this += FlatItemAction(
                    leading = icon(Icons.Outlined.ContentPaste),
                    title = Res.string.otp_migration_paste_link.wrap(),
                    onClick = onPasteLink,
                )
            }
        }
    }
}

private fun LazyListScope.otpMigrationContent(
    state: OtpMigrationImportState,
    sources: List<ContextItem>,
) {
    item("header") {
        Text(
            modifier = Modifier
                .padding(
                    horizontal = Dimens.textHorizontalPadding,
                    vertical = 8.dp,
                ),
            text = stringResource(
                Res.string.otp_migration_header_text,
                stringResource(Res.string.import_source_google_authenticator_title),
            ),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
    otpMigrationSourcesContent(
        sources = sources,
        batches = state.batches,
    )
    otpMigrationAccountsContent(
        state = state,
    )
}

private fun LazyListScope.otpMigrationSourcesContent(
    sources: List<ContextItem>,
    batches: List<OtpMigrationImportState.BatchProgress>,
) {
    item("sources.section") {
        Section(
            expressive = true,
        )
    }
    val sourceActions = sources.filterIsInstance<FlatItemAction>()
    itemsIndexed(
        items = sourceActions,
        key = { index, _ -> "sources.$index" },
    ) { index, action ->
        val shapeState = getShapeState(
            list = sourceActions,
            index = index,
            predicate = { _, _ -> true },
        )
        OtpMigrationSourceItem(
            action = action,
            shapeState = shapeState,
        )
    }
    batches.forEachIndexed { index, batch ->
        item("batch.$index") {
            val mediumEmphasis = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha)
            ImportNoteRow(
                modifier = Modifier
                    .padding(top = 8.dp),
                icon = Icons.Outlined.Warning,
                text = pluralStringResource(
                    Res.plurals.otp_migration_batch_progress,
                    batch.total,
                    batch.scanned,
                    batch.total,
                ),
                iconTint = mediumEmphasis,
                textColor = mediumEmphasis,
            )
        }
    }
}

private fun LazyListScope.otpMigrationAccountsContent(
    state: OtpMigrationImportState,
) {
    item("accounts.section") {
        Section(
            text = stringResource(Res.string.otp_migration_accounts_section),
            expressive = true,
        )
    }
    if (state.items.isEmpty()) {
        item("accounts.empty") {
            EmptyView(
                largeArtwork = false,
                icon = {
                    Icon(Icons.Outlined.KeyguardTwoFa, null)
                },
                text = {
                    Text(
                        text = stringResource(Res.string.otp_migration_empty_label),
                    )
                },
            )
        }
        return
    }
    if (state.summary.count > 0) {
        item("accounts.summary") {
            OtpMigrationSummary(
                summary = state.summary,
            )
        }
    }
    itemsIndexed(
        items = state.items,
        key = { _, item -> item.key },
    ) { index, item ->
        val shapeState = getShapeState(
            list = state.items,
            index = index,
            predicate = { _, _ -> true },
        )
        OtpMigrationAccountItem(
            item = item,
            copyText = state.copyText,
            enabled = !state.isImporting,
            shapeState = shapeState,
        )
    }
}

/**
 * The writes the import makes, in the style of
 * the count lines of the import review.
 */
@Composable
private fun OtpMigrationSummary(
    summary: OtpMigrationImportState.Summary,
) = Column(
    modifier = Modifier
        .padding(bottom = 8.dp),
) {
    val mediumEmphasis = LocalContentColor.current
        .combineAlpha(MediumEmphasisAlpha)
    if (summary.createCount > 0) {
        ImportNoteRow(
            icon = Icons.Outlined.Add,
            text = pluralStringResource(
                Res.plurals.otp_migration_summary_create,
                summary.createCount,
                summary.createCount,
            ),
            iconTint = mediumEmphasis,
        )
    }
    if (summary.updateCount > 0) {
        ImportNoteRow(
            icon = Icons.Outlined.Link,
            text = pluralStringResource(
                Res.plurals.otp_migration_summary_update,
                summary.updateCount,
                summary.updateCount,
            ),
            iconTint = mediumEmphasis,
        )
    }
    if (summary.replaceCount > 0) {
        ImportNoteRow(
            icon = Icons.Outlined.Warning,
            text = pluralStringResource(
                Res.plurals.otp_migration_summary_replace,
                summary.replaceCount,
                summary.replaceCount,
            ),
            iconTint = MaterialTheme.colorScheme.warning,
        )
    }
}

@Composable
private fun OtpMigrationSourceItem(
    action: FlatItemAction,
    shapeState: Int,
) {
    FlatItemSimpleExpressive(
        shapeState = shapeState,
        leading = {
            action.leading?.invoke()
        },
        title = {
            Text(
                text = textResource(action.title),
            )
        },
        onClick = action.onClick,
    )
}
