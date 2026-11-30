package com.artemchep.keyguard.feature.home.vault.quicksearch

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import arrow.core.identity
import com.artemchep.keyguard.common.io.nullable
import com.artemchep.keyguard.common.model.DOrganization
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetConcealFields
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GetVaultSearchIndex
import com.artemchep.keyguard.common.usecase.GetVaultSearchQualifierCatalog
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactory
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.keepass.KeePassLoginRoute
import com.artemchep.keyguard.feature.generator.history.mapLatestScoped
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.screen.toVaultListItem
import com.artemchep.keyguard.feature.home.vault.search.engine.VAULT_SEARCH_SURFACE_QUICK_SEARCH
import com.artemchep.keyguard.feature.home.vault.search.engine.VaultSearchTraceSink
import com.artemchep.keyguard.feature.home.vault.search.engine.formatSortForTrace
import com.artemchep.keyguard.feature.home.vault.search.engine.vaultSearchFilteredItemsFlow
import com.artemchep.keyguard.feature.home.vault.search.engine.vaultSearchQueryHandle
import com.artemchep.keyguard.feature.home.vault.search.engine.vaultSearchTraceFlow
import com.artemchep.keyguard.feature.home.vault.search.query.applyVaultSearchQualifierSuggestion
import com.artemchep.keyguard.feature.home.vault.search.query.highlight.QueryHighlighting
import com.artemchep.keyguard.feature.home.vault.search.query.highlight.VaultSearchQueryHighlighter
import com.artemchep.keyguard.feature.home.vault.search.sort.AlphabeticalSort
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvents
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.platform.util.isRelease
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy_card_number
import com.artemchep.keyguard.res.copy_cvv_code
import com.artemchep.keyguard.res.copy_email
import com.artemchep.keyguard.res.copy_otp_code
import com.artemchep.keyguard.res.copy_password
import com.artemchep.keyguard.res.copy_phone_number
import com.artemchep.keyguard.res.copy_username
import com.artemchep.keyguard.res.copy_value
import com.artemchep.keyguard.res.quick_search_autotype
import com.artemchep.keyguard.res.uri_action_launch_browser_title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import org.koin.compose.currentKoinScope

@Composable
internal fun quickSearchScreenState(): QuickSearchState = with(currentKoinScope()) {
    quickSearchScreenState(
        autotypeAvailable = LocalQuickSearchAutotype.current != null,
        highlightBackgroundColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
        highlightContentColor = MaterialTheme.colorScheme.onSurface,
        getAccounts = get(),
        getProfiles = get(),
        getCiphers = get(),
        getOrganizations = get(),
        getVaultSearchIndex = get(),
        getVaultSearchQualifierCatalog = get(),
        searchTraceSink = get(),
        queryHighlighter = get(),
        getTotpCode = get(),
        getConcealFields = get(),
        getAppIcons = get(),
        getWebsiteIcons = get(),
        clipboardService = get(),
        bitwardenLoginRouteFactory = get(),
    )
}

@Composable
internal fun quickSearchScreenState(
    highlightBackgroundColor: Color,
    highlightContentColor: Color,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getCiphers: GetCiphers,
    getOrganizations: GetOrganizations,
    getVaultSearchIndex: GetVaultSearchIndex,
    getVaultSearchQualifierCatalog: GetVaultSearchQualifierCatalog,
    searchTraceSink: VaultSearchTraceSink,
    queryHighlighter: VaultSearchQueryHighlighter,
    getTotpCode: GetTotpCode,
    getConcealFields: GetConcealFields,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    clipboardService: ClipboardService,
    bitwardenLoginRouteFactory: BitwardenLoginRouteFactory,
    autotypeAvailable: Boolean,
): QuickSearchState = produceScreenState(
    key = QUICK_SEARCH_SCREEN_STATE_KEY,
    initial = QuickSearchState(),
    args = arrayOf(
        autotypeAvailable,
        getAccounts,
        getCiphers,
        getTotpCode,
        clipboardService,
    ),
) {
    quickSearchScreenStateProducer(
        highlightBackgroundColor = highlightBackgroundColor,
        highlightContentColor = highlightContentColor,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getCiphers = getCiphers,
        getOrganizations = getOrganizations,
        getVaultSearchIndex = getVaultSearchIndex,
        getVaultSearchQualifierCatalog = getVaultSearchQualifierCatalog,
        searchTraceSink = searchTraceSink,
        queryHighlighter = queryHighlighter,
        getTotpCode = getTotpCode,
        getConcealFields = getConcealFields,
        getAppIcons = getAppIcons,
        getWebsiteIcons = getWebsiteIcons,
        clipboardService = clipboardService,
        bitwardenLoginRouteFactory = bitwardenLoginRouteFactory,
        autotypeAvailable = autotypeAvailable,
    )
}

