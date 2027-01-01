package com.artemchep.keyguard.feature.auth

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetMetas
import com.artemchep.keyguard.common.usecase.PutAccountColorById
import com.artemchep.keyguard.common.usecase.PutAccountMasterPasswordHintById
import com.artemchep.keyguard.common.usecase.PutAccountNameById
import com.artemchep.keyguard.common.usecase.PutProfileHidden
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.RemoveAccountById
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactory
import com.artemchep.keyguard.feature.auth.certificate.AccountClientCertificateRoute
import com.artemchep.keyguard.feature.auth.certificate.ClientCertificateStatus
import com.artemchep.keyguard.feature.auth.certificate.status
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.detail.detailAvatars
import com.artemchep.keyguard.feature.detail.produceDetailState
import com.artemchep.keyguard.feature.detail.whileDetailCurrent
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.settings.accounts.model.addableAccountTypes
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.isCustom
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsService
import com.artemchep.keyguard.provider.bitwarden.transport.describeFlow
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.addaccount_mutual_tls_status_failed
import com.artemchep.keyguard.res.attachment_preview_pem_status_not_yet_valid_title
import com.artemchep.keyguard.res.client_certificate
import com.artemchep.keyguard.res.client_certificate_not_configured
import com.artemchep.keyguard.res.client_certificate_system_missing
import com.artemchep.keyguard.res.expired
import com.artemchep.keyguard.res.expiring_soon
import com.artemchep.keyguard.ui.icons.ChevronIcon
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import org.koin.compose.currentKoinScope
import org.koin.core.scope.Scope
import kotlin.time.Clock

@Composable
fun accountState(accountId: AccountId): AccountViewState = with(currentKoinScope()) {
    produceDetailState(
        screen = "account:$accountId",
        initial = AccountViewState(),
    ) {
        accountStateProducer(
            screen = this,
            accountId = accountId,
            includeNative = AccountType.NATIVE in addableAccountTypes(),
        )
    }
}

