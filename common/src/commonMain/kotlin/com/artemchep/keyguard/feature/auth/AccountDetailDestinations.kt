package com.artemchep.keyguard.feature.auth

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Domain
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.GetAuthRequests
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.feature.auth.storage.AccountStorageItems
import com.artemchep.keyguard.feature.auth.storage.AccountStorageRoute
import com.artemchep.keyguard.feature.auth.storage.accountStorageItems
import com.artemchep.keyguard.feature.authrequest.AuthRequestsRoute
import com.artemchep.keyguard.feature.authrequest.dropExpired
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.equivalentdomains.EquivalentDomainsRoute
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactory
import com.artemchep.keyguard.feature.home.vault.by
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRoute
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRouteFactory
import com.artemchep.keyguard.feature.home.vault.folders.FoldersRoute
import com.artemchep.keyguard.feature.home.vault.folders.FoldersRouteFactory
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.organizations.OrganizationsRoute
import com.artemchep.keyguard.feature.home.vault.organizations.OrganizationsRouteFactory
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.send.SendRouteFactory
import com.artemchep.keyguard.feature.send.by
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.auth_requests_title
import com.artemchep.keyguard.res.collections
import com.artemchep.keyguard.res.equivalent_domains
import com.artemchep.keyguard.res.folders
import com.artemchep.keyguard.res.items
import com.artemchep.keyguard.res.organizations
import com.artemchep.keyguard.res.sends
import com.artemchep.keyguard.ui.AnimatedTotalCounterBadge
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.icons.KeyguardOrganization
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.jetbrains.compose.resources.StringResource

internal class AccountCountRows(
    val destinations: List<VaultViewItem.Action>,
    val exports: VaultViewItem.QuickActions?,
    val requests: VaultViewItem.Action?,
    val domains: VaultViewItem.Action?,
)

/** Count and storage rows share the same sources and routes but update independently. */
internal class AccountDetailDestinations(
    private val db: VaultDatabaseManager,
    private val getCiphers: GetCiphers,
    private val getSends: GetSends,
    private val getFolders: GetFolders,
    private val getCollections: GetCollections,
    private val getOrganizations: GetOrganizations,
    private val getEquivalentDomains: GetEquivalentDomains,
    private val getAuthRequests: GetAuthRequests,
    private val vaultRoutes: VaultRouteFactory,
    private val sendRoutes: SendRouteFactory,
    private val foldersRoutes: FoldersRouteFactory,
    private val collectionsRoutes: CollectionsRouteFactory,
    private val organizationsRoutes: OrganizationsRouteFactory,
) {
    suspend fun storage(detail: AccountDetail): Flow<AccountStorageItems> {
        val account = detail.account
        if (account.type == AccountType.NATIVE) return flowOf(AccountStorageItems())
        return detail.binding.accountStorageItems(
            AccountStorageRoute(account.id.id, account.type),
            db,
            getCiphers,
            getSends,
            getOrganizations,
            vaultRoutes,
            sendRoutes,
        ).onStart { emit(AccountStorageItems()) }
    }

    fun counts(detail: AccountDetail): Flow<AccountCountRows> = with(detail.binding) {
        val account = detail.account
        val id = account.id
        val bitwarden = account.type == AccountType.BITWARDEN
        val vault = getCiphers().map { accountVaultCounts(it, id) }.distinctUntilChanged().map { counts ->
            val items =
                countRow(AccountItemIds.CIPHERS, Res.string.items, Icons.Outlined.KeyguardCipher, counts.total) {
                    vaultRoutes.by(account = account)
                }
            items to counts.exports(this, id, ::navigate)
        }
        val folders = getFolders().countWhere { it.accountId == id.id && !it.deleted }.map { count ->
            countRow(AccountItemIds.FOLDERS, Res.string.folders, Icons.Outlined.Folder, count) {
                foldersRoutes.create(FoldersRoute.Args(filter = DFilter.ById(id.id, DFilter.ById.What.ACCOUNT)))
            }
        }
        val destinations = if (bitwarden) bitwardenRows(account, folders) else folders.map { listOf(it) }
        // Watch has neither of these destinations. A pending request count must not block the profile.
        val requests = if (bitwarden && !CurrentPlatform.hasWatch()) {
            getAuthRequests(id).dropExpired()
                .map { it.getOrNull().orEmpty().size }
                .onStart { emit(0) }
                .distinctUntilChanged()
                .map { count ->
                    countRow(
                        AccountItemIds.AUTH_REQUESTS,
                        Res.string.auth_requests_title,
                        Icons.Outlined.PhonelinkLock,
                        count,
                        showZero = false,
                    ) { AuthRequestsRoute(id) }
                }
        } else {
            flowOf(null)
        }
        val domains = if (CurrentPlatform.hasWatch()) {
            flowOf(null)
        } else {
            getEquivalentDomains().countWhere { it.accountId == id.id && !it.excluded }.map { count ->
                if (count == 0) return@map null
                countRow("equivalent_domains", Res.string.equivalent_domains, Icons.Outlined.Domain, count) {
                    EquivalentDomainsRoute(EquivalentDomainsRoute.Args(accountId = id))
                }
            }
        }
        combine(vault, destinations, requests, domains) { (items, exports), more, pending, equivalent ->
            AccountCountRows(listOf(items) + more, exports, pending, equivalent)
        }
    }

    private fun DetailBinding.bitwardenRows(
        account: DAccount,
        folders: Flow<VaultViewItem.Action>,
    ): Flow<List<VaultViewItem.Action>> {
        val id = account.id
        val sends = getSends().countWhere { it.accountId == id.id }.map { count ->
            countRow(AccountItemIds.SENDS, Res.string.sends, Icons.AutoMirrored.Outlined.Send, count) {
                sendRoutes.by(account = account)
            }
        }
        val collections = getCollections().countWhere { it.accountId == id.id && !it.hidden }.map { count ->
            countRow(AccountItemIds.COLLECTIONS, Res.string.collections, Icons.Outlined.KeyguardCollection, count) {
                collectionsRoutes.create(CollectionsRoute.Args(accountId = id, organizationId = null))
            }
        }
        val organizations = getOrganizations().countWhere { it.accountId == id.id }.map { count ->
            countRow(
                AccountItemIds.ORGANIZATIONS,
                Res.string.organizations,
                Icons.Outlined.KeyguardOrganization,
                count,
            ) {
                organizationsRoutes.create(OrganizationsRoute.Args(accountId = id))
            }
        }
        return combine(sends, folders, collections, organizations) { send, folder, collection, organization ->
            listOf(send, folder, collection, organization)
        }
    }
}

private fun <T> Flow<List<T>>.countWhere(predicate: (T) -> Boolean) = map { it.count(predicate) }.distinctUntilChanged()

private suspend fun DetailBinding.countRow(
    id: String,
    title: StringResource,
    icon: ImageVector,
    count: Int,
    showZero: Boolean = true,
    destination: () -> Route,
) = VaultViewItem.Action(
    id = id,
    counter = count,
    title = translate(title),
    leading = {
        BadgedBox(badge = { AnimatedTotalCounterBadge(count) { showZero || it > 0 } }) {
            Icon(icon, null)
        }
    },
    trailing = { ChevronIcon() },
    onClick = { navigate(NavigationIntent.NavigateToRoute(destination())) },
)
