package com.artemchep.keyguard.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationItemColors
import androidx.compose.material3.NavigationItemIconPosition
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.ShortNavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailItemDefaults
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AllowScreenshots
import com.artemchep.keyguard.common.service.deeplink.DeeplinkService
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.usecase.GetAllowScreenshots
import com.artemchep.keyguard.common.usecase.GetNavItemsConfig
import com.artemchep.keyguard.common.usecase.GetNavLabel
import com.artemchep.keyguard.common.usecase.GetWatchtowerUnreadCount
import com.artemchep.keyguard.common.usecase.PutAllowScreenshots
import com.artemchep.keyguard.common.util.flow.combineToList
import com.artemchep.keyguard.feature.home.navigation.HomeNavigationItem
import com.artemchep.keyguard.feature.home.navigation.STACK_ID_GENERATOR
import com.artemchep.keyguard.feature.home.navigation.STACK_ID_VAULT
import com.artemchep.keyguard.feature.home.navigation.findRootRefreshItem
import com.artemchep.keyguard.feature.home.navigation.homeGeneratorRoute
import com.artemchep.keyguard.feature.home.navigation.homeVaultRoute
import com.artemchep.keyguard.feature.home.navigation.resolveHomeNavigationItems
import com.artemchep.keyguard.feature.home.navigation.splitHomeNavigationItemsByMinSize
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.home.vault.screen.VaultShareResumeEffect
import com.artemchep.keyguard.feature.navigation.LocalNavigationBackGesture
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.LocalNavigationNodeVisualStack
import com.artemchep.keyguard.feature.navigation.LocalNavigationRouter
import com.artemchep.keyguard.feature.navigation.NavigationController
import com.artemchep.keyguard.feature.navigation.NavigationEntry
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.NavigationNode
import com.artemchep.keyguard.feature.navigation.NavigationRouter
import com.artemchep.keyguard.feature.sync.SyncStatusPill
import com.artemchep.keyguard.feature.sync.SyncStatusRailBadge
import com.artemchep.keyguard.feature.sync.rememberSyncStatusState
import com.artemchep.keyguard.platform.leDisplayCutout
import com.artemchep.keyguard.platform.leIme
import com.artemchep.keyguard.platform.leNavigationBars
import com.artemchep.keyguard.platform.leStatusBars
import com.artemchep.keyguard.platform.leSystemBars
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.AnimatedBadgeVisibility
import com.artemchep.keyguard.ui.AnimatedNewCounterBadge
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.focus.navigationBarFocusGroup
import com.artemchep.keyguard.ui.focus.restoreFocusedChildOrRequestFocus
import com.artemchep.keyguard.ui.focus.tabFocusRestorer
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.onWarningContainer
import com.artemchep.keyguard.ui.theme.warningContainer
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

private const val ROUTE_NAME = "home"

// Min size restriction is used to collapse extra items into
// a dedicated overflow item when needed.
private val bottomNavigationItemMinSize = 64.dp
private val railNavigationItemMinSize = 64.dp

