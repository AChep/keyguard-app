package com.artemchep.keyguard.feature.search.list

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.pullrefresh.PullRefreshState
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import arrow.core.Either
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.model.map
import com.artemchep.keyguard.feature.ErrorView
import com.artemchep.keyguard.feature.home.vault.component.SearchTextField
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.ui.DefaultProgressBar
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.OverlayScope
import com.artemchep.keyguard.ui.RequestLazyListScrollOnRevision
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.focus.FocusRequester2
import com.artemchep.keyguard.ui.pulltosearch.PullToSearch
import com.artemchep.keyguard.ui.pulltosearch.pullToSearch
import com.artemchep.keyguard.ui.toolbar.CustomToolbar
import com.artemchep.keyguard.ui.toolbar.content.CustomToolbarContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

private const val AUTOFOCUS_DELAY_MS = 100L

/**
 * A screen with a search field in the toolbar and a list of rows under it.
 *
 * @param errorText describes a failure to load the list, or `null` to use a generic text.
 * @param skeleton the placeholders to show while the list is loading.
 * @param noItems shown in place of an empty list, given whether there is a query.
 * @param footer the items to show under the list, whether it has loaded or not.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <Item> SearchListScaffold(
    loadableState: Loadable<SearchListState<Item>>,
    title: String?,
    searchPlaceholder: String,
    errorText: String? = null,
    itemKey: (Item) -> String,
    itemContentType: (Item) -> String? = { null },
    toolbarActions: @Composable () -> Unit = {},
    searchIcon: Boolean = false,
    searchTrailing: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    floatingActionState: State<FabState?> = rememberUpdatedState(newValue = null),
    floatingActionButton: @Composable FabScope.() -> Unit = {},
    skeleton: LazyListScope.() -> Unit,
    noItems: @Composable (searching: Boolean) -> Unit,
    footer: LazyListScope.() -> Unit = {},
    itemContent: @Composable LazyItemScope.(Item) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val filterState = collectFilterAsState(loadableState.getOrNull())
    val content = loadableState.map { it.content }
    val list = content.getOrNull()?.getOrNull()
    val listState = rememberSearchListState(revision = list?.revision)
    val focusRequester = rememberAutofocusRequester(filterState)
    val pullRefreshState = rememberPullRefreshState(
        refreshing = false,
        onRefresh = { focusRequester.requestFocus() },
    )
    ScaffoldLazyColumn(
        modifier = Modifier
            .pullToSearch(pullRefreshState)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            SearchListToolbar(
                scrollBehavior = scrollBehavior,
                title = title,
                searchPlaceholder = searchPlaceholder,
                filterState = filterState,
                focusRequester = focusRequester,
                count = list?.items?.size,
                actions = toolbarActions,
                searchIcon = searchIcon,
                searchTrailing = searchTrailing,
            )
        },
        bottomBar = bottomBar,
        floatingActionState = floatingActionState,
        floatingActionButton = floatingActionButton,
        pullRefreshState = pullRefreshState,
        overlay = {
            SearchListOverlay(
                listRevision = list?.revision,
                filterState = filterState,
                pullRefreshState = pullRefreshState,
            )
        },
        provideContentUserScrollEnabled = {
            content !is Loadable.Loading
        },
        listState = listState,
    ) {
        searchListContent(
            content = content,
            errorText = errorText,
            itemKey = itemKey,
            itemContentType = itemContentType,
            skeleton = skeleton,
            noItems = { noItems(filterState.isSearching) },
            itemContent = itemContent,
        )
        footer()
    }
}

/** The query, or `null` while the screen is loading. */
@Composable
private fun collectFilterAsState(state: SearchListState<*>?): State<SearchListFilter?> {
    val filter = state?.filter
    return remember(filter) {
        filter ?: MutableStateFlow(null)
    }.collectAsState()
}

private val State<SearchListFilter?>.isSearching
    get() = value?.query?.text.orEmpty().isNotBlank()

/** Scrolls to the top once the list has a new [revision]. */
@Composable
private fun rememberSearchListState(revision: Int?): LazyListState {
    val listState = remember { LazyListState() }
    RequestLazyListScrollOnRevision(
        listState = listState,
        revision = revision,
    )
    return listState
}

/** Focuses the search field as soon as it is possible to type in it. */
@Composable
private fun rememberAutofocusRequester(filterState: State<SearchListFilter?>): FocusRequester2 {
    val focusRequester = remember { FocusRequester2() }
    LaunchedEffect(
        focusRequester,
        filterState,
    ) {
        snapshotFlow { filterState.value?.query?.onChange != null }
            .first { it }
        delay(AUTOFOCUS_DELAY_MS)
        focusRequester.requestFocus()
    }
    return focusRequester
}

@Composable
private fun OverlayScope.SearchListOverlay(
    listRevision: Int?,
    filterState: State<SearchListFilter?>,
    pullRefreshState: PullRefreshState,
) {
    val filterRevision = filterState.value?.revision
    DefaultProgressBar(
        visible = listRevision != null && filterRevision != null && listRevision != filterRevision,
    )

    PullToSearch(
        modifier = Modifier
            .padding(contentPadding.value),
        pullRefreshState = pullRefreshState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchListToolbar(
    scrollBehavior: TopAppBarScrollBehavior,
    title: String?,
    searchPlaceholder: String,
    filterState: State<SearchListFilter?>,
    focusRequester: FocusRequester2,
    count: Int?,
    actions: @Composable () -> Unit,
    searchIcon: Boolean,
    searchTrailing: @Composable () -> Unit,
) {
    CustomToolbar(
        scrollBehavior = scrollBehavior,
    ) {
        Column {
            CustomToolbarContent(
                title = title,
                icon = {
                    NavigationIcon()
                },
                actions = actions,
            )

            val query = filterState.value?.query
            SearchTextField(
                modifier = Modifier,
                text = query?.text.orEmpty(),
                textRevision = query?.textRevision,
                placeholder = searchPlaceholder,
                searchIcon = searchIcon,
                focusRequester = focusRequester,
                focusFlow = query?.focusFlow,
                count = count,
                leading = {},
                trailing = searchTrailing,
                onTextChange = query?.onChange,
            )
        }
    }
}

private fun <Item> LazyListScope.searchListContent(
    content: Loadable<Either<Throwable, SearchListContent<Item>>>,
    errorText: String?,
    itemKey: (Item) -> String,
    itemContentType: (Item) -> String?,
    skeleton: LazyListScope.() -> Unit,
    noItems: @Composable () -> Unit,
    itemContent: @Composable LazyItemScope.(Item) -> Unit,
) {
    when (content) {
        is Loadable.Loading -> {
            skeleton()
        }

        is Loadable.Ok -> {
            content.value.fold(
                ifLeft = { e ->
                    item("error") {
                        SearchListErrorView(
                            text = errorText,
                            exception = e,
                        )
                    }
                },
                ifRight = { list ->
                    if (list.items.isEmpty()) {
                        item("empty") {
                            noItems()
                        }
                    }

                    items(
                        items = list.items,
                        key = itemKey,
                        contentType = itemContentType,
                        itemContent = itemContent,
                    )
                },
            )
        }
    }
}

@Composable
private fun SearchListErrorView(
    text: String?,
    exception: Throwable,
) {
    if (text == null) {
        ErrorView(exception = exception)
        return
    }

    ErrorView(
        text = {
            Text(text = text)
        },
        exception = exception,
    )
}