internal suspend fun RememberStateFlowScope.quickSearchScreenStateProducer(
    highlightBackgroundColor: Color,
    highlightContentColor: Color,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getCiphers: GetCiphers,
    getOrganizations: GetOrganizations,
    getVaultSearchIndex: GetVaultSearchIndex,
    getVaultSearchQualifierCatalog: GetVaultSearchQualifierCatalog,
    searchTraceSink: VaultSearchTraceSink,
    queryHighlighter: VaultSearchQueryHighlighter,
    getTotpCode: GetTotpCode,
    getConcealFields: GetConcealFields,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    clipboardService: ClipboardService,
    bitwardenLoginRouteFactory: BitwardenLoginRouteFactory,
    autotypeAvailable: Boolean = false,
): Flow<QuickSearchState> {
    val copy = copier()
    val queryHandle = vaultSearchQueryHandle(
        key = "query",
        searchBy = com.artemchep.keyguard.feature.home.vault.VaultRoute.Args.SearchBy.ALL,
        getVaultSearchQualifierCatalog = getVaultSearchQualifierCatalog,
        getVaultSearchIndex = getVaultSearchIndex,
        surface = VAULT_SEARCH_SURFACE_QUICK_SEARCH,
        queryHighlighter = queryHighlighter,
        sharingStarted = SharingStarted.WhileSubscribed(5000L),
    )
    val selectedItemIdSink = mutablePersistedFlow<String?>("selected_item_id") { null }
    val selectedActionIndexSink = mutablePersistedFlow<Int?>("selected_action_index") { null }

    fun clearField() {
        queryHandle.setText("")
    }

    fun focusField() {
        queryHandle.queryFocusSink.emit(Unit)
    }

    interceptBackPress(
        interceptorFlow = queryHandle.querySink
            .map { it.text.isNotEmpty() }
            .distinctUntilChanged()
            .map { enabled ->
                if (enabled) {
                    ::clearField
                } else {
                    null
                }
            },
    )

    interceptKeyEvents(
        KeyShortcut(
            key = GlobalShortcutKey.F,
            isCtrlPressed = true,
            isAltPressed = true,
        ) to flowOf(true)
            .map { enabled ->
                if (enabled) {
                    {
                        clearField()
                        focusField()
                    }
                } else {
                    null
                }
            },
    )

    val hiddenCiphersFlow = filterHiddenProfiles(
        getProfiles = getProfiles,
        getCiphers = getCiphers,
        filter = null,
    )
    val queryTrimmedFlow = queryHandle.queryPairFlow
    val organizationsByIdFlow = getOrganizations()
        .map { organizations ->
            organizations.associateBy(DOrganization::id)
        }
    val configFlow = combine(
        getConcealFields(),
        getAppIcons(),
        getWebsiteIcons(),
    ) { concealFields, appIcons, websiteIcons ->
        QuickSearchConfig(
            concealFields = concealFields,
            appIcons = appIcons,
            websiteIcons = websiteIcons,
        )
    }.distinctUntilChanged()
    val itemLocalState = MutableStateFlow(
        VaultItem2.Item.LocalState(
            openedState = VaultItem2.Item.OpenedState(false),
            selectableItemState = SelectableItemState(
                selecting = false,
                selected = false,
                can = false,
                onClick = null,
                onLongClick = null,
            ),
        ),
    )

    val itemsFlow = combine(
        hiddenCiphersFlow,
        organizationsByIdFlow,
        configFlow,
    ) { secrets, organizationsById, config ->
        Triple(secrets, organizationsById, config)
    }
        .mapLatestScoped { (secrets, organizationsById, config) ->
            secrets
                .filter { !it.deleted && !it.archived }
                .map { secret ->
                    val item = secret.toVaultListItem(
                        copy = copy,
                        translator = this@quickSearchScreenStateProducer,
                        getTotpCode = getTotpCode,
                        appIcons = config.appIcons,
                        websiteIcons = config.websiteIcons,
                        concealFields = config.concealFields,
                        organizationsById = organizationsById,
                        localStateFlow = itemLocalState,
                        onClick = {
                            VaultItem2.Item.Action.None
                        },
                        onClickAttachment = {
                            null
                        },
                        onClickPasskey = {
                            null
                        },
                        onClickPassword = {
                            null
                        },
                    )
                    item
                }
                .sortedWith(quickSearchComparator)
                .toList()
        }
        .flowOn(Dispatchers.Default)
        .shareIn(this, SharingStarted.WhileSubscribed(5000L), replay = 1)

    val filteredItemsFlow = vaultSearchFilteredItemsFlow(
        itemsFlow = itemsFlow,
        searchContextFlow = queryHandle.searchContextFlow,
        highlightBackgroundColor = highlightBackgroundColor,
        highlightContentColor = highlightContentColor,
    )
        .flowOn(Dispatchers.Default)
        .shareIn(this, SharingStarted.WhileSubscribed(5000L), replay = 1)
    val filteredItemsNullableFlow = filteredItemsFlow
        .nullable()
        .persistingStateIn(this, SharingStarted.WhileSubscribed(), null)

    if (!isRelease) vaultSearchTraceFlow(
        surface = VAULT_SEARCH_SURFACE_QUICK_SEARCH,
        debouncedQueryFlow = queryHandle.debouncedQueryFlow,
        searchContextFlow = queryHandle.searchContextFlow,
        rawItemCountFlow = hiddenCiphersFlow.map { it.size },
        routeFilteredCountFlow = itemsFlow.map { it.size },
        activeSortFlow = flowOf(
            formatSortForTrace(
                sortId = AlphabeticalSort.id,
                favorites = true,
            ),
        ),
        finalResultCountFlow = filteredItemsFlow.map { it.size },
    )
        .onEach { event ->
            event?.let(searchTraceSink::surface)
        }
        .launchIn(this)

    val hasAccountsFlow = getAccounts()
        .map { it.isNotEmpty() }
        .distinctUntilChanged()
    val contentInputFlow = combine(
        filteredItemsNullableFlow,
        queryTrimmedFlow,
        queryHandle.queryHighlightingFlow,
        queryHandle.queryQualifierSuggestionFlow,
        hasAccountsFlow,
    ) { items, queryPair, queryHighlighting, queryQualifierSuggestion, hasAccounts ->
        QuickSearchContentInput(
            items = items,
            queryPair = queryPair,
            queryHighlighting = queryHighlighting,
            queryQualifierSuggestion = queryQualifierSuggestion,
            hasAccounts = hasAccounts,
        )
    }
    val selectionFlow = combine(
        selectedItemIdSink,
        selectedActionIndexSink,
    ) { selectedItemId, selectedActionIndex ->
        selectedItemId to selectedActionIndex
    }
    return combine(
        contentInputFlow,
        selectionFlow,
    ) { input, selection ->
        val (selectedItemId, selectedActionIndex) = selection
        val (queryCell, _) = input.queryPair
        val content = quickSearchContent(
            results = input.items,
            hasAccounts = input.hasAccounts,
            onAddAccount = quickSearchAddAccountAction(
                hasAccounts = input.hasAccounts,
                bitwardenLoginRouteFactory = bitwardenLoginRouteFactory,
            ),
        )
        val queryField = if (input.hasAccounts) {
            TextFieldModel(
                text = queryCell.text,
                textRevision = queryCell.revision,
                id = "query",
                onChange = queryHandle::onChange,
                onSetText = queryHandle::setText,
                focusFlow = queryHandle.queryFocusSink,
            )
        } else {
            TextFieldModel(
                text = "",
            )
        }
        val reconciledSelectedItemId = reconcileSelectedResultId(
            currentSelectedItemId = selectedItemId,
            results = content.results,
        )
        val selection = quickSearchSelectionState(
            selectedItemId = selectedItemId,
            reconciledSelectedItemId = reconciledSelectedItemId,
            selectedActionIndex = selectedActionIndex,
            results = content.results,
            autotypeAvailable = autotypeAvailable,
        )

        QuickSearchState(
            query = queryField,
            queryHighlighting = if (input.hasAccounts) {
                input.queryHighlighting
            } else {
                QueryHighlighting.Empty
            },
            queryQualifierSuggestion = input.queryQualifierSuggestion?.text,
            onQueryQualifierSuggestion = input.queryQualifierSuggestion
                ?.let { suggestion ->
                    { rawQuery ->
                        applyVaultSearchQualifierSuggestion(
                            query = rawQuery,
                            suggestion = suggestion,
                        )
                    }
                },
            results = content.results
                .map { item ->
                    QuickSearchResultItem(
                        item = item,
                        selected = item.id == reconciledSelectedItemId,
                    )
                },
            emptyState = content.emptyState,
            selectedItem = selection.selectedResult,
            selectedItemId = reconciledSelectedItemId,
            defaultAction = selection.defaultAction,
            selectedActionIndex = selection.selectedActionIndex,
            actions = selection.actions,
            onSelectItem = { itemId ->
                if (selectedItemIdSink.value != itemId) {
                    selectedItemIdSink.value = itemId
                }
                selectedActionIndexSink.value = null
            },
            onMoveSelection = { direction ->
                val nextSelectedItemId = moveSelectedResultId(
                    currentSelectedItemId = reconciledSelectedItemId,
                    results = content.results,
                    direction = direction,
                )
                if (nextSelectedItemId != reconciledSelectedItemId) {
                    selectedItemIdSink.value = nextSelectedItemId
                    selectedActionIndexSink.value = null
                }
            },
            onMoveActionSelection = { direction ->
                selectedActionIndexSink.value = moveSelectedActionIndex(
                    currentSelectedActionIndex = selection.selectedActionIndex,
                    actions = selection.actionTypes,
                    direction = direction,
                )
            },
            onClearActionSelection = {
                selectedActionIndexSink.value = null
            },
        )
    }
}