@Composable
fun HomeScreen(
    navBarVisible: Boolean = true,
) {
    val deeplinkService = koinInject<DeeplinkService>()
    val (defaultRoute, defaultStackId) = remember {
        val defaultHome = deeplinkService.get(DeeplinkService.CUSTOM_HOME)
        when (defaultHome) {
            "generator" -> homeGeneratorRoute to STACK_ID_GENERATOR
            else -> homeVaultRoute to STACK_ID_VAULT
        }
    }

    val getWatchtowerUnreadCount = koinInject<GetWatchtowerUnreadCount>()
    val watchtowerUnreadCountFlow = remember(getWatchtowerUnreadCount) {
        getWatchtowerUnreadCount()
            .map { count ->
                count.takeIf { it > 0 }
            }
    }

    val getNavItemsConfig = koinInject<GetNavItemsConfig>()
    val navItemsConfigState = remember(getNavItemsConfig) {
        getNavItemsConfig()
    }.collectAsState()

    val getCipherFilters = koinInject<GetCipherFilters>()
    val cipherFiltersState = remember(getCipherFilters) {
        getCipherFilters()
    }.collectAsState(emptyList())

    val navRoutes = remember(
        navItemsConfigState.value,
        cipherFiltersState.value,
        watchtowerUnreadCountFlow,
    ) {
        resolveHomeNavigationItems(
            config = navItemsConfigState.value,
            cipherFilters = cipherFiltersState.value,
            watchtowerUnreadCount = watchtowerUnreadCountFlow,
        ).toPersistentList()
    }
    NavigationRouter(
        id = ROUTE_NAME,
        initial = defaultRoute,
        // The tab of the default route switches to the initial stack.
        initialStackId = defaultStackId,
    ) { backStack ->
        if (navBarVisible) VaultShareResumeEffect(deeplinkService, backStack.lastOrNull()?.route)
        HomeScreenContent(
            backStack = backStack,
            routes = navRoutes,
            navBarVisible = navBarVisible,
            hasPendingInvitations = navBarVisible &&
                    koinInject<LinkedVaultInvitations>().hasPending.collectAsState(false).value,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreenContent(
    backStack: PersistentList<NavigationEntry>,
    routes: ImmutableList<HomeNavigationItem>,
    navBarVisible: Boolean = true,
    hasPendingInvitations: Boolean = false,
) {
    // Read next to the back stack, so the node inside the
    // layout gets both of them in the same recomposition.
    val back = LocalNavigationBackGesture.current
    HomeNavigationDynamicRootEffect(
        backStack = backStack,
        routes = routes,
    )
    if (navBarVisible) {
        HomeNavigationShortcutsEffect(
            backStack = backStack,
            routes = routes,
        )
    }
    val shortcutHint = rememberHomeNavigationShortcutHint(
        backStack = backStack,
        routes = routes,
    )

    // The arrow keys and Tab move from the navigation rail or bar
    // back to the content, which focuses the child it was left from.
    val contentFocusRequester = remember { FocusRequester() }
    val railFocusedState = remember { mutableStateOf(false) }
    val barFocusedState = remember { mutableStateOf(false) }
    val navigationFocused: () -> Boolean = remember {
        { railFocusedState.value || barFocusedState.value }
    }

    ResponsiveLayout {
        val maxWidth = maxWidth
        val maxHeight = maxHeight

        val horizontalInsets = WindowInsets.leStatusBars
            .union(WindowInsets.leNavigationBars)
            .union(WindowInsets.leDisplayCutout)
            .only(WindowInsetsSides.Start)
        val syncStatusState = rememberSyncStatusState()
        Row(
            modifier = Modifier
                .windowInsetsPadding(horizontalInsets),
        ) {
            val putAllowScreenshots = koinInject<PutAllowScreenshots>()
            val getAllowScreenshots = koinInject<GetAllowScreenshots>()
            val allowScreenshotsState = remember(getAllowScreenshots) {
                getAllowScreenshots()
                    .map { allowScreenshots ->
                        allowScreenshots == AllowScreenshots.LIMITED
                    }
            }.collectAsState(false)

            val getNavLabel = koinInject<GetNavLabel>()
            val navLabelState = remember(getNavLabel) {
                getNavLabel()
            }.collectAsState()

            // The first row is a row that contains rail navigation
            // bar and should be shown on tablets.
            AnimatedVisibility(
                modifier = Modifier
                    .zIndex(2f),
                visible = LocalHomeLayout.current is HomeLayout.Horizontal && navBarVisible,
            ) {
                Row {
                    val scope = rememberCoroutineScope()

                    val railState = rememberWideNavigationRailState()
                    val verticalInsets = WindowInsets.leSystemBars
                        .union(WindowInsets.leIme)
                        .only(WindowInsetsSides.Vertical)

                    val canExpand = maxHeight >= 480.dp
                    LaunchedEffect(canExpand) {
                        if (!canExpand) railState.collapse()
                    }
                    val density = LocalDensity.current
                    val routesSplit = remember(
                        routes,
                        maxHeight,
                        canExpand,
                        density,
                    ) {
                        val reservedHeight = if (canExpand) 168.dp else 112.dp
                        splitHomeNavigationItemsByMinSize(
                            items = routes,
                            availableSizePx = with(density) {
                                (maxHeight - reservedHeight)
                                    .coerceAtLeast(0.dp)
                                    .roundToPx()
                            },
                            itemMinSizePx = with(density) {
                                railNavigationItemMinSize.roundToPx()
                            },
                        )
                    }

                    WideNavigationRail(
                        modifier = Modifier
                            .fillMaxHeight()
                            .navigationBarFocusGroup(
                                orientation = Orientation.Vertical,
                                focusedState = railFocusedState,
                                onFocusContent = {
                                    contentFocusRequester.restoreFocusedChildOrRequestFocus(FocusDirection.Enter)
                                },
                            ),
                        state = railState,
                        colors = WideNavigationRailDefaults.colors()
                            .copy(containerColor = Color.Transparent),
                        windowInsets = verticalInsets,
                        header = if (canExpand) {
                            // composable
                            {
                                IconButton(
                                    modifier = Modifier
                                        .padding(start = 24.dp),
                                    onClick = {
                                        scope.launch {
                                            railState.toggle()
                                        }
                                    },
                                ) {
                                    if (railState.targetValue == WideNavigationRailValue.Expanded) {
                                        Icon(Icons.AutoMirrored.Filled.MenuOpen, null)
                                    } else {
                                        Icon(Icons.Filled.Menu, null)
                                    }
                                }
                            }
                        } else {
                            null
                        },
                    ) {
                        routesSplit.visible.forEach { r ->
                            key(r.key) {
                                val counterState = r.counterFlow.collectAsState(null)
                                RailNavigationControllerItem(
                                    modifier = Modifier
                                        .homeNavigationTestTag(r.testTag),
                                    backStack = backStack,
                                    item = r,
                                    expanded = railState.currentValue == WideNavigationRailValue.Expanded,
                                    count = counterState.value,
                                    shortcutHint = shortcutHint,
                                    label = if (navLabelState.value) {
                                        // composable
                                        {
                                            Text(
                                                text = textResource(r.label),
                                                maxLines = 2,
                                                textAlign = TextAlign.Center,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                        if (routesSplit.overflow.isNotEmpty()) {
                            RailNavigationOverflowItem(
                                backStack = backStack,
                                items = routesSplit.overflow,
                                shortcutHint = shortcutHint,
                                expanded = railState.currentValue == WideNavigationRailValue.Expanded,
                                label = if (navLabelState.value) {
                                    {
                                        Text(
                                            text = stringResource(Res.string.options),
                                            maxLines = 2,
                                        )
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                        Spacer(
                            modifier = Modifier
                                .height(24.dp),
                        )
                        Column(
                            modifier = Modifier
                                .padding(start = 10.dp)
                                .width(IntrinsicSize.Min),
                        ) {
                            SyncStatusRailBadge(
                                status = syncStatusState.value,
                                hasPendingInvitations = hasPendingInvitations,
                            )
                        }
                    }
                }
            }
            val bottomInsets = WindowInsets.leStatusBars
                .union(WindowInsets.leNavigationBars)
                .union(WindowInsets.leDisplayCutout)
                .only(WindowInsetsSides.Bottom)
            val bottomNavBarVisible =
                LocalHomeLayout.current is HomeLayout.Vertical && navBarVisible
            var bottomNavBarSize by remember {
                mutableStateOf(64.dp)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (bottomNavBarVisible) {
                            val navBarInsets = bottomInsets
                                .add(WindowInsets(bottom = bottomNavBarSize))
                            Modifier.consumeWindowInsets(navBarInsets)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                val defaultContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
                CompositionLocalProvider(
                    LocalSurfaceColor provides defaultContainerColor,
                    LocalNavigationNodeVisualStack provides persistentListOf(),
                    LocalHomeNavigationFocused provides navigationFocused,
                ) {
                    // The node applies its modifier to its dialog layer too,
                    // so the focus group of the content wraps the node.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .focusRequester(contentFocusRequester)
                            .tabFocusRestorer()
                            .focusGroup(),
                        propagateMinConstraints = true,
                    ) {
                        NavigationNode(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(defaultContainerColor),
                            entries = backStack,
                            back = back,
                        )
                    }
                }

                // TODO:
//                val onboardingBannerState = rememberOnboardingBannerState()
//                val notificationsBannerState = rememberNotificationsBannerState()
//                kotlin.run {
//                    val navigationController by rememberUpdatedState(LocalNavigationController.current)
//                    ExpandedIfNotEmpty(
//                        valueOrNull = Unit.takeIf { onboardingBannerState.value },
//                    ) {
//                        OnboardingBanner(
//                            contentModifier = Modifier
//                                .then(
//                                    if (!bottomNavBarVisible && !notificationsBannerState.value) {
//                                        Modifier
//                                            .padding(bottomInsets.asPaddingValues())
//                                    } else Modifier
//                                ),
//                            onClick = {
//                                val intent = NavigationIntent.NavigateToRoute(
//                                    route = OnboardingRoute,
//                                )
//                                navigationController.queue(intent)
//                            },
//                        )
//                    }
//                }
//                // TODO: Show notifications banner as in a bottom navigation
//                //  container if the orientation is landscape.
//                NotificationsBanner(
//                    contentModifier = Modifier
//                        .then(
//                            if (!bottomNavBarVisible) {
//                                Modifier
//                                    .padding(bottomInsets.asPaddingValues())
//                            } else Modifier
//                        ),
//                )
                AnimatedVisibility(
                    visible = allowScreenshotsState.value,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.warningContainer)
                            .clickable {
                                putAllowScreenshots(AllowScreenshots.DISABLED)
                                    .attempt()
                                    .launchIn(GlobalScope)
                            }
                            .padding(
                                horizontal = Dimens.textHorizontalPadding,
                                vertical = 8.dp,
                            ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            modifier = Modifier
                                .size(16.dp),
                            imageVector = Icons.Outlined.Screenshot,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onWarningContainer,
                        )
                        Text(
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onWarningContainer,
                            text = stringResource(Res.string.pref_item_allow_screenshots_badge),
                        )
                    }
                }
                AnimatedVisibility(
                    visible = bottomNavBarVisible,
                ) {
                    val updatedDensity by rememberUpdatedState(LocalDensity.current)
                    Column(
                        modifier = Modifier
                            .padding(bottomInsets.asPaddingValues())
                            .onSizeChanged {
                                val heightDp = (it.height.toFloat() / updatedDensity.density).dp
                                bottomNavBarSize = heightDp
                                    .coerceAtLeast(64.dp)
                            },
                    ) {
                        val iconPosition = if (maxWidth <= 680.dp) {
                            NavigationItemIconPosition.Top
                        } else {
                            NavigationItemIconPosition.Start
                        }
                        val density = LocalDensity.current
                        val routesSplit = remember(
                            routes,
                            maxWidth,
                            density,
                        ) {
                            splitHomeNavigationItemsByMinSize(
                                items = routes,
                                availableSizePx = with(density) {
                                    maxWidth.roundToPx()
                                },
                                itemMinSizePx = with(density) {
                                    bottomNavigationItemMinSize.roundToPx()
                                },
                            )
                        }
                        ShortNavigationBar(
                            modifier = Modifier
                                .navigationBarFocusGroup(
                                    orientation = Orientation.Horizontal,
                                    focusedState = barFocusedState,
                                    onFocusContent = {
                                        contentFocusRequester.restoreFocusedChildOrRequestFocus(FocusDirection.Up)
                                    },
                                ),
                            containerColor = Color.Unspecified,
                        ) {
                            routesSplit.visible.forEach { r ->
                                key(r.key) {
                                    val counterState = r.counterFlow.collectAsState(null)
                                    BottomNavigationControllerItem(
                                        modifier = Modifier
                                            .homeNavigationTestTag(r.testTag),
                                        backStack = backStack,
                                        item = r,
                                        iconPosition = iconPosition,
                                        count = counterState.value,
                                        shortcutHint = shortcutHint,
                                        label = if (navLabelState.value) {
                                            // composable
                                            {
                                                Text(
                                                    text = textResource(r.label),
                                                    maxLines = 1,
                                                    textAlign = TextAlign.Center,
                                                    // Default style does not fit on devices with small
                                                    // screens.
                                                    fontSize = 10.sp,
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                            if (routesSplit.overflow.isNotEmpty()) {
                                BottomNavigationOverflowItem(
                                    backStack = backStack,
                                    items = routesSplit.overflow,
                                    shortcutHint = shortcutHint,
                                    iconPosition = iconPosition,
                                    label = if (navLabelState.value) {
                                        {
                                            Text(
                                                text = stringResource(Res.string.options),
                                                maxLines = 1,
                                                textAlign = TextAlign.Center,
                                                fontSize = 10.sp,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        // Phones have no navigation rail to show the sync status in,
        // so the pill shows it over the content.
        if (LocalHomeLayout.current is HomeLayout.Vertical && navBarVisible) {
            val topInsets = WindowInsets.leStatusBars
                .union(WindowInsets.leDisplayCutout)
                .only(WindowInsetsSides.Top)
            SyncStatusPill(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(topInsets),
                status = syncStatusState.value,
                hasPendingInvitations = hasPendingInvitations,
            )
        }
    }
}

/**
 * Keeps the active home navigation stack aligned with the dynamically resolved
 * item that owns it, by refreshing its root route when the item still matches
 * the root but now resolves to a different route.
 *
 * TL/DR: When a selected home tab now points to a different screen, replace
 * the stale root screen with the current one.
 */
@Composable
private fun HomeNavigationDynamicRootEffect(
    backStack: ImmutableList<NavigationEntry>,
    routes: ImmutableList<HomeNavigationItem>,
) {
    val controller = LocalNavigationController.current
    val stackId = LocalNavigationRouter.current.id
    LaunchedEffect(
        stackId,
        backStack,
        routes,
    ) {
        val rootRoute = backStack.firstOrNull()?.route
            ?: return@LaunchedEffect
        // Only the item that owns the stack may refresh its root, so
        // two items with equal filters do not take turns replacing it.
        val item = routes.findRootRefreshItem(
            routerId = ROUTE_NAME,
            stackId = stackId,
            rootRoute = rootRoute,
        ) ?: return@LaunchedEffect

        val intent = NavigationIntent.ReplaceRoot(
            route = item.route,
        )
        controller.queue(intent)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RailNavigationControllerItem(
    modifier: Modifier = Modifier,
    backStack: ImmutableList<NavigationEntry>,
    item: HomeNavigationItem,
    expanded: Boolean,
    count: Int?,
    shortcutHint: (HomeNavigationItem) -> String?,
    label: @Composable (() -> Unit)? = null,
) {
    val controller = LocalNavigationController.current
    val selected = item.isSelected(backStack)
    WideNavigationRailItem(
        modifier = modifier,
        icon = {
            NavigationIcon(
                selected = selected,
                icon = item.icon,
                iconSelected = item.iconSelected,
                count = count,
                // Read in the icon, so the hints recompose only the icons.
                shortcutHint = shortcutHint(item),
            )
        },
        label = label,
        selected = selected,
        railExpanded = expanded,
        colors = navigationRailItemColors(),
        onClick = {
            navigateOnClick(controller, item)
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BottomNavigationControllerItem(
    modifier: Modifier = Modifier,
    backStack: ImmutableList<NavigationEntry>,
    item: HomeNavigationItem,
    iconPosition: NavigationItemIconPosition,
    count: Int?,
    shortcutHint: (HomeNavigationItem) -> String?,
    label: @Composable (() -> Unit)? = null,
) {
    val controller = LocalNavigationController.current
    val selected = item.isSelected(backStack)
    ShortNavigationBarItem(
        modifier = modifier,
        icon = {
            NavigationIcon(
                selected = selected,
                icon = item.icon,
                iconSelected = item.iconSelected,
                count = count,
                // Read in the icon, so the hints recompose only the icons.
                shortcutHint = shortcutHint(item),
            )
        },
        label = label,
        selected = selected,
        iconPosition = iconPosition,
        colors = navigationBarItemColors(),
        onClick = {
            navigateOnClick(controller, item)
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RailNavigationOverflowItem(
    backStack: ImmutableList<NavigationEntry>,
    items: List<HomeNavigationItem>,
    expanded: Boolean,
    shortcutHint: (HomeNavigationItem) -> String?,
    label: @Composable (() -> Unit)? = null,
) {
    val controller = LocalNavigationController.current
    // Any navigation closes the menu, a shortcut opens an item past it too.
    var menuExpanded by remember(backStack) {
        mutableStateOf(false)
    }
    val selected = items.any { item ->
        item.isSelected(backStack)
    }
    val count = rememberOverflowCount(items)
    Box {
        WideNavigationRailItem(
            icon = {
                NavigationIcon(
                    selected = selected,
                    icon = Icons.Filled.MoreVert,
                    iconSelected = Icons.Filled.MoreVert,
                    count = count,
                )
            },
            label = label,
            selected = selected,
            railExpanded = expanded,
            colors = navigationRailItemColors(),
            onClick = {
                menuExpanded = true
            },
        )
        HomeNavigationOverflowMenu(
            expanded = menuExpanded,
            onDismissRequest = {
                menuExpanded = false
            },
            items = items,
            backStack = backStack,
            shortcutHint = shortcutHint,
            onItemClick = { item ->
                menuExpanded = false
                navigateOnClick(controller, item)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BottomNavigationOverflowItem(
    backStack: ImmutableList<NavigationEntry>,
    items: List<HomeNavigationItem>,
    iconPosition: NavigationItemIconPosition,
    shortcutHint: (HomeNavigationItem) -> String?,
    label: @Composable (() -> Unit)? = null,
) {
    val updatedController by rememberUpdatedState(LocalNavigationController.current)

    // Any navigation closes the menu, a shortcut opens an item past it too.
    var menuExpanded by remember(backStack) {
        mutableStateOf(false)
    }
    val selected = items.any { item ->
        item.isSelected(backStack)
    }
    val count = rememberOverflowCount(items)
    Box {
        ShortNavigationBarItem(
            icon = {
                NavigationIcon(
                    selected = selected,
                    icon = Icons.Filled.MoreHoriz,
                    iconSelected = Icons.Filled.MoreHoriz,
                    count = count,
                )
            },
            label = label,
            selected = selected,
            iconPosition = iconPosition,
            colors = navigationBarItemColors(),
            onClick = {
                menuExpanded = true
            },
        )
        HomeNavigationOverflowMenu(
            expanded = menuExpanded,
            onDismissRequest = {
                menuExpanded = false
            },
            items = items,
            backStack = backStack,
            shortcutHint = shortcutHint,
            onItemClick = { item ->
                menuExpanded = false
                navigateOnClick(updatedController, item)
            },
        )
    }
}

@Composable
private fun HomeNavigationOverflowMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    items: List<HomeNavigationItem>,
    backStack: ImmutableList<NavigationEntry>,
    shortcutHint: (HomeNavigationItem) -> String?,
    onItemClick: (HomeNavigationItem) -> Unit,
) {
    KeyguardDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        val updatedOnClick by rememberUpdatedState(onItemClick)
        val updatedShortcutHint by rememberUpdatedState(shortcutHint)
        val actions = remember(items, backStack) {
            items
                .map { item ->
                    val selected = item.isSelected(backStack)
                    FlatItemAction(
                        id = item.key,
                        icon = if (selected) item.iconSelected else item.icon,
                        trailing = {
                            NavigationShortcutHint(
                                hint = updatedShortcutHint(item),
                            )
                        },
                        selected = selected,
                        title = item.label,
                        onClick = {
                            updatedOnClick.invoke(item)
                        },
                    )
                }
        }
        actions.forEach { action ->
            key(action.id) {
                DropdownMenuItemFlat(
                    action = action,
                )
            }
        }
    }
}

@Composable
private fun rememberOverflowCount(
    items: List<HomeNavigationItem>,
): Int? {
    val countState = remember(items) {
        items
            .map { it.counterFlow }
            .combineToList()
            .map { counters ->
                counters.sumOf { it ?: 0 }
                    .takeIf { it > 0 }
            }
    }.collectAsState(null)
    return countState.value
}

private fun Modifier.homeNavigationTestTag(
    testTag: String?,
): Modifier = if (testTag != null) {
    testTag(testTag)
} else {
    this
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun navigationRailItemColors(): NavigationItemColors {
    return WideNavigationRailItemDefaults.colors()
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun navigationBarItemColors(): NavigationItemColors {
    return ShortNavigationBarItemDefaults.colors()
}

@Composable
private fun NavigationIcon(
    selected: Boolean,
    icon: ImageVector,
    iconSelected: ImageVector,
    count: Int?,
    shortcutHint: String? = null,
) {
    BadgedBox(
        badge = {
            AnimatedNewCounterBadge(
                count = count,
            )
        },
    ) {
        Box {
            Crossfade(targetState = selected) {
                val vector = if (it) {
                    iconSelected
                } else {
                    icon
                }
                Icon(vector, null)
            }
            // Matches the size of the icon, so the hint never
            // moves the item. It covers the bottom end corner.
            NavigationShortcutHint(
                modifier = Modifier
                    .matchParentSize()
                    .wrapContentSize(
                        align = Alignment.BottomEnd,
                        unbounded = true,
                    )
                    .offset(x = 4.dp, y = 4.dp),
                hint = shortcutHint,
            )
        }
    }
}

/** The key of the shortcut of a navigation item, drawn like a key cap. */
@Composable
private fun NavigationShortcutHint(
    hint: String?,
    modifier: Modifier = Modifier,
) {
    AnimatedBadgeVisibility(
        valueOrNull = hint,
        modifier = modifier,
    ) { text ->
        Box(
            modifier = Modifier
                .defaultMinSize(
                    minWidth = 16.dp,
                    minHeight = 16.dp,
                )
                .background(
                    color = MaterialTheme.colorScheme.inverseSurface,
                    shape = MaterialTheme.shapes.extraSmall,
                )
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

internal fun navigateOnClick(
    controller: NavigationController,
    item: HomeNavigationItem,
) {
    // Dynamic home items can reuse a stack id while their resolved route
    // changes, so the router keeps the stack only when its root still
    // represents the clicked item.
    val intent = NavigationIntent.NavigateToStack(
        id = item.stackId,
        root = item.route,
    )
    controller.queue(intent)
}
