package com.artemchep.keyguard.feature.gpgagent.filter

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.CipherFilterContext
import com.artemchep.keyguard.common.model.GpgAgentFilter
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.service.gpgagent.GpgPublicKeyCatalog
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetGpgAgentFilter
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetTags
import com.artemchep.keyguard.common.usecase.PutGpgAgentFilter
import com.artemchep.keyguard.feature.agent.filter.KeyAgentFiltersState
import com.artemchep.keyguard.feature.agent.filter.keyAgentFiltersStateProducer
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
fun produceGpgAgentFiltersState() = with(currentKoinScope()) {
    produceGpgAgentFiltersState(
        filterContext = get(),
        getCipherFilters = get(),
        getGpgAgentFilter = get(),
        putGpgAgentFilter = get(),
        getCiphers = get(),
        getAccounts = get(),
        getProfiles = get(),
        getTags = get(),
        getFolders = get(),
        getCollections = get(),
        getOrganizations = get(),
    )
}

@Composable
fun produceGpgAgentFiltersState(
    filterContext: CipherFilterContext,
    getCipherFilters: GetCipherFilters,
    getGpgAgentFilter: GetGpgAgentFilter,
    putGpgAgentFilter: PutGpgAgentFilter,
    getCiphers: GetCiphers,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getTags: GetTags,
    getFolders: GetFolders,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
): Loadable<KeyAgentFiltersState> = produceScreenState(
    key = "gpg_agent_filters",
    initial = Loadable.Loading,
) {
    gpgAgentFiltersStateProducer(
        filterContext = filterContext,
        getCipherFilters = getCipherFilters,
        getGpgAgentFilter = getGpgAgentFilter,
        putGpgAgentFilter = putGpgAgentFilter,
        getCiphers = getCiphers,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getTags = getTags,
        getFolders = getFolders,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
    )
}

suspend fun RememberStateFlowScope.gpgAgentFiltersStateProducer(
    filterContext: CipherFilterContext,
    getCipherFilters: GetCipherFilters,
    getGpgAgentFilter: GetGpgAgentFilter,
    putGpgAgentFilter: PutGpgAgentFilter,
    getCiphers: GetCiphers,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getTags: GetTags,
    getFolders: GetFolders,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
): Flow<Loadable<KeyAgentFiltersState>> {
    val catalog = GpgPublicKeyCatalog.current
    return keyAgentFiltersStateProducer(
        filterContext = filterContext,
        getCipherFilters = getCipherFilters,
        savedFilters = getGpgAgentFilter(),
        createFilter = ::GpgAgentFilter,
        putFilter = putGpgAgentFilter,
        eligibleKeys = getCiphers().map { ciphers -> ciphers.filter { catalog.secretOrNull(it) != null } },
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getTags = getTags,
        getFolders = getFolders,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
    )
}