private data class QuickSearchConfig(
    val concealFields: Boolean,
    val appIcons: Boolean,
    val websiteIcons: Boolean,
)

private data class QuickSearchContentInput(
    val items: List<VaultItem2.Item>?,
    val queryPair: Pair<TextCell, String>,
    val queryHighlighting: QueryHighlighting,
    val queryQualifierSuggestion: com.artemchep.keyguard.feature.home.vault.search.query.VaultSearchQualifierSuggestion?,
    val hasAccounts: Boolean,
)

private data class QuickSearchSelectionState(
    val selectedResult: QuickSearchResultItem?,
    val defaultAction: QuickSearchActionType?,
    val selectedActionIndex: Int?,
    val actions: List<QuickSearchAction>,
    val actionTypes: List<QuickSearchActionType>,
)

private fun RememberStateFlowScope.quickSearchAddAccountAction(
    hasAccounts: Boolean,
    bitwardenLoginRouteFactory: BitwardenLoginRouteFactory,
): ((AccountType) -> Unit)? = if (hasAccounts) {
    null
} else {
    { type ->
        val routeMain = when (type) {
            AccountType.BITWARDEN -> bitwardenLoginRouteFactory.create()
            AccountType.KEEPASS -> KeePassLoginRoute
        }
        val route = registerRouteResultReceiver(routeMain) {
            navigate(NavigationIntent.Pop)
        }
        navigate(NavigationIntent.NavigateToRoute(route))
    }
}

