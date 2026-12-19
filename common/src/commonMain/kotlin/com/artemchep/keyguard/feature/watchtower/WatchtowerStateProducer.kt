package com.artemchep.keyguard.feature.watchtower

import androidx.compose.runtime.Composable
import arrow.core.identity
import arrow.core.partially1
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.CipherFilterContext
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.DNotificationChannel
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.formatH2
import com.artemchep.keyguard.common.model.isSkippedPinCode
import com.artemchep.keyguard.common.model.isWatchtowerEligible
import com.artemchep.keyguard.common.service.filter.AddCipherFilter
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.usecase.CipherDuplicatesCheck
import com.artemchep.keyguard.common.usecase.DismissNotificationsByChannel
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCheckPasskeys
import com.artemchep.keyguard.common.usecase.GetCheckPinPasswords
import com.artemchep.keyguard.common.usecase.GetCheckPwnedPasswords
import com.artemchep.keyguard.common.usecase.GetCheckPwnedServices
import com.artemchep.keyguard.common.usecase.GetCheckTwoFA
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetTags
import com.artemchep.keyguard.common.usecase.GetWatchtowerAlerts
import com.artemchep.keyguard.common.usecase.GetWatchtowerUnreadAlerts
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.crashlytics.crashlyticsMap
import com.artemchep.keyguard.feature.duplicates.DuplicatesRoute
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactory
import com.artemchep.keyguard.feature.home.vault.folders.FoldersRoute
import com.artemchep.keyguard.feature.home.vault.folders.FoldersRouteFactory
import com.artemchep.keyguard.feature.home.vault.screen.FilterParams
import com.artemchep.keyguard.feature.home.vault.screen.OurFilterResult
import com.artemchep.keyguard.feature.home.vault.screen.createFilter
import com.artemchep.keyguard.feature.home.vault.screen.createFilterItemsFlow
import com.artemchep.keyguard.feature.home.vault.search.filter.FilterHolder
import com.artemchep.keyguard.feature.home.vault.search.sort.PasswordSort
import com.artemchep.keyguard.feature.home.vault.watchtower
import com.artemchep.keyguard.feature.justdeleteme.directory.JustDeleteMeServicesRoute
import com.artemchep.keyguard.feature.justgetdata.directory.JustGetMyDataServicesRoute
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.passkeys.directory.PasskeysServicesRoute
import com.artemchep.keyguard.feature.tfa.directory.TwoFaServicesRoute
import com.artemchep.keyguard.feature.watchtower.alerts.WatchtowerAlertsRoute
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.buildContextItems
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.currentKoinScope

const val DISMISS_NOTIFICATIONS_DELAY_MS = 1000L

@Composable
fun produceWatchtowerState(
    args: WatchtowerRoute.Args,
) = with(currentKoinScope()) {
    produceWatchtowerState(
        filterContext = get(),
        addCipherFilter = get(),
        confirmationRouteFactory = get(),
        getCipherFilters = get(),
        args = args,
        getCiphers = get(),
        getAccounts = get(),
        getProfiles = get(),
        getFolders = get(),
        getTags = get(),
        getCollections = get(),
        getOrganizations = get(),
        getCheckPwnedPasswords = get(),
        getCheckPwnedServices = get(),
        getCheckTwoFA = get(),
        getCheckPasskeys = get(),
        getCheckPinPasswords = get(),
        getWatchtowerAlerts = get(),
        getWatchtowerUnreadAlerts = get(),
        cipherDuplicatesCheck = get(),
        dismissNotificationsByChannel = get(),
        foldersRouteFactory = get(),
        vaultRouteFactory = get(),
    )
}

private data class FilteredList<T>(
    val list: List<T>,
    val filterConfig: FilterHolder? = null,
)

private data class FilteredSet<T>(
    val set: Set<T>,
    val filterConfig: FilterHolder? = null,
)

private class WatchtowerUiException(
    msg: String,
    cause: Throwable,
) : RuntimeException(msg, cause)

