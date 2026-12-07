package com.artemchep.keyguard.feature.home.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.graphics.shapes.RoundedPolygon
import com.artemchep.keyguard.common.model.DAppUpdate
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.common.usecase.GetAppUpdate
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactory
import com.artemchep.keyguard.feature.auth.keepass.KeePassLoginRoute
import com.artemchep.keyguard.feature.home.settings.accounts.AccountListState
import com.artemchep.keyguard.feature.home.settings.accounts.AccountsSelection
import com.artemchep.keyguard.feature.home.settings.accounts.accountListScreenState
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountItem
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.settings.autofill.AutofillSettingsRouteFactory
import com.artemchep.keyguard.feature.home.settings.display.UiSettingsRouteFactory
import com.artemchep.keyguard.feature.home.settings.other.OtherSettingsRouteFactory
import com.artemchep.keyguard.feature.home.settings.search.SearchSettingsRoute
import com.artemchep.keyguard.feature.home.settings.security.SecuritySettingsRouteFactory
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.navigationNextEntryOrNull
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.ui.rememberListScreenState
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.pulltosearch.PullToSearch
import com.artemchep.keyguard.ui.pulltosearch.pullToSearch
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject

sealed interface SettingsItem2 {
    val id: String
    val contentType: String
}

data class SettingsItem(
    override val id: String,
    val title: TextHolder,
    val icon: ImageVector,
    val iconColor: SettingsTileColor,
    // Overrides the rounded square of the icon tile.
    val iconShape: RoundedPolygon? = null,
    val shapeState: Int = 0,
    val subtitle: (@Composable () -> Unit)? = null,
    val route: Route,
) : SettingsItem2 {
    override val contentType: String get() = "settings_item"
}

data class SettingsSectionItem(
    override val id: String,
    val title: TextHolder?,
) : SettingsItem2 {
    override val contentType: String get() = "settings_section"
}

data class SettingsAccountsItem(
    override val id: String,
    val state: State<AccountListState>,
) : SettingsItem2 {
    override val contentType: String get() = "settings_accounts"
}

