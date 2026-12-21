package com.artemchep.keyguard.feature.generator.wordlist.list

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.Composable
import arrow.core.partially1
import com.artemchep.keyguard.common.model.DGeneratorWordlist
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.common.usecase.AddWordlist
import com.artemchep.keyguard.common.usecase.EditWordlist
import com.artemchep.keyguard.common.usecase.GetWordlists
import com.artemchep.keyguard.common.usecase.NumberFormatter
import com.artemchep.keyguard.common.usecase.RemoveWordlistById
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.attachments.SelectableItemStateRaw
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.toConfirmationFile
import com.artemchep.keyguard.feature.crashlytics.crashlyticsAttempt
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.generator.emailrelay.EmailRelayListState
import com.artemchep.keyguard.feature.generator.history.mapLatestScoped
import com.artemchep.keyguard.feature.generator.wordlist.WordlistsRoute
import com.artemchep.keyguard.feature.generator.wordlist.util.WordlistUtil
import com.artemchep.keyguard.feature.generator.wordlist.view.WordlistViewRoute
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.search.search.mapListShape
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.Selection
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.KeyguardWebsite
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.selection.SelectionItem
import com.artemchep.keyguard.ui.selection.deselect
import com.artemchep.keyguard.ui.selection.removeMissingSelection
import com.artemchep.keyguard.ui.selection.selectionHandle
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.currentKoinScope
import com.artemchep.keyguard.ui.theme.toColor

private class WordlistListUiException(
    msg: String,
    cause: Throwable,
) : RuntimeException(msg, cause)

@Composable
fun produceWordlistListState(
) = with(currentKoinScope()) {
    produceWordlistListState(
        addWordlist = get(),
        editWordlist = get(),
        removeWordlistById = get(),
        getWordlists = get(),
        numberFormatter = get(),
        confirmationRouteFactory = get(),
    )
}

@Composable
fun produceWordlistListState(
    addWordlist: AddWordlist,
    editWordlist: EditWordlist,
    removeWordlistById: RemoveWordlistById,
    getWordlists: GetWordlists,
    numberFormatter: NumberFormatter,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Loadable<WordlistListState> = produceScreenState(
    key = "wordlist_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    wordlistListStateProducer(
        addWordlist = addWordlist,
        editWordlist = editWordlist,
        removeWordlistById = removeWordlistById,
        getWordlists = getWordlists,
        numberFormatter = numberFormatter,
        confirmationRouteFactory = confirmationRouteFactory,
    )
}