@Composable
fun produceWatchtowerState(
    filterContext: CipherFilterContext,
    addCipherFilter: AddCipherFilter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    getCipherFilters: GetCipherFilters,
    args: WatchtowerRoute.Args,
    getCiphers: GetCiphers,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getFolders: GetFolders,
    getTags: GetTags,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    getCheckPwnedPasswords: GetCheckPwnedPasswords,
    getCheckPwnedServices: GetCheckPwnedServices,
    getCheckTwoFA: GetCheckTwoFA,
    getCheckPasskeys: GetCheckPasskeys,
    getCheckPinPasswords: GetCheckPinPasswords,
    getWatchtowerAlerts: GetWatchtowerAlerts,
    getWatchtowerUnreadAlerts: GetWatchtowerUnreadAlerts,
    cipherDuplicatesCheck: CipherDuplicatesCheck,
    dismissNotificationsByChannel: DismissNotificationsByChannel,
    foldersRouteFactory: FoldersRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
): WatchtowerState = produceScreenState(
    initial = WatchtowerState(),
    key = "watchtower",
    args = arrayOf(
        getCiphers,
    ),
) {
    watchtowerStateProducer(
        filterContext = filterContext,
        addCipherFilter = addCipherFilter,
        confirmationRouteFactory = confirmationRouteFactory,
        getCipherFilters = getCipherFilters,
        args = args,
        getCiphers = getCiphers,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getFolders = getFolders,
        getTags = getTags,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
        getCheckPwnedPasswords = getCheckPwnedPasswords,
        getCheckPwnedServices = getCheckPwnedServices,
        getCheckTwoFA = getCheckTwoFA,
        getCheckPasskeys = getCheckPasskeys,
        getCheckPinPasswords = getCheckPinPasswords,
        getWatchtowerAlerts = getWatchtowerAlerts,
        getWatchtowerUnreadAlerts = getWatchtowerUnreadAlerts,
        cipherDuplicatesCheck = cipherDuplicatesCheck,
        dismissNotificationsByChannel = dismissNotificationsByChannel,
        foldersRouteFactory = foldersRouteFactory,
        vaultRouteFactory = vaultRouteFactory,
    )
}

