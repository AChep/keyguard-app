package com.artemchep.keyguard.feature.sshagent.filter

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.CipherFilterContext
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.SshAgentFilter
import com.artemchep.keyguard.common.service.filter.GetCipherFilters
import com.artemchep.keyguard.common.service.sshagent.isEligibleForSshAgent
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetSshAgentFilter
import com.artemchep.keyguard.common.usecase.GetTags
import com.artemchep.keyguard.common.usecase.PutSshAgentFilter
import com.artemchep.keyguard.feature.agent.filter.KeyAgentFiltersState
import com.artemchep.keyguard.feature.agent.filter.keyAgentFiltersStateProducer
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
fun produceSshAgentFiltersState() = with(currentKoinScope()) {
    produceSshAgentFiltersState(
        filterContext = get(),
        getCipherFilters = get(),
        getSshAgentFilter = get(),
        putSshAgentFilter = get(),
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
fun produceSshAgentFiltersState(
    filterContext: CipherFilterContext,
    getCipherFilters: GetCipherFilters,
    getSshAgentFilter: GetSshAgentFilter,
    putSshAgentFilter: PutSshAgentFilter,
    getCiphers: GetCiphers,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getTags: GetTags,
    getFolders: GetFolders,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
): Loadable<KeyAgentFiltersState> = produceScreenState(
    key = "ssh_agent_filters",
    initial = Loadable.Loading,
) {
    sshAgentFiltersStateProducer(
        filterContext = filterContext,
        getCipherFilters = getCipherFilters,
        getSshAgentFilter = getSshAgentFilter,
        putSshAgentFilter = putSshAgentFilter,
        getCiphers = getCiphers,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getTags = getTags,
        getFolders = getFolders,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
    )
}

suspend fun RememberStateFlowScope.sshAgentFiltersStateProducer(
    filterContext: CipherFilterContext,
    getCipherFilters: GetCipherFilters,
    getSshAgentFilter: GetSshAgentFilter,
    putSshAgentFilter: PutSshAgentFilter,
    getCiphers: GetCiphers,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getTags: GetTags,
    getFolders: GetFolders,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
): Flow<Loadable<KeyAgentFiltersState>> {
    return keyAgentFiltersStateProducer(
        filterContext = filterContext,
        getCipherFilters = getCipherFilters,
        savedFilters = getSshAgentFilter(),
        createFilter = ::SshAgentFilter,
        putFilter = putSshAgentFilter,
        eligibleKeys = getCiphers().map { ciphers -> ciphers.filter { it.isEligibleForSshAgent() } },
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getTags = getTags,
        getFolders = getFolders,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
    )
}