suspend fun RememberStateFlowScope.wordlistListStateProducer(
    addWordlist: AddWordlist,
    editWordlist: EditWordlist,
    removeWordlistById: RemoveWordlistById,
    getWordlists: GetWordlists,
    numberFormatter: NumberFormatter,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Flow<Loadable<WordlistListState>> {
    val selectionHandle = selectionHandle("selection")

    fun onView(entity: DGeneratorWordlist) {
        val route = WordlistViewRoute(
            args = WordlistViewRoute.Args(
                wordlistId = entity.idRaw,
            ),
        )
        val intent = NavigationIntent.Composite(
            listOf(
                NavigationIntent.PopById(WordlistsRoute.ROUTER_NAME),
                NavigationIntent.NavigateToRoute(route),
            ),
        )
        navigate(intent)
    }

    fun onFileDrop(file: FilePickerResult) = action {
        WordlistUtil.onNewFromFile(
            confirmationRouteFactory = confirmationRouteFactory,
            addWordlist = addWordlist,
            initialFile = file.toConfirmationFile(),
        )
    }

    val itemsRawFlow = getWordlists()
    selectionHandle.removeMissingSelection(
        scope = screenScope,
        itemsFlow = itemsRawFlow,
    ) { it.id }
    val selectionFlow = combine(
        itemsRawFlow,
        selectionHandle.idsFlow,
    ) { items, selectedItemIds ->
        val selectedItems = items
            .filter { it.id in selectedItemIds }
        items to selectedItems
    }
        .map { (allItems, selectedItems) ->
            if (selectedItems.isEmpty()) {
                return@map null
            }

            val actions = buildContextItems {
                if (selectedItems.size == 1) {
                    section {
                        val selectedItem = selectedItems.first()
                        this += FlatItemAction(
                            id = "wordlist.selection.edit",
                            icon = Icons.Outlined.Edit,
                            title = Res.string.edit.wrap(),
                            onClick = onClick {
                                WordlistUtil.onRename(
                                    confirmationRouteFactory = confirmationRouteFactory,
                                    editWordlist = editWordlist,
                                    entity = selectedItem,
                                )
                            },
                        )
                    }
                }
                section {
                    this += FlatItemAction(
                        id = "wordlist.selection.delete",
                        leading = icon(Icons.Outlined.Delete),
                        title = Res.string.delete.wrap(),
                        danger = true,
                        onClick = onClick {
                            WordlistUtil.onDeleteByItems(
                                confirmationRouteFactory = confirmationRouteFactory,
                                removeWordlistById = removeWordlistById,
                                items = selectedItems,
                            )
                        },
                    )
                }
            }
            val selectionItems = selectedItems
                .map {
                    val quantity = it.wordCount.toInt()
                    val counter = translate(
                        Res.plurals.word_count_plural,
                        quantity,
                        numberFormatter.formatNumber(quantity),
                    )
                    SelectionItem(
                        key = it.id,
                        title = it.name,
                        text = counter,
                        icon = VaultItemIcon.TextIcon.short(it.name),
                        accent = it.accentColor,
                    )
                }
                .toPersistentList()
            Selection(
                count = selectedItems.size,
                actions = actions.toPersistentList(),
                onSelectAll = if (selectedItems.size < allItems.size) {
                    val allIds = allItems
                        .asSequence()
                        .map { it.id }
                        .toSet()
                    selectionHandle::setSelection
                        .partially1(allIds)
                } else {
                    null
                },
                onClear = selectionHandle::clearSelection,
                // Word counts need a suspending translation,
                // and a user has a handful of wordlists.
                items = { selectionItems },
                onDeselect = selectionHandle::deselect,
            )
        }
    val itemsFlow = itemsRawFlow
        .mapLatestScoped { list ->
            val items = list
                .map {
                    val icon = VaultItemIcon.TextIcon.short(it.name)

                    val selectableFlow = selectionHandle
                        .idsFlow
                        .map { selectedIds ->
                            SelectableItemStateRaw(
                                selecting = selectedIds.isNotEmpty(),
                                selected = it.id in selectedIds,
                            )
                        }
                        .distinctUntilChanged()
                        .map { raw ->
                            val onClick = if (raw.selecting) {
                                // lambda
                                selectionHandle::toggleSelection.partially1(it.id)
                            } else {
                                null
                            }
                            val onLongClick = if (raw.selecting) {
                                null
                            } else {
                                // lambda
                                selectionHandle::toggleSelection.partially1(it.id)
                            }
                            SelectableItemState(
                                selecting = raw.selecting,
                                selected = raw.selected,
                                onClick = onClick,
                                onLongClick = onLongClick,
                            )
                        }
                    val selectableStateFlow =
                        if (list.size >= 100) {
                            val sharing = SharingStarted.WhileSubscribed(1000L)
                            selectableFlow.persistingStateIn(this, sharing)
                        } else {
                            selectableFlow.stateIn(this)
                        }
                    val quantity = it.wordCount.toInt()
                    val counter = translate(
                        Res.plurals.word_count_plural,
                        quantity,
                        numberFormatter.formatNumber(quantity),
                    )
                    WordlistListState.Item(
                        key = it.id,
                        title = it.name,
                        counter = counter,
                        icon = icon,
                        wordlistId = it.idRaw,
                        accentLight = it.accentColor.light.toColor(),
                        accentDark = it.accentColor.dark.toColor(),
                        selectableState = selectableStateFlow,
                        onClick = ::onView
                            .partially1(it),
                    )
                }
                .toList()
            val itemsReShaped = items
                .mapListShape()
                .toImmutableList()
            itemsReShaped
        }
        .crashlyticsAttempt { e ->
            val msg = "Failed to get the wordlist list!"
            WordlistListUiException(
                msg = msg,
                cause = e,
            )
        }
    val primaryActions = buildContextItems {
        section {
            this += FlatItemAction(
                id = "wordlist.addFromFile",
                leading = icon(Icons.Outlined.AttachFile),
                title = Res.string.wordlist_add_wordlist_via_file_title.wrap(),
                onClick = onClick {
                    WordlistUtil.onNewFromFile(
                        confirmationRouteFactory = confirmationRouteFactory,
                        addWordlist = addWordlist,
                    )
                },
                )
                this += FlatItemAction(
                    id = "wordlist.addFromUrl",
                    leading = icon(Icons.Outlined.KeyguardWebsite),
                    title = Res.string.wordlist_add_wordlist_via_url_title.wrap(),
                    onClick = onClick {
                        WordlistUtil.onNewFromUrl(
                            confirmationRouteFactory = confirmationRouteFactory,
                            addWordlist = addWordlist,
                        )
                    },
                )
        }
    }
    val contentFlow = combine(
        selectionFlow,
        itemsFlow,
    ) { selection, itemsResult ->
        val contentOrException = itemsResult
            .map { items ->
                WordlistListState.Content(
                    revision = 0,
                    items = items,
                    selection = selection,
                    primaryActions = primaryActions,
                    // Like the Send list, a drop does nothing
                    // while you select items.
                    onFileDrop = ::onFileDrop
                        .takeIf { selection == null },
                )
            }
        Loadable.Ok(contentOrException)
    }
    return contentFlow
        .map { content ->
            val state = WordlistListState(
                content = content,
            )
            Loadable.Ok(state)
        }
}
