package com.artemchep.keyguard.feature.agent.filter

import arrow.core.identity
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.CipherFilterContext
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.KeyAgentFilter
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.filterCiphers
import com.artemchep.keyguard.common.model.withoutEmptySections
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetTags
import com.artemchep.keyguard.feature.home.vault.screen.FilterParams
import com.artemchep.keyguard.feature.home.vault.screen.OurFilterResult
import com.artemchep.keyguard.feature.home.vault.screen.createCipherFilter
import com.artemchep.keyguard.feature.home.vault.screen.createFilterItemsFlow
import com.artemchep.keyguard.feature.home.vault.search.filter.FilterHolder
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.onClick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn

internal suspend fun <F : KeyAgentFilter> RememberStateFlowScope.keyAgentFiltersStateProducer(
    filterContext: CipherFilterContext,
    getCipherFilters: GetCipherFilters,
    savedFilters: Flow<F>,
    createFilter: (Map<String, Set<DFilter.Primitive>>) -> F,
    putFilter: (F) -> IO<Unit>,
    eligibleKeys: Flow<List<DSecret>>,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getTags: GetTags,
    getFolders: GetFolders,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
): Flow<Loadable<KeyAgentFiltersState>> {
    val saved = savedFilters.map { it.state.withoutEmptySections() }.distinctUntilChanged()
    val initial = saved.first()
    // The saved filter seeds a new editor only. A restored draft, even an empty one, takes precedence.
    val input = createCipherFilter(key = "pending_filter", initial = FilterHolder(initial))
    val pending = input.filterFlow
        .map { createFilter(it.state.withoutEmptySections()) }
        .distinctUntilChanged()
    val keys = eligibleKeys.distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)
    val preview = previewAgentKeys(filterContext, keys, pending)

    val filterListFlow = createFilterItemsFlow(
        getCipherFilters = getCipherFilters,
        outputGetter = ::identity,
        outputFlow = preview,
        accountGetter = ::identity,
        accountFlow = getAccounts(),
        profileFlow = getProfiles(),
        cipherGetter = ::identity,
        cipherFlow = keys,
        tagGetter = ::identity,
        tagFlow = getTags(),
        folderGetter = ::identity,
        folderFlow = getFolders(),
        collectionGetter = ::identity,
        collectionFlow = getCollections(),
        organizationGetter = ::identity,
        organizationFlow = getOrganizations(),
        input = input,
        params = FilterParams(section = FilterParams.Section(misc = false, custom = false)),
    )
        .stateIn(this, SharingStarted.WhileSubscribed(), OurFilterResult())

    val reset = onClick { input.onClear() }
    return combine(
        filterListFlow,
        preview.map { it.size }.distinctUntilChanged(),
        saved.stateIn(screenScope, SharingStarted.WhileSubscribed(), initial),
        pending,
    ) { list, count, current, draft ->
        val onSave = if (draft.state != current) {
            onClick {
                putFilter(draft).launchIn(appScope)
                navigatePopSelf()
            }
        } else {
            null
        }
        Loadable.Ok(
            KeyAgentFiltersState(
                count = count,
                filters = list.items,
                onSave = onSave,
                onReset = reset.takeIf { draft.isActive },
            ),
        )
    }.flowOn(Dispatchers.Default)
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun RememberStateFlowScope.previewAgentKeys(
    context: CipherFilterContext,
    keys: Flow<List<DSecret>>,
    pending: Flow<KeyAgentFilter>,
): Flow<List<DSecret>> = combine(keys, pending) { ciphers, filter -> ciphers to filter }
    .mapLatest { (ciphers, filter) -> filter.filterCiphers(context, ciphers) }
    .distinctUntilChanged()
    .flowOn(Dispatchers.Default)
    .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)