private suspend fun TranslatorScope.quickSearchSelectionState(
    selectedItemId: String?,
    reconciledSelectedItemId: String?,
    selectedActionIndex: Int?,
    results: List<VaultItem2.Item>,
    autotypeAvailable: Boolean,
): QuickSearchSelectionState {
    val selectedItem = results.firstOrNull { it.id == reconciledSelectedItemId }
    val selectedResult = selectedItem?.let { item ->
        QuickSearchResultItem(
            item = item,
            selected = true,
        )
    }
    val actionTypes = selectedItem
        ?.let { quickSearchActionTypes(it.source, autotypeAvailable) }
        .orEmpty()
    val reconciledSelectedActionIndex = selectedActionIndex
        ?.takeIf { reconciledSelectedItemId == selectedItemId }
        ?.takeIf { it in actionTypes.indices }
    val defaultAction = selectedItem
        ?.let { defaultQuickSearchActionType(it.source) }
    val actions = actionTypes
        .mapIndexed { index, actionType ->
            QuickSearchAction(
                type = actionType,
                title = quickSearchActionTitle(
                    actionType = actionType,
                    item = selectedItem,
                ),
                shortcut = quickSearchShortcut(actionType),
                selected = index == reconciledSelectedActionIndex,
            )
        }
    return QuickSearchSelectionState(
        selectedResult = selectedResult,
        defaultAction = defaultAction,
        selectedActionIndex = reconciledSelectedActionIndex,
        actions = actions,
        actionTypes = actionTypes,
    )
}

private val quickSearchComparator = Comparator<VaultItem2.Item> { a, b ->
    var result = 0
    if (result == 0) {
        result = -compareValues(a.favourite, b.favourite)
    }
    if (result == 0) {
        result = AlphabeticalSort.compare(a, b)
    }
    if (result == 0) {
        result = a.id.compareTo(b.id)
    }
    result
}

private suspend fun TranslatorScope.quickSearchActionTitle(
    actionType: QuickSearchActionType,
    item: VaultItem2.Item?,
): String = when (actionType) {
    QuickSearchActionType.Autotype -> translate(Res.string.quick_search_autotype)

    QuickSearchActionType.CopyPrimary -> quickSearchPrimaryCopy(item!!.source)?.type?.actionRes
        ?.let { translate(it) }

    QuickSearchActionType.CopySecret -> quickSearchSecretCopy(item!!.source)?.type?.actionRes
        ?.let { translate(it) }

    QuickSearchActionType.CopyOtp ->
        translate(Res.string.copy_otp_code)

    QuickSearchActionType.OpenInBrowser ->
        translate(Res.string.uri_action_launch_browser_title)
} ?: translate(Res.string.copy_value)
