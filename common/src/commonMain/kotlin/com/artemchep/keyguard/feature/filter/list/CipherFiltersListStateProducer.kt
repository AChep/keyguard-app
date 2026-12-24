package com.artemchep.keyguard.feature.filter.list

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import arrow.core.partially1
import com.artemchep.keyguard.common.model.DCipherFilter
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.service.filter.RemoveCipherFilterById
import com.artemchep.keyguard.common.service.filter.RenameCipherFilter
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.crashlytics.crashlyticsAttempt
import com.artemchep.keyguard.feature.filter.CipherFiltersRoute
import com.artemchep.keyguard.feature.filter.util.CipherFilterUtil
import com.artemchep.keyguard.feature.filter.util.addShortcutActionOrNull
import com.artemchep.keyguard.feature.filter.view.CipherFilterViewDialogRoute
import com.artemchep.keyguard.feature.filter.view.CipherFilterViewFullRoute
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigateToDetail
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.search.keyboard.searchQueryShortcuts
import com.artemchep.keyguard.feature.search.search.indexed
import com.artemchep.keyguard.feature.search.search.mapSearch
import com.artemchep.keyguard.feature.search.search.mapShape
import com.artemchep.keyguard.feature.search.search.searchFilter
import com.artemchep.keyguard.feature.search.search.searchQueryHandle
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.selection.SelectionContent
import com.artemchep.keyguard.ui.selection.SelectionItem
import com.artemchep.keyguard.ui.selection.selectableState
import com.artemchep.keyguard.ui.selection.selectionFlow
import com.artemchep.keyguard.ui.selection.selectionHandle
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.currentKoinScope
import com.artemchep.keyguard.ui.icons.imageVector

private class CipherFiltersListUiException(
    msg: String,
    cause: Throwable,
) : RuntimeException(msg, cause)

@Composable
fun produceCipherFiltersListState(
) = with(currentKoinScope()) {
    produceCipherFiltersListState(
        getCipherFilters = get(),
        removeCipherFilterById = get(),
        renameCipherFilter = get(),
        confirmationRouteFactory = get(),
    )
}

@Composable
fun produceCipherFiltersListState(
    getCipherFilters: GetCipherFilters,
    removeCipherFilterById: RemoveCipherFilterById,
    renameCipherFilter: RenameCipherFilter,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Loadable<CipherFiltersListState> = produceScreenState(
    key = "cipher_filter_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    cipherFiltersListStateProducer(
        getCipherFilters = getCipherFilters,
        removeCipherFilterById = removeCipherFilterById,
        renameCipherFilter = renameCipherFilter,
        confirmationRouteFactory = confirmationRouteFactory,
    )
}

suspend fun RememberStateFlowScope.cipherFiltersListStateProducer(
    getCipherFilters: GetCipherFilters,
    removeCipherFilterById: RemoveCipherFilterById,
    renameCipherFilter: RenameCipherFilter,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Flow<Loadable<CipherFiltersListState>> {
    val selectionHandle = selectionHandle("selection")
    val queryHandle = searchQueryHandle("query")
    searchQueryShortcuts(queryHandle)
    val queryFlow = searchFilter(queryHandle)

    fun onClick(model: DCipherFilter) {
        val route = CipherFilterViewFullRoute(
            args = CipherFilterViewDialogRoute.Args(
                model = model,
            ),
        )
        navigateToDetail(
            routerId = CipherFiltersRoute.ROUTER_NAME,
            route = route,
        )
    }

    fun List<DCipherFilter>.toItems(): List<CipherFiltersListState.Item> {
        return this
            .map { filter ->
                val id = filter.id
                val icon = filter.toVaultItemIcon()

                CipherFiltersListState.Item(
                    key = id,
                    icon = icon,
                    name = AnnotatedString(filter.name),
                    data = filter,
                    selectableState = selectionHandle.selectableState(id),
                    onClick = ::onClick
                        .partially1(filter),
                )
            }
    }

    val itemsRawFlow = getCipherFilters()
    val itemsFlow = itemsRawFlow
        .map { filters ->
            filters
                .toItems()
                .indexed { it.name.text }
        }
        .mapSearch(
            handle = queryHandle,
        ) { item, result ->
            // Replace the origin text with the one with
            // search decor applied to it.
            item.copy(name = result.highlightedText)
        }
        .mapShape()
    val selectionFlow = selectionHandle.selectionFlow(
        scope = screenScope,
        itemsFlow = itemsRawFlow,
        getId = { it.id },
    ) { selectedItems ->
        val actions = buildContextItems {
            if (selectedItems.size == 1) {
                val selectedItem = selectedItems.first()
                section {
                    this += CipherFilterUtil.addShortcutActionOrNull(
                        filter = selectedItem,
                    )
                }
                section {
                    this += FlatItemAction(
                        id = "cipherFilters.selection.edit",
                        icon = Icons.Outlined.Edit,
                        title = Res.string.edit.wrap(),
                        onClick = onClick {
                            CipherFilterUtil.onRename(
                                confirmationRouteFactory = confirmationRouteFactory,
                                renameCipherFilter = renameCipherFilter,
                                model = selectedItem,
                            )
                        },
                    )
                }
            }
            section {
                this += FlatItemAction(
                    id = "cipherFilters.selection.delete",
                    leading = icon(Icons.Outlined.Delete),
                    title = Res.string.delete.wrap(),
                    danger = true,
                    onClick = onClick {
                        CipherFilterUtil.onDeleteByItems(
                            confirmationRouteFactory = confirmationRouteFactory,
                            removeCipherFilterById = removeCipherFilterById,
                            items = selectedItems,
                        )
                    },
                )
            }
        }
        SelectionContent(
            actions = actions,
            items = {
                selectedItems
                    .map {
                        SelectionItem(
                            key = it.id,
                            title = it.name,
                            // The list shows filter avatars without an accent.
                            icon = it.toVaultItemIcon(),
                        )
                    }
                    .toPersistentList()
            },
        )
    }
        .stateIn(screenScope)
    val contentFlow = itemsFlow
        .crashlyticsAttempt { e ->
            val msg = "Failed to get the cipher filters list!"
            CipherFiltersListUiException(
                msg = msg,
                cause = e,
            )
        }
    return contentFlow
        .map { content ->
            val state = CipherFiltersListState(
                filter = queryFlow,
                selection = selectionFlow,
                content = content,
            )
            Loadable.Ok(state)
        }
}

private fun DCipherFilter.toVaultItemIcon(): VaultItemIcon = if (icon != null) {
    VaultItemIcon.VectorIcon(
        imageVector = icon.imageVector(),
    )
} else {
    VaultItemIcon.TextIcon.short(name)
}