suspend fun RememberStateFlowScope.watchtowerStateProducer(
    filterContext: CipherFilterContext,
    addCipherFilter: AddCipherFilter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    getCipherFilters: GetCipherFilters,
    args: WatchtowerRoute.Args,
    getCiphers: GetCiphers,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getFolders: GetFolders,
    getTags: GetTags,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    getCheckPwnedPasswords: GetCheckPwnedPasswords,
    getCheckPwnedServices: GetCheckPwnedServices,
    getCheckTwoFA: GetCheckTwoFA,
    getCheckPasskeys: GetCheckPasskeys,
    getCheckPinPasswords: GetCheckPinPasswords,
    getWatchtowerAlerts: GetWatchtowerAlerts,
    getWatchtowerUnreadAlerts: GetWatchtowerUnreadAlerts,
    cipherDuplicatesCheck: CipherDuplicatesCheck,
    dismissNotificationsByChannel: DismissNotificationsByChannel,
    foldersRouteFactory: FoldersRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
): Flow<WatchtowerState> {
    // Dismiss all the notifications related to
    // the watchtower. You're on the watchtower
    // screen, so you must have seen all the alerts.
    isStartedFlow
        .filter { it }
        .onEach {
            delay(DISMISS_NOTIFICATIONS_DELAY_MS)
            dismissNotificationsByChannel(DNotificationChannel.WATCHTOWER)
                .bind()
        }
        .launchIn(screenScope)

    val storage = kotlin.run {
        val disk = loadDiskHandle(
            key = "cache",
        )
        PersistedStorage.InDisk(disk)
    }

    val ciphersRawFlow = filterHiddenProfiles(
        getProfiles = getProfiles,
        getCiphers = getCiphers,
        filter = args.filter,
    )
        .map { ciphers ->
            if (args.filter != null) {
                val predicate = args.filter.prepare(filterContext, ciphers)
                ciphers
                    .filter { predicate(it) }
            } else {
                ciphers
            }
        }
    val ciphersFlow = ciphersRawFlow
        .map { secrets ->
            secrets
                .filter { secret -> secret.isWatchtowerEligible }
        }
        .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)
    val foldersRawFlow = filterHiddenProfiles(
        getProfiles = getProfiles,
        getFolders = getFolders,
        filter = args.filter,
    )
        .map { folders ->
            if (args.filter != null) {
                val predicate = args.filter.prepareFolders(filterContext, folders)
                folders
                    .filter { predicate(it) }
            } else {
                folders
            }
        }
    val foldersFlow = foldersRawFlow
        .map { folders ->
            folders
                .filter { folder -> !folder.deleted }
        }
        .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)

    val filterResult = createFilter(addCipherFilter, confirmationRouteFactory)

    fun filteredCiphers(ciphersFlow: Flow<List<DSecret>>) = ciphersFlow
        .map {
            FilteredList(
                list = it,
            )
        }
        .combine(
            flow = filterResult.filterFlow,
        ) { state, filterConfig ->
            // Fast path: if the there are no filters, then
            // just return original list of items.
            if (filterConfig.state.isEmpty()) {
                return@combine state.copy(
                    filterConfig = filterConfig,
                )
            }

            val filteredItems = kotlin.run {
                val allItems = state.list
                val predicate = filterConfig.filter.prepare(filterContext, allItems)
                allItems.filter(predicate)
            }
            state.copy(
                list = filteredItems,
                filterConfig = filterConfig,
            )
        }
        .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)

    fun filteredFolders(foldersFlow: Flow<List<DFolder>>) = foldersFlow
        .map {
            FilteredList(
                list = it,
            )
        }
        .combine(
            flow = filterResult.filterFlow,
        ) { state, filterConfig ->
            // Fast path: if the there are no filters, then
            // just return original list of items.
            if (filterConfig.state.isEmpty()) {
                return@combine state.copy(
                    filterConfig = filterConfig,
                )
            }

            val filteredItems = kotlin.run {
                val allItems = state.list
                val predicate = filterConfig.filter.prepareFolders(filterContext, allItems)
                allItems.filter(predicate)
            }
            state.copy(
                list = filteredItems,
                filterConfig = filterConfig,
            )
        }
        .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)

    val filteredCiphersFlow = filteredCiphers(
        ciphersFlow = ciphersFlow,
    )
    val filteredCiphersIdsFlow = filteredCiphersFlow
        .map { holder ->
            val set = holder.list
                .asSequence()
                .map { cipher -> cipher.id }
                .toHashSet()
            FilteredSet(
                set = set,
                filterConfig = holder.filterConfig,
            )
        }
        .distinctUntilChanged()
        .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)
    val filteredTrashedCiphersFlow = filteredCiphers(
        ciphersFlow = ciphersRawFlow
            .map { secrets ->
                secrets
                    .filter { secret -> secret.deleted }
            },
    )

    val filteredFoldersFlow = filteredFolders(
        foldersFlow = foldersFlow,
    )

    val filterFlow = createFilterItemsFlow(
        getCipherFilters = getCipherFilters,
        outputGetter = ::identity,
        outputFlow = filteredCiphersFlow
            .map { state ->
                state.list
            },
        accountGetter = ::identity,
        accountFlow = getAccounts(),
        profileFlow = getProfiles(),
        cipherGetter = ::identity,
        cipherFlow = ciphersFlow,
        folderGetter = ::identity,
        folderFlow = getFolders(),
        tagGetter = ::identity,
        tagFlow = getTags(),
        collectionGetter = ::identity,
        collectionFlow = getCollections(),
        organizationGetter = ::identity,
        organizationFlow = getOrganizations(),
        input = filterResult,
        params = FilterParams(
            section = FilterParams.Section(
                misc = false,
                type = false,
                custom = false,
            ),
        ),
    )
        .stateIn(this, SharingStarted.WhileSubscribed(), OurFilterResult())

    class CreateAlertScope(
        val cacheAllCounter: (Int?, Int) -> Unit,
    )

    fun <R, T> internalCreateAlertStateFlow(
        key: String,
        enabledFlow: Flow<Boolean>,
        onFlow: CreateAlertScope.() -> Flow<T?>,
        onCreate: (R?, Int, Int) -> T,
    ): StateFlow<Loadable<T?>> {
        // The disk persistence round-trips through JSON, which has no Int/Long
        // distinction, so a restored whole number always comes back as a Long.
        // Type the persisted form as Number and coerce via toInt(); otherwise
        // reading the Int-typed value forces a Long -> Int downcast that crashes
        // (notably on Kotlin/Native, where the cast is checked).
        //
        // The type arguments have to be explicit: S is inferred from the serialize
        // lambda's return type, so an identity serializer pins S to Int no matter how
        // the deserialize parameter is declared.
        val cachedCounterSink = mutablePersistedFlow<Int, Number>(
            key = "active.$key",
            storage = storage,
            serialize = { _, value -> value },
            deserialize = { _, value -> value.toInt() },
            initialValue = { -1 },
        )
        // Start with displaying cached counter, and then load
        // the actual value.
        val initialValue = kotlin.run {
            val cachedCounter = cachedCounterSink.value
            if (cachedCounter >= 0) {
                val state = onCreate(null, cachedCounter, 0)
                Loadable.Ok(state)
            } else {
                Loadable.Loading
            }
        }
        val scope = CreateAlertScope(
            cacheAllCounter = { revision, counter ->
                if (revision == null || revision == 0) {
                    cachedCounterSink.value = counter
                }
            },
        )
        return enabledFlow
            .distinctUntilChanged()
            .flatMapLatest { enabled ->
                if (!enabled) {
                    // Reset the cache when the feature is
                    // not enabled.
                    cachedCounterSink.value = -1

                    val result = Loadable.Ok(null)
                    return@flatMapLatest flowOf(result)
                }

                scope.onFlow()
                    .map { model ->
                        Loadable.Ok(model)
                    }
            }
            .crashlyticsMap(
                transform = { e ->
                    val msg = "Failed to process '$key' metric!"
                    WatchtowerUiException(msg, e)
                },
                orElse = { Loadable.Ok(null) },
            )
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = initialValue,
            )
    }

    fun <S, T> internalCreateGenericAlertStateFlow(
        source: Flow<FilteredList<S>>,
        key: String,
        enabledFlow: Flow<Boolean>,
        counterFlow: (FilteredList<S>) -> Flow<Int>,
        alertsFlow: (FilteredList<S>) -> Flow<Int>,
        onCreate: (FilteredList<S>?, Int, Int) -> T,
    ): StateFlow<Loadable<T?>> = internalCreateAlertStateFlow(
        key = key,
        enabledFlow = enabledFlow,
        onFlow = {
            source
                .flatMapLatest { holder ->
                    counterFlow(holder)
                        .onEach {
                            val revision = holder.filterConfig?.id
                            cacheAllCounter(revision, it)
                        }
                        .combine(
                            alertsFlow(holder),
                        ) { count, alerts ->
                            onCreate(holder, count, alerts)
                        }
                }
        },
        onCreate = onCreate,
    )

    fun <T> createCipherAlertStateFlow(
        key: String,
        type: DWatchtowerAlertType,
        enabledFlow: Flow<Boolean> = flowOf(true),
        onCreate: (FilteredSet<String>?, Int, Int) -> T,
    ): StateFlow<Loadable<T?>> = internalCreateAlertStateFlow(
        key = key,
        enabledFlow = enabledFlow,
        onFlow = {
            combine(
                filteredCiphersIdsFlow,
                getWatchtowerAlerts(),
            ) { holder, allAlerts ->
                var all = 0
                var unread = 0
                allAlerts.forEach { alert ->
                    if (alert.type != type || alert.cipherId.id !in holder.set) {
                        return@forEach
                    }

                    all += 1
                    if (!alert.read) {
                        unread += 1
                    }
                }

                // Cache the result
                val revision = holder.filterConfig?.id
                cacheAllCounter(revision, all)

                onCreate(holder, all, unread)
            }
        },
        onCreate = onCreate,
    )

    fun <S, T> createGenericAlertStateFlow(
        source: Flow<FilteredList<S>>,
        key: String,
        enabledFlow: Flow<Boolean> = flowOf(true),
        counterBlock: suspend (FilteredList<S>) -> Int,
        onCreate: (FilteredList<S>?, Int, Int) -> T,
    ) = internalCreateGenericAlertStateFlow(
        source = source,
        key = key,
        enabledFlow = enabledFlow,
        counterFlow = { holder ->
            flow {
                val count = counterBlock(holder)
                emit(count)
            }
        },
        alertsFlow = { holder ->
            flowOf(0)
        },
        onCreate = onCreate,
    )

    //
    // Password strength
    //

    suspend fun onClickPasswordStrength(
        filter: DFilter,
        score: PasswordStrength.Score,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(score.formatH2()),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByPasswordStrength(score),
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val passwordStrengthFlow = combine(
        filteredCiphersFlow,
        getWatchtowerUnreadAlerts(),
        getCheckPinPasswords(),
    ) { holder, alerts, checkPinPasswords ->
        // With the PIN checks off, the PIN passwords are left
        // unrated, same as the items without a password.
        val ciphers = holder.list
            .filterNot { it.login?.password.isSkippedPinCode(checkPinPasswords) }
        val new = alerts
            .count { alert ->
                if (alert.type != DWatchtowerAlertType.WEAK_PASSWORD) {
                    return@count false
                }
                val exists = ciphers
                    .any { it.id == alert.cipherId.id }
                return@count exists
            }
        val items = ciphers
            .mapNotNull { secret -> secret.login?.passwordStrength?.score }
            .groupBy { it }
            .mapValues {
                it.value.size
            }
            .run {
                val m = toMutableMap()
                m.getOrPut(PasswordStrength.Score.VeryStrong) { 0 }
                m.getOrPut(PasswordStrength.Score.Strong) { 0 }
                m.getOrPut(PasswordStrength.Score.Good) { 0 }
                m.getOrPut(PasswordStrength.Score.Fair) { 0 }
                m.getOrPut(PasswordStrength.Score.Weak) { 0 }
                m
            }
            .map {
                val onClick = if (it.value > 0) {
                    val filter = holder.filterConfig?.filter
                        ?: DFilter.All
                    onClick {
                        onClickPasswordStrength(
                            filter = filter,
                            score = it.key,
                        )
                    }
                } else {
                    null
                }
                val new = if (it.key == PasswordStrength.Score.Weak) {
                    new
                } else 0
                WatchtowerState.Content.PasswordStrength.Item(
                    score = it.key,
                    count = it.value,
                    new = new,
                    onClick = onClick,
                )
            }
            .sortedByDescending { it.score }
        // If none of the items have a password strength score
        // then just hide the whole section.
        if (items.all { it.count == 0 }) {
            return@combine Loadable.Ok(null)
        }

        val state = WatchtowerState.Content.PasswordStrength(
            revision = holder.filterConfig?.id ?: 0,
            items = items,
        )
        Loadable.Ok(state)
    }
        .crashlyticsMap(
            transform = { e ->
                val msg = "Failed to process password strength list!"
                WatchtowerUiException(msg, e)
            },
            orElse = { Loadable.Ok(null) },
        )
        .persistingStateIn(
            scope = screenScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = Loadable.Loading,
        )

    //
    // Unread
    //

    fun onClickUnreadThreats(
        filter: DFilter,
    ) {
        val route = WatchtowerAlertsRoute(
            args = WatchtowerAlertsRoute.Args(
                filter = filter,
            ),
        )
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    val unreadThreatsFlow = combine(
        filteredCiphersFlow,
        getWatchtowerUnreadAlerts(),
    ) { holder, unread ->
        val count = unread
            .asSequence()
            .filter { alert ->
                holder.list
                    .any { it.id == alert.cipherId.id }
            }
            .count()
        val state = if (count > 0) {
            val filter = holder.filterConfig?.filter
                ?: DFilter.All
            WatchtowerState.Content.UnreadThreats(
                revision = holder.filterConfig?.id ?: 0,
                count = count,
                onClick = ::onClickUnreadThreats
                    .partially1(filter),
            )
        } else {
            null
        }
        Loadable.Ok(state)
    }
        .persistingStateIn(
            scope = screenScope,
            started = SharingStarted.WhileSubscribed(),
        )

    //
    // Security
    //

    suspend fun onClickPasswordPwned(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_pwned_passwords_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByPasswordPwned,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val passwordPwnedFlow = createCipherAlertStateFlow(
        key = DFilter.ByPasswordPwned.key,
        type = DWatchtowerAlertType.PWNED_PASSWORD,
        enabledFlow = getCheckPwnedPasswords(),
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickPasswordPwned(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.PwnedPasswords(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickUnsecureWebsites(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_unsecure_websites_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByUnsecureWebsites,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val unsecureWebsitesFlow = createCipherAlertStateFlow(
        key = DFilter.ByUnsecureWebsites.key,
        type = DWatchtowerAlertType.UNSECURE_WEBSITE,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickUnsecureWebsites(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.UnsecureWebsites(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickDuplicateWebsites(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_duplicate_websites_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByDuplicateWebsites,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val duplicateWebsitesFlow = createCipherAlertStateFlow(
        key = DFilter.ByDuplicateWebsites.key,
        type = DWatchtowerAlertType.DUPLICATE_URIS,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickDuplicateWebsites(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.DuplicateWebsites(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickBroadWebsites(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_broad_websites_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByBroadWebsites,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val broadWebsitesFlow = createCipherAlertStateFlow(
        key = DFilter.ByBroadWebsites.key,
        type = DWatchtowerAlertType.BROAD_URIS,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickBroadWebsites(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.BroadWebsites(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickTfaWebsites(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_inactive_2fa_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByTfaWebsites,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val inactiveTwoFactorAuthFlow = createCipherAlertStateFlow(
        key = DFilter.ByTfaWebsites.key,
        type = DWatchtowerAlertType.TWO_FA_WEBSITE,
        enabledFlow = getCheckTwoFA(),
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickTfaWebsites(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.InactiveTwoFactorAuth(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickPasskeyWebsites(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_inactive_passkey_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByPasskeyWebsites,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val inactivePasskeyFlow = createCipherAlertStateFlow(
        key = DFilter.ByPasskeyWebsites.key,
        type = DWatchtowerAlertType.PASSKEY_WEBSITE,
        enabledFlow = getCheckPasskeys(),
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickPasskeyWebsites(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.InactivePasskey(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickPasswordReused(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_reused_passwords_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByPasswordDuplicates,
                        filter,
                        args.filter,
                    ),
                ),
                sort = PasswordSort,
            ),
        )
        navigate(intent)
    }

    val passwordReusedFlow = createGenericAlertStateFlow(
        source = filteredCiphersFlow,
        key = DFilter.ByPasswordDuplicates.key,
        counterBlock = { holder ->
            val count = DFilter.ByPasswordDuplicates.count(filterContext, holder.list)
            count
        },
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickPasswordReused(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.ReusedPasswords(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickWeakSshKeys(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_weak_ssh_keys_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByWeakSshKeys,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val weakSshKeysFlow = createCipherAlertStateFlow(
        key = DFilter.ByWeakSshKeys.key,
        type = DWatchtowerAlertType.WEAK_SSH_KEY,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickWeakSshKeys(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.WeakSshKeys(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickUnusableTfa(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_unusable_2fa_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByUnusableTfa,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val unusableTwoFactorAuthFlow = createCipherAlertStateFlow(
        key = DFilter.ByUnusableTfa.key,
        type = DWatchtowerAlertType.TWO_FA_UNUSABLE,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickUnusableTfa(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.UnusableTwoFactorAuth(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickUnusableSshCertificates(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_unusable_ssh_certificates_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByUnusableSshCertificates,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val unusableSshCertificatesFlow = createCipherAlertStateFlow(
        key = DFilter.ByUnusableSshCertificates.key,
        type = DWatchtowerAlertType.SSH_CERTIFICATE_UNUSABLE,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickUnusableSshCertificates(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.UnusableSshCertificates(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickUnusableGpgKeys(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_unusable_gpg_keys_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByUnusableGpgKeys,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val unusableGpgKeysFlow = createCipherAlertStateFlow(
        key = DFilter.ByUnusableGpgKeys.key,
        type = DWatchtowerAlertType.GPG_KEY_UNUSABLE,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickUnusableGpgKeys(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.UnusableGpgKeys(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickWeakGpgKeys(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_weak_gpg_keys_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByWeakGpgKeys,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val weakGpgKeysFlow = createCipherAlertStateFlow(
        key = DFilter.ByWeakGpgKeys.key,
        type = DWatchtowerAlertType.WEAK_GPG_KEY,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickWeakGpgKeys(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.WeakGpgKeys(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickGpgKeyPublishing(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_gpg_key_publishing_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByGpgKeyPublishing,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val gpgKeyPublishingFlow = createCipherAlertStateFlow(
        key = DFilter.ByGpgKeyPublishing.key,
        type = DWatchtowerAlertType.GPG_KEY_PUBLISHING,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickGpgKeyPublishing(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.GpgKeyPublishing(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickWebsitePwned(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_vulnerable_accounts_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByWebsitePwned,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val websitePwnedFlow = createCipherAlertStateFlow(
        key = DFilter.ByWebsitePwned.key,
        type = DWatchtowerAlertType.PWNED_WEBSITE,
        enabledFlow = getCheckPwnedServices(),
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickWebsitePwned(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.PwnedWebsites(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )
    val accountCompromisedFlow = createGenericAlertStateFlow(
        source = filteredCiphersFlow,
        key = DFilter.ByWebsitePwned.key,
        counterBlock = { holder ->
            val count = DFilter.ByWebsitePwned.count(filterContext, holder.list)
            count
        },
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickWebsitePwned(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.CompromisedAccounts(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    //
    // Maintenance
    //

    fun onClickDuplicates(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            DuplicatesRoute(
                args = DuplicatesRoute.Args(
                    filter = filter,
                ),
            ),
        )
        navigate(intent)
    }

    val duplicateItemsFlow = createGenericAlertStateFlow(
        source = filteredCiphersFlow,
        key = "by_duplicate",
        counterBlock = { holder ->
            val groups =
                cipherDuplicatesCheck(holder.list, CipherDuplicatesCheck.Sensitivity.NORMAL)
            val count = groups.size
            count
        },
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                ::onClickDuplicates
                    .partially1(filter)
            } else {
                null
            }
            WatchtowerState.Content.DuplicateItems(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickIncomplete(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_incomplete_items_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByIncomplete,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val incompleteItemsFlow = createCipherAlertStateFlow(
        key = DFilter.ByIncomplete.key,
        type = DWatchtowerAlertType.INCOMPLETE,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickIncomplete(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.IncompleteItems(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickExpiring(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_expiring_items_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        DFilter.ByExpiring,
                        filter,
                        args.filter,
                    ),
                ),
            ),
        )
        navigate(intent)
    }

    val expiringItemsFlow = createCipherAlertStateFlow(
        key = DFilter.ByExpiring.key,
        type = DWatchtowerAlertType.EXPIRING,
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickExpiring(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.ExpiringItems(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    suspend fun onClickTrash(
        filter: DFilter,
    ) {
        val intent = NavigationIntent.NavigateToRoute(
            vaultRouteFactory.watchtower(
                title = translate(Res.string.watchtower_item_trashed_items_title),
                subtitle = translate(Res.string.watchtower_header_title),
                filter = DFilter.And(
                    filters = listOfNotNull(
                        filter,
                        args.filter,
                    ),
                ),
                trash = true,
            ),
        )
        navigate(intent)
    }

    val trashedItemsFlow = createGenericAlertStateFlow(
        source = filteredTrashedCiphersFlow,
        key = "by_trash",
        counterBlock = { holder ->
            val count = holder.list.size
            count
        },
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                onClick {
                    onClickTrash(
                        filter = filter,
                    )
                }
            } else {
                null
            }
            WatchtowerState.Content.TrashedItems(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                onClick = onClick,
            )
        },
    )

    fun onClickEmpty(
        filter: DFilter,
    ) {
        val route = foldersRouteFactory.create(
            args = FoldersRoute.Args(
                filter = DFilter.And(
                    filters = listOfNotNull(
                        filter,
                        args.filter,
                    ),
                ),
                empty = true,
            ),
        )
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    val emptyItemsFlow = createGenericAlertStateFlow(
        source = filteredFoldersFlow
            .combine(
                // Archived items still occupy their folder.
                ciphersRawFlow
                    .map { list ->
                        list
                            .asSequence()
                            .filter { !it.deleted }
                            .map { it.folderId }
                            .toSet()
                    }
                    .distinctUntilChanged(),
            ) { holder, usedFolderIds ->
                val filteredFolders = holder
                    .list
                    .filter { folder ->
                        val isEmpty = folder.id !in usedFolderIds
                        isEmpty
                    }
                holder.copy(list = filteredFolders)
            },
        key = "by_empty_folder",
        counterBlock = { holder ->
            val count = holder.list.size
            count
        },
        onCreate = { holder, count, new ->
            val onClick = if (count > 0) {
                val filter = holder?.filterConfig?.filter
                    ?: DFilter.All
                ::onClickEmpty
                    .partially1(filter)
            } else {
                null
            }
            WatchtowerState.Content.EmptyItems(
                revision = holder?.filterConfig?.id ?: 0,
                count = count,
                new = new,
                onClick = onClick,
            )
        },
    )

    val content = WatchtowerState.Content(
        unreadThreats = unreadThreatsFlow,
        unsecureWebsites = unsecureWebsitesFlow,
        duplicateWebsites = duplicateWebsitesFlow,
        broadWebsites = broadWebsitesFlow,
        inactiveTwoFactorAuth = inactiveTwoFactorAuthFlow,
        unusableTwoFactorAuth = unusableTwoFactorAuthFlow,
        inactivePasskey = inactivePasskeyFlow,
        accountCompromised = accountCompromisedFlow,
        pwned = passwordPwnedFlow,
        pwnedWebsites = websitePwnedFlow,
        reused = passwordReusedFlow,
        weakSshKeys = weakSshKeysFlow,
        unusableSshCertificates = unusableSshCertificatesFlow,
        unusableGpgKeys = unusableGpgKeysFlow,
        weakGpgKeys = weakGpgKeysFlow,
        gpgKeyPublishing = gpgKeyPublishingFlow,
        incompleteItems = incompleteItemsFlow,
        expiringItems = expiringItemsFlow,
        duplicateItems = duplicateItemsFlow,
        trashedItems = trashedItemsFlow,
        emptyItems = emptyItemsFlow,
        strength = passwordStrengthFlow,
    )
    val actionsFlow = combine(
        getCheckTwoFA(),
        getCheckPasskeys(),
    ) { checkTwoFa, checkPasskeys ->
        val actions = buildContextItems {
            section {
                if (checkTwoFa) {
                    this += TwoFaServicesRoute.actionOrNull(
                        translator = this@watchtowerStateProducer,
                        navigate = ::navigate,
                    )
                }
                if (checkPasskeys) {
                    this += PasskeysServicesRoute.actionOrNull(
                        translator = this@watchtowerStateProducer,
                        navigate = ::navigate,
                    )
                }
                this += JustGetMyDataServicesRoute.actionOrNull(
                    translator = this@watchtowerStateProducer,
                    navigate = ::navigate,
                )
                this += JustDeleteMeServicesRoute.actionOrNull(
                    translator = this@watchtowerStateProducer,
                    navigate = ::navigate,
                )
            }
        }
        actions
    }
    return filterFlow
        .combine(actionsFlow) { filterState, actions ->
            WatchtowerState(
                revision = filterState.rev,
                content = Loadable.Ok(content),
                filter = WatchtowerState.Filter(
                    items = filterState.items,
                    onClear = filterState.onClear,
                    onSave = filterState.onSave,
                ),
                actions = actions,
            )
        }
}
