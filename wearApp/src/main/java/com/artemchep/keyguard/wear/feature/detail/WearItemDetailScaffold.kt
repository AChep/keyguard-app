package com.artemchep.keyguard.wear.feature.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.artemchep.keyguard.feature.detail.DetailVersion
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewHeaderState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.item_not_found
import com.artemchep.keyguard.res.items_empty_label
import com.artemchep.keyguard.wear.feature.vault.component.WearVaultViewItem
import com.artemchep.keyguard.wear.ui.WearListEmpty
import com.artemchep.keyguard.wear.ui.WearScaffoldScreen
import com.artemchep.keyguard.wear.ui.WearViewHeader
import com.artemchep.keyguard.wear.ui.wearViewLoadingSkeletonItems
import org.jetbrains.compose.resources.stringResource

/** Keep the watch's transforming list while sharing the row identity and reveal lifetime. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun WearItemDetailScaffold(
    header: VaultViewHeaderState,
    rows: List<VaultViewItem>?,
    version: DetailVersion?,
) {
    WearScaffoldScreen(
        header = { transformationSpec ->
            WearViewHeader(
                modifier = Modifier.transformedHeight(this, transformationSpec),
                isLoading = header.isLoading,
                icon = header.icon,
                name = header.name,
                accentLight = header.accentLight,
                accentDark = header.accentDark,
                hasRemoteService = header.hasRemoteService,
                transformation = SurfaceTransformation(transformationSpec),
            )
        },
    ) { transformationSpec ->
        when {
            header.isLoading -> wearViewLoadingSkeletonItems(transformationSpec = transformationSpec)

            rows.isNullOrEmpty() -> item(if (rows == null) "header.missing" else "header.empty") {
                val label = if (rows == null) Res.string.item_not_found else Res.string.items_empty_label
                WearListEmpty(
                    modifier = Modifier.transformedHeight(this, transformationSpec),
                    text = stringResource(label),
                    transformation = SurfaceTransformation(transformationSpec),
                )
            }

            else -> wearDetailRows(rows, version, transformationSpec)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
internal fun TransformingLazyColumnScope.wearDetailRows(
    rows: List<VaultViewItem>,
    version: DetailVersion?,
    transformationSpec: TransformationSpec,
) {
    items(rows, key = { it.id }, contentType = { it::class }) { row ->
        key(version) {
            WearVaultViewItem(
                modifier = Modifier.transformedHeight(this, transformationSpec),
                item = row,
                transformation = SurfaceTransformation(transformationSpec),
            )
        }
    }
}