/** Compose and the headless Apple adapter use the same vault-scoped dependencies. */
suspend fun Scope.accountStateProducer(
    screen: RememberStateFlowScope,
    accountId: AccountId,
    includeNative: Boolean,
): Flow<AccountViewState> {
    val db = get<VaultDatabaseManager>()
    val getCiphers = get<GetCiphers>()
    val getCollections = get<GetCollections>()
    val dateFormatter = get<DateFormatter>()
    return screen.accountStateProducer(
        accountId = accountId,
        source = AccountDetailSource(db, get(), detailAvatars(), get()),
        destinations = AccountDetailDestinations(
            db = db,
            getCiphers = getCiphers,
            getSends = get(),
            getFolders = get(),
            getCollections = getCollections,
            getOrganizations = get(),
            getEquivalentDomains = get(),
            getAuthRequests = get(),
            vaultRoutes = get(),
            sendRoutes = get(),
            foldersRoutes = get(),
            collectionsRoutes = get(),
            organizationsRoutes = get(),
        ),
        native = if (includeNative) {
            AccountNativeServices(
                host = get(),
                people = get(),
                kit = get(),
                discard = get(),
                presence = get(),
                sync = get(),
                hasLinkedDevices = get<LinkedVaultInvitations>().hasLinkedDevices,
                fingerprints = get(),
                storage = get(),
                getCollections = getCollections,
                getCiphers = getCiphers,
                dateFormatter = dateFormatter,
            )
        } else {
            null
        },
        queueSyncById = get(),
        syncSupervisor = get(),
        dateFormatter = dateFormatter,
        removeAccountById = get(),
        putAccountNameById = get(),
        putAccountColorById = get(),
        putAccountMasterPasswordHintById = get(),
        putProfileHidden = get(),
        getMetas = get(),
        bitwardenLoginRouteFactory = get(),
        confirmationRouteFactory = get(),
        mutualTlsService = get(),
        repairKeePass = get(),
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun RememberStateFlowScope.accountStateProducer(
    accountId: AccountId,
    source: AccountDetailSource,
    destinations: AccountDetailDestinations,
    native: AccountNativeServices?,
    queueSyncById: QueueSyncById,
    syncSupervisor: SupervisorRead,
    dateFormatter: DateFormatter,
    removeAccountById: RemoveAccountById,
    putAccountNameById: PutAccountNameById,
    putAccountColorById: PutAccountColorById,
    putAccountMasterPasswordHintById: PutAccountMasterPasswordHintById,
    putProfileHidden: PutProfileHidden,
    getMetas: GetMetas,
    bitwardenLoginRouteFactory: BitwardenLoginRouteFactory,
    confirmationRouteFactory: ConfirmationRouteFactory,
    mutualTlsService: MutualTlsService,
    repairKeePass: RepairKeePassAccount,
): Flow<AccountViewState> {
    val current = source.open(this, accountId)
    return current.flatMapLatest { detail ->
        if (detail == null) return@flatMapLatest flowOf(AccountViewState(AccountViewState.Content.NotFound))
        val actions = AccountDetailActions(
            detail = detail,
            queueSyncById = queueSyncById,
            removeAccountById = removeAccountById,
            putProfileHidden = putProfileHidden,
            putAccountNameById = putAccountNameById,
            putAccountMasterPasswordHintById = putAccountMasterPasswordHintById,
            putAccountColorById = putAccountColorById,
            bitwardenLoginRouteFactory = bitwardenLoginRouteFactory,
            // Sign-in replaces the binding. Returning belongs to the screen, even between
            // retiring the previous login and publishing its replacement.
            onSignedIn = {
                if (screenScope.isActive && current.value?.account?.type == AccountType.BITWARDEN) {
                    navigate(NavigationIntent.PopById(screenId))
                }
            },
            repairKeePass = repairKeePass,
            confirmationRouteFactory = confirmationRouteFactory,
        )
        val profiles = detail.profileRows(actions, dateFormatter)
        val sync = detail.syncRows(getMetas, syncSupervisor, dateFormatter, actions)
        val nativeRows = native?.observe(detail, actions)
            ?: flowOf(AccountNativeRows())
        // The menu, recovery action and status card must agree within each emission.
        val header = combine(profiles, sync, nativeRows) { profile, status, extras ->
            val menu = actions.menu(profile.profile, status, extras)
            AccountHeader(profile, status, extras, menu)
        }
        AccountDetailRows(detail, actions).observe(
            header = header,
            counts = destinations.counts(detail),
            storage = destinations.storage(detail),
            certificate = detail.certificateRows(mutualTlsService),
        )
    }.whileDetailCurrent(AccountViewState()) { (it.content as? AccountViewState.Content.Data)?.version }
}

private fun AccountDetail.certificateRows(service: MutualTlsService): Flow<VaultViewItem.Action?> = with(binding) {
    val env = (token as? BitwardenToken)?.env
    if (env == null || !env.back().isCustom() || CurrentPlatform.hasWatch()) return@with flowOf(null)
    // A certificate in the system store can change without a change to the account.
    val rows: Flow<VaultViewItem.Action?> = service.describeFlow(env.mutualTls).map { metadata ->
        val status = metadata?.status(Clock.System.now())
        VaultViewItem.Action(
            id = "client_certificate",
            title = translate(Res.string.client_certificate),
            text = when {
                metadata != null -> metadata.displayName
                env.mutualTls is ServerEnv.MutualTls.SystemStore ->
                    translate(Res.string.client_certificate_system_missing)

                env.mutualTls != null -> translate(Res.string.addaccount_mutual_tls_status_failed)
                else -> translate(Res.string.client_certificate_not_configured)
            },
            badge = when (status) {
                ClientCertificateStatus.EXPIRING_SOON -> Res.string.expiring_soon to 0.5f
                ClientCertificateStatus.EXPIRED -> Res.string.expired to 0f
                ClientCertificateStatus.NOT_YET_VALID ->
                    Res.string.attachment_preview_pem_status_not_yet_valid_title to 0f
                else -> null
            }?.let { (res, score) ->
                VaultViewItem.Action.Badge(text = translate(res), score = score)
            },
            leading = { Icon(Icons.Outlined.VerifiedUser, null) },
            trailing = { ChevronIcon() },
            onClick = { navigate(NavigationIntent.NavigateToRoute(AccountClientCertificateRoute(account.id.id))) },
        )
    }
    rows.onStart { emit(null) }
}