data class SettingsUpdateItem(
    override val id: String,
    val update: DAppUpdate,
) : SettingsItem2 {
    override val contentType: String get() = "settings_update"
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingListScreen() {
    val controller by rememberUpdatedState(LocalNavigationController.current)
    val bitwardenLoginRouteFactory = currentKoinScope().get<BitwardenLoginRouteFactory>()
    val autofillSettingsRouteFactory = currentKoinScope().get<AutofillSettingsRouteFactory>()
    val securitySettingsRouteFactory = currentKoinScope().get<SecuritySettingsRouteFactory>()
    val uiSettingsRouteFactory = currentKoinScope().get<UiSettingsRouteFactory>()
    val otherSettingsRouteFactory = currentKoinScope().get<OtherSettingsRouteFactory>()
    val r1 = registerRouteResultReceiver(bitwardenLoginRouteFactory.create()) {
        controller.queue(NavigationIntent.Pop)
    }
    val r2 = registerRouteResultReceiver(KeePassLoginRoute) {
        controller.queue(NavigationIntent.Pop)
    }

    val accountsState = remember {
        val initialState = AccountListState()
        mutableStateOf(initialState)
    }

    val accountListStateWrapper = accountListScreenState(
        rootRouterName = SettingsRoute.ROUTER_NAME,
    )
    val accountListState = remember(accountListStateWrapper) {
        accountListStateWrapper.unwrap(
            onAddAccount = { accountType ->
                val route = when (accountType) {
                    AccountType.BITWARDEN -> r1
                    AccountType.KEEPASS -> r2
                }
                controller.queue(NavigationIntent.NavigateToRoute(route))
            },
        )
    }
    // Side effect:
    // Feed the accounts state to the account item.
    accountsState.value = accountListState

    val securityRoute = remember(securitySettingsRouteFactory) {
        securitySettingsRouteFactory.create()
    }
    val autofillRoute = remember(autofillSettingsRouteFactory) {
        autofillSettingsRouteFactory.create()
    }
    val uiRoute = remember(uiSettingsRouteFactory) {
        uiSettingsRouteFactory.create()
    }
    val otherRoute = remember(otherSettingsRouteFactory) {
        otherSettingsRouteFactory.create()
    }

    val items = rememberSettingsItems(
        accountsState = accountsState,
        autofillRoute = autofillRoute,
        securityRoute = securityRoute,
        uiRoute = uiRoute,
        otherRoute = otherRoute,
    )
    SettingListScreenContent(
        accountsState = accountsState,
        items = items,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rememberSettingsItems(
    accountsState: State<AccountListState>,
    autofillRoute: Route,
    securityRoute: Route,
    uiRoute: Route,
    otherRoute: Route,
): List<SettingsItem2> {
    val routeItems = rememberSettingsRouteListItems(
        autofillRoute = autofillRoute,
        securityRoute = securityRoute,
        uiRoute = uiRoute,
        otherRoute = otherRoute,
    )
    val baseItems = remember(accountsState, routeItems) {
        val routeSettingsItems = routeItems
            .map { item ->
                when (item) {
                    is SettingsRouteListSection -> SettingsSectionItem(
                        id = item.id,
                        title = item.title,
                    )

                    is SettingsRouteListAction -> {
                        val isSubscription = item.destination == SettingsDestination.SUBSCRIPTION
                        SettingsItem(
                            id = item.id,
                            title = item.title,
                            icon = item.destination.tileIcon(),
                            iconColor = item.destination.tileColor(),
                            iconShape = MaterialShapes.SoftBurst
                                .takeIf { isSubscription },
                            subtitle = if (isSubscription) {
                                // composable
                                {
                                    SettingListPremiumSubtitle()
                                }
                            } else {
                                null
                            },
                            route = item.route,
                        )
                    }
                }
            }
        val items = listOf<SettingsItem2>(
            SettingsSectionItem(
                id = "section.accounts",
                title = null,
            ),
            SettingsAccountsItem(
                id = "accounts",
                state = accountsState,
            ),
        ) + routeSettingsItems
        items
            .mapIndexed { index, item ->
                when (item) {
                    is SettingsItem -> {
                        val shapeState = getShapeState(
                            list = items,
                            index = index,
                            predicate = { el, offset ->
                                el is SettingsItem
                            },
                        )
                        item.copy(
                            shapeState = shapeState,
                        )
                    }

                    else -> item
                }
            }
    }
    val getAppUpdate = koinInject<GetAppUpdate>()
    val appUpdate by remember(getAppUpdate) {
        getAppUpdate()
    }.collectAsState(null)
    val items = remember(baseItems, appUpdate) {
        val updateItem = appUpdate?.let { update ->
            SettingsUpdateItem(
                id = "app_update",
                update = update,
            )
        }
        listOfNotNull(updateItem) + baseItems
    }
    return items
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalMaterialApi::class,
)
@Composable
internal fun SettingListScreenContent(
    accountsState: State<AccountListState>,
    items: List<SettingsItem2>,
) {
    val q = LocalNavigationController.current

    val pullRefreshState = rememberPullRefreshState(
        refreshing = false,
        onRefresh = {
            val route = SearchSettingsRoute
            val intent = NavigationIntent.NavigateToRoute(route)
            q.queue(intent)
        },
    )
    val listKeys = remember(items) {
        items.map { it.id }
    }
    // Opening the Settings tab moves no focus, coming
    // back to it restores the row the user left from.
    val (listState, scrollBehavior, focus) = rememberListScreenState(
        listKeys = listKeys,
        focusFirstOnEnter = false,
    )
    val hasDetailPane = LocalHasDetailPane.current
    // The list is a sidebar next to the detail pane: no chevrons.
    val showChevron = !hasDetailPane && !CurrentPlatform.hasWatch()
    ScaffoldLazyColumn(
        modifier = Modifier
            .pullToSearch(pullRefreshState)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.settings_main_header_title),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                actions = {
                    val accounts = accountsState.value
                    if (accounts.items.any { it is AccountItem.Item }) {
                        SettingListAddAccountIconButton(
                            // A side entry into the list skips it.
                            modifier = focus.target(ADD_ACCOUNT_FOCUS_KEY, inList = false),
                            options = accounts.addNewAccountOptions,
                        )
                    }
                    IconButton(
                        // A side entry into the list skips it.
                        modifier = focus.target(SEARCH_FOCUS_KEY, inList = false),
                        onClick = {
                            val route = SearchSettingsRoute
                            val intent = NavigationIntent.NavigateToRoute(route)
                            q.queue(intent)
                        },
                    ) {
                        IconBox(Icons.Outlined.Search)
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        pullRefreshState = pullRefreshState,
        overlay = {
            PullToSearch(
                modifier = Modifier
                    .padding(contentPadding.value),
                pullRefreshState = pullRefreshState,
            )
        },
        bottomBar = {
            val selectionOrNull = accountsState.value.selection
            AccountsSelection(
                selection = selectionOrNull,
            )
        },
        listModifier = focus.listModifier,
        listState = listState,
    ) {
        items(
            items = items,
            key = { it.id },
            contentType = { it.contentType },
        ) {
            // A column stacks the content like a lazy item does.
            Column(
                // Each account row is a target of its own, so one
                // target records each focus change in the block.
                modifier = if (it is SettingsAccountsItem) Modifier else focus.target(it.id),
            ) {
                when (it) {
                    is SettingsItem -> {
                        val selected = hasDetailPane &&
                                it.route === navigationNextEntryOrNull()?.route
                        SettingListItem(
                            item = it,
                            selected = selected,
                            showChevron = showChevron,
                            onClick = {
                                val intent = NavigationIntent.Composite(
                                    listOf(
                                        NavigationIntent.PopById(SettingsRoute.ROUTER_NAME),
                                        NavigationIntent.NavigateToRoute(it.route),
                                    ),
                                )
                                q.queue(intent)
                            },
                        )
                    }

                    is SettingsSectionItem -> {
                        val text = it.title?.let { textResource(it) }
                        Section(
                            text = text,
                            caps = false,
                            expressive = true,
                        )
                    }

                    is SettingsAccountsItem -> {
                        SettingListAccountsItem(
                            item = it,
                            rowModifier = { key ->
                                focus.target(key, itemKey = it.id)
                            },
                        )
                    }

                    is SettingsUpdateItem -> {
                        SettingListUpdateItem(
                            item = it,
                        )
                    }
                }
            }
        }
    }
}

private const val SEARCH_FOCUS_KEY = "search"

private const val ADD_ACCOUNT_FOCUS_KEY = "add_account"
