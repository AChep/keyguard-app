package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.feature.auth.nativeaccount.icon.NativeIconRoute
import androidx.compose.material.icons.outlined.Image
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOneOrNull
import kotlinx.coroutines.IO
import kotlinx.coroutines.Dispatchers
import kotlin.time.Clock
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsService
import com.artemchep.keyguard.provider.bitwarden.transport.describeFlow
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.isCustom
import com.artemchep.keyguard.feature.auth.certificate.AccountClientCertificateRoute
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.feature.auth.keepass.repairKeePassAction
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount
import com.artemchep.keyguard.feature.auth.certificate.ClientCertificateStatus
import com.artemchep.keyguard.feature.auth.certificate.status
import com.artemchep.keyguard.res.addaccount_mutual_tls_status_failed
import com.artemchep.keyguard.res.client_certificate
import com.artemchep.keyguard.res.client_certificate_not_configured
import androidx.compose.material.icons.outlined.Security
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Domain
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import arrow.core.partially1
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.toIO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.PutProfileHiddenRequest
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.firstOrNull
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAuthRequests
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import com.artemchep.keyguard.common.usecase.GetFingerprintByAccount
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.GetMetas
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.common.usecase.PutAccountColorById
import com.artemchep.keyguard.common.usecase.PutAccountMasterPasswordHintById
import com.artemchep.keyguard.common.usecase.PutAccountNameById
import com.artemchep.keyguard.common.usecase.PutProfileHidden
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.RemoveAccountById
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRoute
import com.artemchep.keyguard.feature.auth.storage.AccountStorageItems
import com.artemchep.keyguard.feature.auth.storage.AccountStorageRoute
import com.artemchep.keyguard.feature.auth.storage.accountStorageItems
import com.artemchep.keyguard.feature.authrequest.AuthRequestsRoute
import com.artemchep.keyguard.feature.authrequest.dropExpired
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactory
import com.artemchep.keyguard.feature.auth.bitwarden.sso.BitwardenSsoRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountActions
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountItems
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativeCollectionsCard
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativeCollectionsNowFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeAccountItemsFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeSharingItemsFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeVaultHeroFlow
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.crashlytics.crashlyticsTap
import com.artemchep.keyguard.feature.emailleak.EmailLeakRoute
import com.artemchep.keyguard.feature.equivalentdomains.EquivalentDomainsRoute
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.settings.accounts.model.addableAccountTypes
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactory
import com.artemchep.keyguard.feature.home.vault.by
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRoute
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRouteFactory
import com.artemchep.keyguard.feature.home.vault.folders.FoldersRoute
import com.artemchep.keyguard.feature.home.vault.folders.FoldersRouteFactory
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.feature.home.vault.organizations.OrganizationsRoute
import com.artemchep.keyguard.feature.home.vault.organizations.OrganizationsRouteFactory
import com.artemchep.keyguard.feature.home.vault.util.emitWithSection
import com.artemchep.keyguard.feature.imports.ImportRoute
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.auth.keepass.access.KeePassAccessRoute
import com.artemchep.keyguard.feature.send.SendRouteFactory
import com.artemchep.keyguard.feature.send.by
import com.artemchep.keyguard.feature.watchtower.WatchtowerRoute
import com.artemchep.keyguard.feature.sync.actionTitle
import com.artemchep.keyguard.feature.sync.messageResource
import com.artemchep.keyguard.feature.sync.isAvailable
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasBrowser
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopyDiscard
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWaitingKit
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.people.NativeVaultFingerprints
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.AnimatedTotalCounterBadge
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SwitchExpressive
import com.artemchep.keyguard.ui.autoclose.launchAutoPopSelfHandler
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.EmailIcon
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.icons.KeyguardOrganization
import com.artemchep.keyguard.ui.icons.KeyguardPremium
import com.artemchep.keyguard.ui.icons.SyncIcon
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.toList
import org.koin.compose.currentKoinScope

@Composable
fun accountState(
    accountId: AccountId,
): AccountViewState = with(currentKoinScope()) {
    accountState(
        queueSyncById = get(),
        syncSupervisor = get(),
        getGravatarUrl = get(),
        clipboardService = get(),
        dateFormatter = get(),
        removeAccountById = get(),
        getFingerprint = get(),
        putAccountNameById = get(),
        putAccountColorById = get(),
        putAccountMasterPasswordHintById = get(),
        putProfileHidden = get(),
        getAccounts = get(),
        getProfiles = get(),
        getCiphers = get(),
        getSends = get(),
        getEquivalentDomains = get(),
        getFolders = get(),
        getCollections = get(),
        getOrganizations = get(),
        getMetas = get(),
        bitwardenLoginRouteFactory = get(),
        confirmationRouteFactory = get(),
        vaultRouteFactory = get(),
        sendRouteFactory = get(),
        collectionsRouteFactory = get(),
        foldersRouteFactory = get(),
        organizationsRouteFactory = get(),
        mutualTlsService = get(),
        db = get(),
        getAuthRequests = get(),
        repairKeePass = get(),
        accountId = accountId,
        nativeHost = get(),
        nativePeople = get(),
        nativeKit = get(),
        nativeKeptCopyDiscard = get(),
        nativePresence = get(),
        nativeSync = get(),
        hasLinkedDevices = get<LinkedVaultInvitations>().hasLinkedDevices,
        nativeFingerprints = get(),
        nativeStorage = get(),
    )
}

/** The items of the account's screen that its sections and native accounts add. */
private data class AccountExtraItems(
    val securityActions: List<VaultViewItem.Action>,
    val nativeSharing: List<VaultViewItem>,
    val nativeAccount: NativeAccountItems,
    val nativeHeroShown: Boolean,
    val storage: AccountStorageItems,
)

private data class AccountRows(
    val icons: AccountIcons,
    val accountName: VaultViewItem.Value?,
    val items: List<VaultViewItem>,
    val meta: DMeta?,
    val syncing: Boolean,
    val subtitle: String?,
)

private data class AccountCounters(
    val vault: AccountVaultCounts = AccountVaultCounts(0, 0),
    val sends: Int,
    val organizations: Int,
    val collections: Int,
    val equivalentDomains: Int,
    val folders: Int,
    /** The pending access requests, null if the account has none to answer. */
    val authRequests: Int? = null,
)

@Composable
fun accountState(
    queueSyncById: QueueSyncById,
    syncSupervisor: SupervisorRead,
    getGravatarUrl: GetGravatarUrl,
    clipboardService: ClipboardService,
    dateFormatter: DateFormatter,
    removeAccountById: RemoveAccountById,
    getFingerprint: GetFingerprintByAccount,
    putAccountNameById: PutAccountNameById,
    putAccountColorById: PutAccountColorById,
    putAccountMasterPasswordHintById: PutAccountMasterPasswordHintById,
    putProfileHidden: PutProfileHidden,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getCiphers: GetCiphers,
    getSends: GetSends,
    getEquivalentDomains: GetEquivalentDomains,
    getFolders: GetFolders,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    getMetas: GetMetas,
    bitwardenLoginRouteFactory: BitwardenLoginRouteFactory,
    confirmationRouteFactory: ConfirmationRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
    sendRouteFactory: SendRouteFactory,
    collectionsRouteFactory: CollectionsRouteFactory,
    foldersRouteFactory: FoldersRouteFactory,
    organizationsRouteFactory: OrganizationsRouteFactory,
    mutualTlsService: MutualTlsService,
    db: VaultDatabaseManager,
    getAuthRequests: GetAuthRequests,
    repairKeePass: RepairKeePassAccount,
    accountId: AccountId,
    nativeHost: NativeHostStatements? = null,
    nativePeople: NativeAccountPeople? = null,
    nativeKit: NativeWaitingKit? = null,
    nativeKeptCopyDiscard: NativeKeptCopyDiscard? = null,
    nativePresence: NativeDevicePresence? = null,
    nativeSync: NativeSyncStatus? = null,
    hasLinkedDevices: Flow<Boolean> = flowOf(true),
    nativeFingerprints: NativeVaultFingerprints? = null,
    nativeStorage: NativeStorageUsage? = null,
): AccountViewState = produceScreenState(
    initial = AccountViewState(),
    key = "account:$accountId",
    args = arrayOf(
        accountId,
    ),
) {
    accountStateProducer(
        queueSyncById = queueSyncById,
        syncSupervisor = syncSupervisor,
        getGravatarUrl = getGravatarUrl,
        clipboardService = clipboardService,
        dateFormatter = dateFormatter,
        removeAccountById = removeAccountById,
        getFingerprint = getFingerprint,
        putAccountNameById = putAccountNameById,
        putAccountColorById = putAccountColorById,
        putAccountMasterPasswordHintById = putAccountMasterPasswordHintById,
        putProfileHidden = putProfileHidden,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getCiphers = getCiphers,
        getSends = getSends,
        getEquivalentDomains = getEquivalentDomains,
        getFolders = getFolders,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
        getMetas = getMetas,
        bitwardenLoginRouteFactory = bitwardenLoginRouteFactory,
        confirmationRouteFactory = confirmationRouteFactory,
        vaultRouteFactory = vaultRouteFactory,
        sendRouteFactory = sendRouteFactory,
        collectionsRouteFactory = collectionsRouteFactory,
        foldersRouteFactory = foldersRouteFactory,
        organizationsRouteFactory = organizationsRouteFactory,
        mutualTlsService = mutualTlsService,
        db = db,
        getAuthRequests = getAuthRequests,
        repairKeePass = repairKeePass,
        accountId = accountId,
        nativeHost = nativeHost,
        nativePeople = nativePeople,
        nativeKit = nativeKit,
        nativeKeptCopyDiscard = nativeKeptCopyDiscard,
        nativePresence = nativePresence,
        nativeSync = nativeSync,
        hasLinkedDevices = hasLinkedDevices,
        nativeFingerprints = nativeFingerprints,
        nativeStorage = nativeStorage,
    )
}

suspend fun RememberStateFlowScope.accountStateProducer(
    queueSyncById: QueueSyncById,
    syncSupervisor: SupervisorRead,
    getGravatarUrl: GetGravatarUrl,
    clipboardService: ClipboardService,
    dateFormatter: DateFormatter,
    removeAccountById: RemoveAccountById,
    getFingerprint: GetFingerprintByAccount,
    putAccountNameById: PutAccountNameById,
    putAccountColorById: PutAccountColorById,
    putAccountMasterPasswordHintById: PutAccountMasterPasswordHintById,
    putProfileHidden: PutProfileHidden,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getCiphers: GetCiphers,
    getSends: GetSends,
    getEquivalentDomains: GetEquivalentDomains,
    getFolders: GetFolders,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    getMetas: GetMetas,
    bitwardenLoginRouteFactory: BitwardenLoginRouteFactory,
    confirmationRouteFactory: ConfirmationRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
    sendRouteFactory: SendRouteFactory,
    collectionsRouteFactory: CollectionsRouteFactory,
    foldersRouteFactory: FoldersRouteFactory,
    organizationsRouteFactory: OrganizationsRouteFactory,
    mutualTlsService: MutualTlsService,
    db: VaultDatabaseManager,
    getAuthRequests: GetAuthRequests,
    repairKeePass: RepairKeePassAccount,
    accountId: AccountId,
    /** The host's commands and the people of a native account; without them, its sharing is not shown. */
    nativeHost: NativeHostStatements? = null,
    nativePeople: NativeAccountPeople? = null,
    /** The recovery kit's code and the discarding of kept copies; without them, those are not shown. */
    nativeKit: NativeWaitingKit? = null,
    nativeKeptCopyDiscard: NativeKeptCopyDiscard? = null,
    /** How this device reaches the other devices of a native account; without it, none shows as connected. */
    nativePresence: NativeDevicePresence? = null,
    /** How the sync of a native account is doing; without it, the screen does not say. */
    nativeSync: NativeSyncStatus? = null,
    /** Whether a native account can be offered to a linked device, or only paired with a code. */
    hasLinkedDevices: Flow<Boolean> = flowOf(true),
    /** The fingerprint of a native account's vault; without it, it is not offered. */
    nativeFingerprints: NativeVaultFingerprints? = null,
    /** What a native account takes on this device; without it, it is not shown. */
    nativeStorage: NativeStorageUsage? = null,
): Flow<AccountViewState> {
    fun doReLogin(
        accountId: AccountId,
        email: String,
        env: ServerEnv,
        sso: BitwardenToken.Sso?,
    ) {
        // Without a browser, an SSO account logs in
        // again with its master password.
        val loginRoute = if (sso != null && CurrentPlatform.hasBrowser()) {
            BitwardenSsoRoute(
                args = BitwardenSsoRoute.Args(
                    accountId = accountId.id,
                    env = env,
                    email = email,
                    organizationIdentifier = sso.organizationIdentifier,
                ),
            )
        } else {
            bitwardenLoginRouteFactory.create(
                args = BitwardenLoginRoute.Args(
                    accountId = accountId.id,
                    email = email,
                    emailEditable = false,
                    env = env,
                    envEditable = false,
                ),
            )
        }
        val route = registerRouteResultReceiver(
            route = loginRoute,
        ) {
            navigate(NavigationIntent.Pop)
        }
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    fun doSyncAccountById(accountId: AccountId) {
        queueSyncById(accountId)
            .effectTap {
                val title = translate(Res.string.sync_requested)
                val msg = ToastMessage(
                    type = ToastMessage.Type.INFO,
                    title = title,
                )
                message(msg)
            }
            .launchIn(appScope)
    }

    suspend fun doRemoveAccountById(accountId: AccountId) {
        val intent = createConfirmationDialogIntent(
            confirmationRouteFactory = confirmationRouteFactory,
            icon = icon(Icons.AutoMirrored.Outlined.Logout),
            title = translate(Res.string.account_log_out_confirmation_title),
            message = translate(Res.string.account_log_out_confirmation_text),
        ) {
            removeAccountById(setOf(accountId))
                .launchIn(appScope)
        }
        navigate(intent)
    }

    fun doHideProfileById(profileId: String, hidden: Boolean) {
        val request = PutProfileHiddenRequest(
            patch = mapOf(
                profileId to hidden,
            ),
        )
        putProfileHidden(request)
            .effectTap {
                val title = if (hidden) {
                    translate(Res.string.account_action_hide_success_on_title)
                } else {
                    translate(Res.string.account_action_hide_success_off_title)
                }
                val msg = ToastMessage(
                    type = ToastMessage.Type.SUCCESS,
                    title = title,
                )
                message(msg)
            }
            .launchIn(appScope)
    }

    val accountFlow = getAccounts()
        .map { it.firstOrNull(accountId) }
    launchAutoPopSelfHandler(accountFlow)
    val metaFlow = combine(getMetas(), accountFlow) { metas, account ->
        account?.let { metas.firstOrNull(accountId)?.forProvider(it.type) }
    }
    val profileFlow = getProfiles()
        .map { it.firstOrNull(accountId) }

    val countersFlow = kotlin.run {
        fun <T> Flow<List<T>>.mapCount(predicate: (T) -> Boolean) = this
            .map { list -> list.count(predicate) }
            .distinctUntilChanged()

        val ciphersCountFlow = getCiphers()
            .map { accountVaultCounts(it, accountId) }
            .distinctUntilChanged()
        val sendsCountFlow = getSends()
            .mapCount {
                it.accountId == accountId.id
            }
        val equivalentDomainsCountFlow = getEquivalentDomains()
            .mapCount {
                it.accountId == accountId.id &&
                        !it.excluded
            }
        val foldersCountFlow = getFolders()
            .mapCount {
                it.accountId == accountId.id &&
                        !it.deleted
            }
        val collectionsCountFlow = getCollections()
            .mapCount { it.accountId == accountId.id && !it.hidden }
        val organizationsCountFlow = getOrganizations()
            .mapCount { it.accountId == accountId.id }

        // Loads the requests every time the screen opens, as the
        // server does not tell about the requests of an account
        // that is not connected.
        @OptIn(ExperimentalCoroutinesApi::class)
        val authRequestsCountFlow = if (!CurrentPlatform.hasWatch()) {
            accountFlow
                .map { account -> account?.type == AccountType.BITWARDEN }
                .distinctUntilChanged()
                .flatMapLatest { bitwarden ->
                    if (!bitwarden) {
                        return@flatMapLatest flowOf(null)
                    }
                    getAuthRequests(accountId)
                        .dropExpired()
                        .map { result -> result.getOrNull().orEmpty().size }
                        // Do not hold the screen until the server answers.
                        .onStart { emit(0) }
                }
                .distinctUntilChanged()
        } else {
            flowOf(null)
        }

        val counts = combine(
            sendsCountFlow,
            organizationsCountFlow,
            collectionsCountFlow,
            equivalentDomainsCountFlow,
            foldersCountFlow,
        ) { sends, organizations, collections, domains, folders ->
            AccountCounters(
                sends = sends,
                organizations = organizations,
                collections = collections,
                equivalentDomains = domains,
                folders = folders,
            )
        }
        combine(counts, ciphersCountFlow, authRequestsCountFlow) { counters, vault, authRequests ->
            counters.copy(vault = vault, authRequests = authRequests)
        }
    }

    val copyText = copier()

    fun <T : Any> Flow<T?>.prepare() = this
        .distinctUntilChanged()

    fun <T : Any> Flow<T>.prepare() = this
        .distinctUntilChanged()

    val tokenFlow = db.get().bind().accountQueries.getByAccountId(accountId.id).asFlow()
        .mapToOneOrNull(Dispatchers.IO)
        .map { it?.data_ }
        .distinctUntilChanged()
        .shareInScreenScope()
    fun restoreAccess() {
        navigate(NavigationIntent.NavigateToRoute(KeePassAccessRoute(accountId)))
    }

    val primaryActionFlow = combine(metaFlow.prepare(), tokenFlow) { meta, token ->
        val failure = meta?.lastSyncResult as? DMeta.LastSyncResult.Failure
            ?: return@combine null
        val recovery = if (failure.cause == SyncFailureCause.UNTRUSTED_PROFILE &&
            failure.recovery == SyncRecovery.REVIEW
        ) SyncRecovery.SIGN_IN else failure.recovery
        if (!recovery.isAvailable()) return@combine null
        when (recovery) {
            // Generic failures already have an inline retry button.
            SyncRecovery.REVIEW, SyncRecovery.RETRY -> null
            SyncRecovery.REPLACE_CERTIFICATE -> (token as? BitwardenToken)
                ?.takeIf { it.env.back().isCustom() }
                ?.let {
                    AccountViewState.Content.Data.PrimaryAction(
                        text = translate(recovery.actionTitle),
                        icon = Icons.Outlined.VerifiedUser,
                        onClick = { navigate(NavigationIntent.NavigateToRoute(AccountClientCertificateRoute(it.id))) },
                    )
                }
            SyncRecovery.EDIT_WEBDAV, SyncRecovery.EDIT_S3,
            SyncRecovery.RECONNECT_DRIVE, SyncRecovery.UPDATE_DATABASE_CREDENTIALS -> (token as? KeePassToken)?.let {
                repairKeePassAction(recovery, it, repairKeePass, confirmationRouteFactory)
            }
            SyncRecovery.SIGN_IN -> (token as? BitwardenToken)?.let {
                AccountViewState.Content.Data.PrimaryAction(
                    text = translate(recovery.actionTitle),
                    icon = Icons.AutoMirrored.Outlined.Login,
                    onClick = { doReLogin(accountId, it.user.email, it.env.back(), it.sso) },
                )
            }
            SyncRecovery.RESTORE_DATABASE_ACCESS -> AccountViewState.Content.Data.PrimaryAction(
                text = translate(recovery.actionTitle),
                icon = Icons.Outlined.Folder,
                onClick = ::restoreAccess,
            )
        }
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    val certificateFlow = tokenFlow
        .map { (it as? BitwardenToken)?.env }
        .distinctUntilChanged()
        .flatMapLatest { env ->
            val shown = env?.takeIf { it.back().isCustom() && !CurrentPlatform.hasWatch() }
                ?: return@flatMapLatest flowOf(null)
            // A certificate of the system's store can change while the account stays the same.
            mutualTlsService.describeFlow(shown.mutualTls).map { metadata -> shown to metadata }
        }
        .map { described ->
            val (env, metadata) = described
                ?: return@map null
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
                onClick = { navigate(NavigationIntent.NavigateToRoute(AccountClientCertificateRoute(accountId.id))) },
            )
        }
    @OptIn(ExperimentalCoroutinesApi::class)
    val storageFlow = accountFlow
        .map { it?.type }
        .distinctUntilChanged()
        .flatMapLatest { type ->
            if (type == null || type == AccountType.NATIVE) return@flatMapLatest flowOf(AccountStorageItems())
            accountStorageItems(
                AccountStorageRoute(accountId.id, type),
                db,
                getCiphers,
                getSends,
                getOrganizations,
                vaultRouteFactory,
                sendRouteFactory,
            ).onStart { emit(AccountStorageItems()) }
        }
    val syncingFlow = syncSupervisor.get(AccountTask.SYNC)
        .map { accountId in it }
        .distinctUntilChanged()
    // Where a native account is offered at all.
    val nativeShownFlow = accountFlow
        .map { it?.type == AccountType.NATIVE && AccountType.NATIVE in addableAccountTypes() }
        .distinctUntilChanged()
    val securityActionsFlow = certificateFlow
        .map { certificate -> listOfNotNull(certificate) }
    // The summary, devices and sharing rows read the same account snapshots.
    val peopleFlow = nativePeople?.peopleNow(accountId.id)?.shareInScreenScope()
    val presenceFlow = nativePresence?.presence(accountId.id)?.shareInScreenScope()
    // On an active device of the host of a shareable native account: its people.
    @OptIn(ExperimentalCoroutinesApi::class)
    val nativeSharingFlow = nativeShownFlow
        .flatMapLatest { shown ->
            if (!shown || peopleFlow == null) {
                return@flatMapLatest flowOf(emptyList())
            }
            nativeSharingItemsFlow(
                accountId = accountId.id,
                tokenFlow = tokenFlow.map { it as? NativeAccountToken },
                people = peopleFlow,
            )
        }
    // On an active device of a shareable native account: the collections its person can read.
    @OptIn(ExperimentalCoroutinesApi::class)
    val nativeCollectionsFlow = nativeShownFlow
        .flatMapLatest { shown ->
            if (!shown || nativeHost == null || peopleFlow == null) {
                return@flatMapLatest flowOf(null)
            }
            nativeCollectionsNowFlow(
                accountId = accountId.id,
                tokenFlow = tokenFlow.map { it as? NativeAccountToken },
                people = peopleFlow,
                collections = getCollections(),
                ciphers = getCiphers(),
            ).map { now -> nativeCollectionsCard(accountId.id, now, nativeHost, confirmationRouteFactory) }
        }
    // On a native account: its devices, kept copies, its fingerprint, keys and recovery kit, and
    // what it takes on this device.
    @OptIn(ExperimentalCoroutinesApi::class)
    val nativeAccountFlow = nativeShownFlow
        .flatMapLatest { shown ->
            if (!shown || nativeHost == null || peopleFlow == null) {
                return@flatMapLatest flowOf(NativeAccountItems())
            }
            nativeAccountItemsFlow(
                actions = NativeAccountActions(
                    accountId = accountId.id,
                    people = nativePeople,
                    host = nativeHost,
                    kit = nativeKit,
                    discard = nativeKeptCopyDiscard,
                    formatDate = dateFormatter::formatDateTime,
                    confirmationRouteFactory = confirmationRouteFactory,
                    peopleNow = peopleFlow,
                    presence = presenceFlow,
                    fingerprints = nativeFingerprints,
                    storage = nativeStorage,
                    formatDay = dateFormatter::formatDate,
                ),
                tokenFlow = tokenFlow.map { it as? NativeAccountToken },
            )
        }
        .shareInScreenScope()
    // On a native account: how its sync is doing, at the top.
    @OptIn(ExperimentalCoroutinesApi::class)
    val nativeHeroFlow = nativeShownFlow
        .flatMapLatest { shown ->
            if (!shown || peopleFlow == null || nativeSync == null) {
                return@flatMapLatest flowOf(null)
            }
            nativeVaultHeroFlow(
                people = peopleFlow,
                snapshots = nativeSync.status(accountId.id, presenceFlow),
                tokenFlow = tokenFlow.map { it as? NativeAccountToken },
                hasLinkedDevices = hasLinkedDevices,
                // The hero says it syncs.
                onSyncNow = {
                    queueSyncById(accountId)
                        .launchIn(appScope)
                },
            )
        }
        // One reading of the sync for the hero and the items, which then agree.
        .shareInScreenScope()
    // The hero says why the last sync failed, and why this version cannot change the account.
    val nativeHeroShownFlow = nativeHeroFlow
        .map { it != null }
        .distinctUntilChanged()
    val extraItemsFlow = combine(
        securityActionsFlow,
        nativeSharingFlow,
        nativeAccountFlow,
        nativeHeroShownFlow,
        storageFlow,
    ) { securityActions, nativeSharing, nativeAccount, nativeHeroShown, storage ->
        AccountExtraItems(securityActions, nativeSharing, nativeAccount, nativeHeroShown, storage)
    }
    val itemsFlow = combine(
        combine(metaFlow.prepare(), syncingFlow) { meta, syncing -> meta to syncing },
        accountFlow.prepare(),
        profileFlow.prepare(),
        countersFlow.prepare(),
        extraItemsFlow,
    ) { (meta, syncing), account, profile, counters, extra ->
        val nativeAccount = extra.nativeAccount
        val items = buildItemsFlow(
            accountId = accountId,
            securityActions = extra.securityActions + nativeAccount.security,
            nativeSharing = extra.nativeSharing,
            nativeAccount = nativeAccount,
            nativeHeroShown = extra.nativeHeroShown,
            storage = extra.storage.rows,
            scope = this,
            confirmationRouteFactory = confirmationRouteFactory,
            vaultRouteFactory = vaultRouteFactory,
            sendRouteFactory = sendRouteFactory,
            collectionsRouteFactory = collectionsRouteFactory,
            foldersRouteFactory = foldersRouteFactory,
            organizationsRouteFactory = organizationsRouteFactory,
            account = account,
            profile = profile,
            meta = meta,
            syncing = syncing,
            counters = counters,
            copyText = copyText,
            putAccountMasterPasswordHintById = putAccountMasterPasswordHintById,
            queueSyncById = queueSyncById,
            getFingerprint = getFingerprint,
            dateFormatter = dateFormatter,
            getGravatarUrl = getGravatarUrl,
        ).toList()
        val subtitle = when (account?.type) {
            AccountType.KEEPASS -> {
                val version = profile?.serverVersion?.takeIf { it.isNotBlank() }
                    ?.let { translate(Res.string.account_kdbx_version, it) }
                val size = extra.storage.databaseSize
                if (version != null && size != null) {
                    translate(Res.string.account_storage_detail, version, size)
                } else version ?: size
            }
            AccountType.BITWARDEN -> profile?.email?.takeIf { it.isNotBlank() } ?: account.username
            else -> null
        }
        AccountRows(
            icons = profile?.accountIcons ?: AccountIcons(),
            accountName = profile?.name?.takeIf { it.isNotBlank() }?.let { accountNameItem(this, it, copyText) },
            items = items.transformShapes(),
            meta = meta,
            syncing = syncing,
            subtitle = subtitle,
        )
    }
    val actionsFlow = combine(
        accountFlow,
        profileFlow,
        metaFlow,
        syncingFlow,
        combine(nativeAccountFlow, nativeHeroFlow, ::Pair),
    ) { accountOrNull, profileOrNull, meta, syncing, (nativeAccount, nativeHero) ->
        val failure = meta?.lastSyncResult as? DMeta.LastSyncResult.Failure
        val canSync = !syncing && failure?.recovery?.allowsManualSync != false &&
            // The hero offers no sync on a device that can no longer sync the account.
            (nativeHero == null || nativeHero.onSyncNow != null)
        buildContextItems {
            section {
                if (accountOrNull == null) {
                    return@section
                }

                val localKeePass = accountOrNull.type == AccountType.KEEPASS &&
                        accountOrNull.localVaultUrl?.startsWith("content://") == true
                if (localKeePass && SyncRecovery.RESTORE_DATABASE_ACCESS.isAvailable()) {
                    this += FlatItemAction(
                        id = "account.databaseAccess",
                        icon = Icons.Outlined.Folder,
                        title = Res.string.keepass_database_access.wrap(),
                        onClick = ::restoreAccess,
                    )
                }
                this += FlatItemAction(
                    id = "account.sync",
                    leading = {
                        SyncIcon(rotating = syncing)
                    },
                    title = Res.string.sync.wrap(),
                    onClick = if (canSync) ::doSyncAccountById.partially1(accountOrNull.id) else null,
                )
                this += nativeAccount.helpRecover
            }
            section {
                if (profileOrNull == null) return@section
                this += accountEditActions(
                    scope = this@accountStateProducer,
                    profile = profileOrNull,
                    confirmationRouteFactory = confirmationRouteFactory,
                    putAccountNameById = putAccountNameById,
                    putAccountColorById = putAccountColorById,
                )
                if (accountOrNull?.type == AccountType.NATIVE && nativeAccount.canEditIcon) {
                    this += FlatItemAction(
                        id = "account.icon.edit",
                        icon = Icons.Outlined.Image,
                        title = Res.string.account_action_change_icon_title.wrap(),
                        onClick = { navigate(NavigationIntent.NavigateToRoute(NativeIconRoute(accountId))) },
                    )
                }
            }
            section {
                if (accountOrNull == null || CurrentPlatform.hasWatch()) return@section
                this += ImportRoute.actionOrNull(
                    translator = this@accountStateProducer,
                    accountId = accountOrNull.id,
                    navigate = this@accountStateProducer::navigate,
                )
            }
            section {
                if (profileOrNull == null) {
                    return@section
                }

                val hidden = profileOrNull.hidden

                val onCheckedChange = ::doHideProfileById
                    .partially1(profileOrNull.profileId)
                this += FlatItemAction(
                    id = "account.hideProfile",
                    selected = hidden,
                    leading = {
                        Icon(
                            Icons.Outlined.VisibilityOff,
                            null,
                        )
                    },
                    trailing = {
                        SwitchExpressive(
                            checked = hidden,
                            onCheckedChange = onCheckedChange,
                        )
                    },
                    title = Res.string.account_action_hide_title.wrap(),
                    text = Res.string.account_action_hide_text.wrap(),
                    onClick = onCheckedChange.partially1(!hidden),
                )
            }
            section {
                if (accountOrNull == null) {
                    return@section
                }
                // The profile ID is assigned on the first sync, hide
                // the action until then.
                val profileId = profileOrNull?.profileId
                    ?: return@section

                this += copyText.FlatItemAction(
                    id = "account.copyId",
                    title = Res.string.copy_id.wrap(),
                    value = profileId,
                    type = CopyText.Type.ID,
                )
            }
            section {
                if (accountOrNull == null) {
                    return@section
                }

                this += FlatItemAction(
                    id = "account.signOut",
                    icon = Icons.AutoMirrored.Outlined.Logout,
                    title = Res.string.account_action_sign_out_title.wrap(),
                    danger = true,
                    onClick = if (syncing) {
                        null
                    } else {
                        // on click listener
                        onClick {
                            doRemoveAccountById(accountId)
                        }
                    },
                )
            }
        }
    }
    return combine(
        accountFlow,
        actionsFlow,
        itemsFlow,
        primaryActionFlow,
        combine(nativeHeroFlow, nativeCollectionsFlow, ::Pair),
    ) { accountOrNull, actions, rows, primaryAction, (nativeHero, nativeCollections) ->
        if (accountOrNull == null) {
            return@combine AccountViewState.Content.NotFound
        }

        val onOpenLocalVault = accountOrNull.localVaultUrl
            ?.let { localVaultUrl ->
                // lambda
                {
                    val intent = NavigationIntent.NavigateToPreviewInFileManager(localVaultUrl)
                    navigate(intent)
                }
            }
        val sync = accountSyncState(
            type = accountOrNull.type,
            meta = rows.meta,
            syncing = rows.syncing,
            subtitle = rows.subtitle,
            // Apple and Wear show the same action outside the Compose sync card.
            repair = primaryAction,
            onSync = { doSyncAccountById(accountId) },
        )
        AccountViewState.Content.Data(
            data = accountOrNull,
            actions = actions,
            items = rows.items,
            accountName = rows.accountName,
            accountIcons = rows.icons,
            primaryAction = primaryAction,
            sync = sync,
            onOpenWebVault = openWebVaultAction(accountOrNull),
            onOpenLocalVault = onOpenLocalVault,
            nativeHero = nativeHero,
            nativeCollections = nativeCollections,
        )
    }
        .map { content ->
            AccountViewState(
                content = content,
            )
        }
}

@OptIn(ExperimentalMaterial3Api::class)
private fun buildItemsFlow(
    storage: List<VaultViewItem>,
    securityActions: List<VaultViewItem.Action>,
    nativeSharing: List<VaultViewItem>,
    nativeAccount: NativeAccountItems,
    /** The hero of a native account is above the items: it says why a sync failed, and its notice. */
    nativeHeroShown: Boolean,
    accountId: AccountId,
    scope: RememberStateFlowScope,
    confirmationRouteFactory: ConfirmationRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
    sendRouteFactory: SendRouteFactory,
    collectionsRouteFactory: CollectionsRouteFactory,
    foldersRouteFactory: FoldersRouteFactory,
    organizationsRouteFactory: OrganizationsRouteFactory,
    account: DAccount?,
    profile: DProfile?,
    meta: DMeta?,
    syncing: Boolean,
    counters: AccountCounters,
    getGravatarUrl: GetGravatarUrl,
    copyText: CopyText,
    putAccountMasterPasswordHintById: PutAccountMasterPasswordHintById,
    queueSyncById: QueueSyncById,
    getFingerprint: GetFingerprintByAccount,
    dateFormatter: DateFormatter,
): Flow<VaultViewItem> = flow {
    // This version of the app is too old for the native account: said first, once.
    if (!nativeHeroShown) nativeAccount.notice?.let { emit(it) }
    nativeAccount.pairingWarnings.forEach { emit(it) }
    if (meta != null && showsSyncFailure(meta, nativeHeroShown, nativeAccount.notice != null)) {
        when (val syncResult = meta.lastSyncResult) {
            is DMeta.LastSyncResult.Success -> {
                // Show nothing.
            }

            is DMeta.LastSyncResult.Failure -> {
                val time = dateFormatter.formatDateTime(syncResult.timestamp)
                val model = VaultViewItem.Error(
                    id = AccountItemIds.ERROR,
                    name = scope.translate(Res.string.syncstatus_status_failed),
                    message = syncResult.recovery.messageResource(syncResult.cause)?.let { scope.translate(it) }
                        ?: syncResult.reason ?: scope.translate(Res.string.syncstatus_issue_retry_text),
                    timestamp = time,
                    onRetry = if (!syncing && syncResult.recovery == SyncRecovery.RETRY) {
                        {
                            queueSyncById(accountId)
                                .launchIn(scope.appScope)
                        }
                    } else {
                        null
                    },
                )
                emit(model)
            }

            null -> {
                // Do nothing.
            }
        }
    }
    val onOpenWebVault = scope.openWebVaultAction(account)
    if (profile != null) {
        emitEmail(
            scope = scope,
            onOpenWebVault = onOpenWebVault,
            profile = profile,
            getGravatarUrl = getGravatarUrl,
            copyText = copyText,
        )
    }
    if (account != null && profile?.twoFactorEnabled == false && CurrentPlatform.hasBrowser()) {
        val inactiveTfaItem = VaultViewItem.InactiveTotp(
            id = "inactive_tfa",
            trailing = webVaultIcon(onOpenWebVault),
            onClick = onOpenWebVault,
        )
        emit(inactiveTfaItem)
    }
    val syncTimestamp = shownLastSync(account?.type, meta)
    if (syncTimestamp != null) {
        val syncDate = dateFormatter.formatDateTime(syncTimestamp)
        val syncInfoText = scope.translate(Res.string.account_last_synced_at, syncDate)
        val syncInfoItem = VaultViewItem.Label(
            id = AccountItemIds.SYNC_TIMESTAMP,
            text = AnnotatedString(syncInfoText),
        )
        emit(syncInfoItem)
    }

    if (!profile?.description.isNullOrEmpty()) {
        val descriptionText = profile.description
        val descriptionItem = VaultViewItem.Note(
            id = "description",
            content = VaultViewItem.Note.Content.Text(descriptionText),
        )
        emit(descriptionItem)
    }

    if (account != null) {
        val ff0 = VaultViewItem.Action(
            id = AccountItemIds.CIPHERS,
            counter = counters.vault.total,
            title = scope.translate(Res.string.items),
            leading = {
                BadgedBox(
                    badge = {
                        AnimatedTotalCounterBadge(
                            count = counters.vault.total,
                        )
                    },
                ) {
                    Icon(Icons.Outlined.KeyguardCipher, null)
                }
            },
            trailing = {
                ChevronIcon()
            },
            onClick = {
                val route = vaultRouteFactory.by(account = account)
                val intent = NavigationIntent.NavigateToRoute(route)
                scope.navigate(intent)
            },
        )
        emit(ff0)
        if (account.type == AccountType.BITWARDEN) {
            val sendsItem = VaultViewItem.Action(
                id = AccountItemIds.SENDS,
                counter = counters.sends,
                title = scope.translate(Res.string.sends),
                leading = {
                    BadgedBox(
                        badge = {
                            val count = counters.sends
                            AnimatedTotalCounterBadge(
                                count = count,
                            )
                        },
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Send, null)
                    }
                },
                trailing = {
                    ChevronIcon()
                },
                onClick = {
                    val route = sendRouteFactory.by(account = account)
                    val intent = NavigationIntent.NavigateToRoute(route)
                    scope.navigate(intent)
                },
            )
            emit(sendsItem)
        }
    }
    val ff = VaultViewItem.Action(
        id = AccountItemIds.FOLDERS,
        counter = counters.folders,
        title = scope.translate(Res.string.folders),
        leading = {
            BadgedBox(
                badge = {
                    val count = counters.folders
                    AnimatedTotalCounterBadge(
                        count = count,
                    )
                },
            ) {
                Icon(Icons.Outlined.Folder, null)
            }
        },
        trailing = {
            ChevronIcon()
        },
        onClick = {
            val route = foldersRouteFactory.create(
                args = FoldersRoute.Args(
                    filter = DFilter.ById(accountId.id, DFilter.ById.What.ACCOUNT),
                ),
            )
            val intent = NavigationIntent.NavigateToRoute(route)
            scope.navigate(intent)
        },
    )
    emit(ff)
    if (account?.type == AccountType.BITWARDEN) {
        val ff2 = VaultViewItem.Action(
            id = AccountItemIds.COLLECTIONS,
            counter = counters.collections,
            title = scope.translate(Res.string.collections),
            leading = {
                BadgedBox(
                    badge = {
                        val count = counters.collections
                        AnimatedTotalCounterBadge(
                            count = count,
                        )
                    },
                ) {
                    Icon(Icons.Outlined.KeyguardCollection, null)
                }
            },
            trailing = {
                ChevronIcon()
            },
            onClick = {
                val route = collectionsRouteFactory.create(
                    args = CollectionsRoute.Args(
                        accountId = accountId,
                        organizationId = null,
                    ),
                )
                val intent = NavigationIntent.NavigateToRoute(route)
                scope.navigate(intent)
            },
        )
        emit(ff2)
        val ff3 = VaultViewItem.Action(
            id = AccountItemIds.ORGANIZATIONS,
            counter = counters.organizations,
            title = scope.translate(Res.string.organizations),
            leading = {
                BadgedBox(
                    badge = {
                        val count = counters.organizations
                        AnimatedTotalCounterBadge(
                            count = count,
                        )
                    },
                ) {
                    Icon(Icons.Outlined.KeyguardOrganization, null)
                }
            },
            trailing = {
                ChevronIcon()
            },
            onClick = {
                val route = organizationsRouteFactory.create(
                    args = OrganizationsRoute.Args(
                        accountId = accountId,
                    ),
                )
                val intent = NavigationIntent.NavigateToRoute(route)
                scope.navigate(intent)
            },
        )
        emit(ff3)
    }
    if (!CurrentPlatform.hasWatch()) {
        val watchtowerSectionItem = VaultViewItem.Section(
            id = AccountItemIds.WATCHTOWER_SECTION,
        )
        emit(watchtowerSectionItem)
        val watchtowerItem = VaultViewItem.Action(
            id = "watchtower",
            title = scope.translate(Res.string.watchtower_header_title),
            leading = {
                Icon(Icons.Outlined.Security, null)
            },
            trailing = {
                ChevronIcon()
            },
            onClick = {
                val route = WatchtowerRoute(
                    args = WatchtowerRoute.Args(
                        filter = DFilter.ById(
                            id = accountId.id,
                            what = DFilter.ById.What.ACCOUNT,
                        ),
                    ),
                )
                val intent = NavigationIntent.NavigateToRoute(route)
                scope.navigate(intent)
            },
        )
        emit(watchtowerItem)
    }

    emitWithSection(
        provideSection = {
            VaultViewItem.Section(
                id = AccountItemIds.SECTION_NATIVE_SHARING,
                text = scope.translate(Res.string.native_sharing_title),
            )
        },
    ) {
        nativeSharing.forEach { emit(it) }
    }

    emitWithSection(
        provideSection = {
            VaultViewItem.Section(
                id = AccountItemIds.SECTION_NATIVE_DEVICES,
                text = scope.translate(Res.string.native_devices_title),
            )
        },
    ) {
        nativeAccount.devices.forEach { emit(it) }
    }

    emitWithSection(
        provideSection = {
            VaultViewItem.Section(
                id = "section.native.kept",
                text = scope.translate(Res.string.native_kept_title),
            )
        },
    ) {
        nativeAccount.kept.forEach { emit(it) }
    }

    // Keep exports in the same position even when the account has no Security rows.
    counters.vault.exports(scope, accountId, scope::navigate)?.let { emit(it) }

    //
    // Security
    //

    emitWithSection(
        provideSection = {
            VaultViewItem.Section(
                id = "section.security",
                text = scope.translate(Res.string.security),
            )
        },
    ) {
        securityActions.forEach { emit(it) }
        if (profile == null) return@emitWithSection
        emitFingerprint(
            scope = scope,
            profile = profile,
            copyText = copyText,
            getFingerprint = getFingerprint,
        )
        emitMasterPasswordHint(
            scope = scope,
            profile = profile,
            copyText = copyText,
            confirmationRouteFactory = confirmationRouteFactory,
            putAccountMasterPasswordHintById = putAccountMasterPasswordHintById,
        )
        emitAuthRequests(
            scope = scope,
            accountId = accountId,
            counters = counters,
        )
    }

    if (account != null && storage.isNotEmpty()) {
        emit(VaultViewItem.Section(AccountItemIds.SECTION_STORAGE, scope.translate(Res.string.storage_title)))
        storage.forEach { emit(it) }
    }

    emitWithSection(
        provideSection = {
            VaultViewItem.Section(
                id = AccountItemIds.SECTION_NATIVE_STORAGE,
                text = scope.translate(Res.string.storage_title),
            )
        },
    ) {
        nativeAccount.storage.forEach { emit(it) }
    }

    //
    // Info
    //

    emitWithSection(
        provideSection = {
            VaultViewItem.Section(
                id = "section.info",
                text = scope.translate(Res.string.info),
            )
        },
    ) {
        if (account == null || profile == null || CurrentPlatform.hasWatch()) return@emitWithSection
        emitPremium(
            scope = scope,
            onOpenWebVault = onOpenWebVault,
            profile = profile,
        )
        if (account.type == AccountType.BITWARDEN && profile.creationDate != null) {
            val date = dateFormatter.formatDate(profile.creationDate)
            val text = scope.translate(Res.string.account_created_date, date)
            emit(VaultViewItem.Label(id = "account.created", text = AnnotatedString(text)))
        }
    }

    //
    // Misc
    //

    emitWithSection(
        provideSection = {
            VaultViewItem.Section(
                id = "section.misc",
            )
        },
    ) {
        if (account == null || CurrentPlatform.hasWatch()) return@emitWithSection
        emitEquivalentDomains(
            scope = scope,
            account = account,
            counters = counters,
        )
    }

    val unofficialServer = profile?.unofficialServer == true
    if (unofficialServer) {
        val unofficialServerText = scope.translate(Res.string.bitwarden_unofficial_server)
        val unofficialServerItem = VaultViewItem.Label(
            id = "unofficial_server",
            text = AnnotatedString(unofficialServerText),
        )
        emit(unofficialServerItem)
    }

    val serverVersion = profile?.serverVersion
    val versionRes = when (account?.type) {
        AccountType.KEEPASS -> Res.string.database_version
        AccountType.BITWARDEN, null -> Res.string.server_version
        // A native account has no server and no database file.
        AccountType.NATIVE -> null
    }
    if (!serverVersion.isNullOrBlank() && versionRes != null) {
        val versionText = scope.translate(versionRes, serverVersion)
        val versionItem = VaultViewItem.Label(
            id = AccountItemIds.VERSION_SERVER,
            text = AnnotatedString(versionText),
        )
        emit(versionItem)
    }
}

private suspend fun FlowCollector<VaultViewItem>.emitEmail(
    scope: RememberStateFlowScope,
    onOpenWebVault: (() -> Unit)?,
    profile: DProfile,
    getGravatarUrl: GetGravatarUrl,
    copyText: CopyText,
) {
    val id = AccountItemIds.EMAIL
    val email = profile.email
    if (email.isNotBlank()) {
        val gravatarUrl = getGravatarUrl(email)
            .attempt()
            .bind()
            .getOrNull()
        val badges = kotlin.run {
            val list = mutableListOf<StateFlow<VaultViewItem.Value.Badge>>()
            // Account email verification badge
            when (profile.emailVerified) {
                true -> {
                    list += VaultViewItem.Value.Badge(
                        text = scope.translate(Res.string.email_verified),
                        score = 1f,
                    ).let(::MutableStateFlow)
                }

                false -> {
                    list += VaultViewItem.Value.Badge(
                        text = scope.translate(Res.string.email_not_verified),
                        score = 0.5f,
                    ).let(::MutableStateFlow)
                }

                null -> {
                    // Do nothing
                }
            }
            // Account two-factor authentication badge
            when (profile.twoFactorEnabled) {
                true -> {
                    list += VaultViewItem.Value.Badge(
                        text = scope.translate(Res.string.account_action_tfa_title),
                        score = 1f,
                    ).let(::MutableStateFlow)
                }

                false, null -> {
                    // Do nothing
                }
            }
            list
        }
        val emailItem = VaultViewItem.Value(
            id = id,
            title = scope.translate(Res.string.email),
            value = email,
            leading = {
                EmailIcon(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape),
                    gravatarUrl = gravatarUrl,
                )
            },
            dropdown = buildContextItems {
                section {
                    this += copyText.FlatItemAction(
                        id = "account.email.copy",
                        title = Res.string.copy.wrap(),
                        value = email,
                        type = CopyText.Type.EMAIL,
                    )
                }
                section {
                    this += LargeTypeRoute.showInLargeTypeActionOrNull(
                        translator = scope,
                        text = email,
                        navigate = scope::navigate,
                    )
                    this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                        translator = scope,
                        text = email,
                        navigate = scope::navigate,
                    )
                }
                if (profile.emailVerified == false && onOpenWebVault != null) {
                    section {
                        this += FlatItemAction(
                            id = "account.email.verifyInstructions",
                            leading = icon(Icons.Outlined.VerifiedUser),
                            title = Res.string.account_action_email_verify_instructions_title.wrap(),
                            onClick = onOpenWebVault,
                        )
                    }
                }
                section {
                    this += EmailLeakRoute.checkBreachesEmailActionOrNull(
                        translator = scope,
                        accountId = AccountId(profile.accountId),
                        email = profile.email,
                        navigate = scope::navigate,
                    )
                }
            },
            badge2 = badges,
        )
        emit(emailItem)
    }
}

private fun webVaultIcon(onOpen: (() -> Unit)?) =
    if (onOpen != null) icon<RowScope>(Icons.AutoMirrored.Outlined.Launch) else null

private suspend fun FlowCollector<VaultViewItem>.emitPremium(
    scope: RememberStateFlowScope,
    onOpenWebVault: (() -> Unit)?,
    profile: DProfile,
) {
    if (profile.premium == null) {
        return
    }

    val active = profile.premium || profile.premiumFromOrganization
    val description = when {
        !active -> Res.string.account_action_premium_purchase_instructions_title
        profile.unofficialServer -> null
        profile.premium -> Res.string.account_premium_personal
        else -> Res.string.account_premium_organization
    }
    emit(
        VaultViewItem.Action(
            id = "premium",
            title = scope.translate(Res.string.bitwarden_premium),
            text = description?.let { scope.translate(it) },
            leading = { Icon(Icons.Outlined.KeyguardPremium, null) },
            trailing = webVaultIcon(onOpenWebVault),
            badge = if (active) {
                VaultViewItem.Action.Badge(
                    text = scope.translate(Res.string.pref_item_premium_status_active),
                    score = 1f,
                )
            } else {
                null
            },
            onClick = onOpenWebVault,
        ),
    )
}

private suspend fun FlowCollector<VaultViewItem>.emitAuthRequests(
    scope: RememberStateFlowScope,
    accountId: AccountId,
    counters: AccountCounters,
) {
    if (counters.authRequests == null) {
        return
    }

    val authRequestsItem = VaultViewItem.Action(
        id = AccountItemIds.AUTH_REQUESTS,
        title = scope.translate(Res.string.auth_requests_title),
        leading = {
            BadgedBox(
                badge = {
                    AnimatedTotalCounterBadge(
                        count = counters.authRequests,
                        predicate = { it > 0 },
                    )
                },
            ) {
                Icon(Icons.Outlined.PhonelinkLock, null)
            }
        },
        trailing = {
            ChevronIcon()
        },
        counter = counters.authRequests,
        onClick = {
            val route = AuthRequestsRoute(
                accountId = accountId,
            )
            val intent = NavigationIntent.NavigateToRoute(route)
            scope.navigate(intent)
        },
    )
    emit(authRequestsItem)
}

private suspend fun FlowCollector<VaultViewItem>.emitMasterPasswordHint(
    scope: RememberStateFlowScope,
    profile: DProfile,
    copyText: CopyText,
    confirmationRouteFactory: ConfirmationRouteFactory,
    putAccountMasterPasswordHintById: PutAccountMasterPasswordHintById,
) {
    val hint = profile.masterPasswordHint
    val enabled = profile.masterPasswordHintEnabled == true
    if (!enabled) {
        return
    }

    suspend fun onClick() {
        val intent = scope.createConfirmationDialogIntent(
            confirmationRouteFactory = confirmationRouteFactory,
            icon = icon(Icons.Outlined.Edit),
            item = ConfirmationRoute.Args.Item.StringItem(
                key = "name",
                title = scope.translate(Res.string.master_password_hint),
                value = hint.orEmpty(),
                // You can have an empty password hint.
                canBeEmpty = true,
            ),
            title = scope.translate(Res.string.account_action_change_master_password_hint_title),
        ) { newHint ->
            val profileIdsToNames = mapOf(
                AccountId(profile.accountId) to newHint,
            )
            putAccountMasterPasswordHintById(profileIdsToNames)
                .launchIn(scope.appScope)
        }
        scope.navigate(intent)
    }

    val id = "master_password_hint"
    val hintEditActionItem = FlatItemAction(
        id = "account.masterPasswordHint.edit",
        icon = Icons.Outlined.Edit,
        title = Res.string.account_action_change_master_password_hint_title.wrap(),
        onClick = scope.onClick {
            onClick()
        },
    )
    val hintItem =
        VaultViewItem.Value(
            id = id,
            title = scope.translate(Res.string.master_password_hint),
            value = hint.orEmpty(),
            visibility = Visibility(
                concealed = true,
            ),
            leading = {
                Icon(Icons.AutoMirrored.Outlined.HelpOutline, null)
            },
            dropdown = buildContextItems {
                if (!hint.isNullOrBlank()) {
                    section {
                        this += copyText.FlatItemAction(
                            id = "account.masterPasswordHint.copy",
                            title = Res.string.copy.wrap(),
                            value = hint,
                        )
                    }
                }
                section {
                    this += hintEditActionItem
                }
            },
        )
    emit(hintItem)
}

private suspend fun FlowCollector<VaultViewItem>.emitFingerprint(
    scope: RememberStateFlowScope,
    profile: DProfile,
    copyText: CopyText,
    getFingerprint: GetFingerprintByAccount,
) {
    if (profile.privateKeyBase64.isBlank()) {
        return
    }

    val fingerprintOrException = getFingerprint(AccountId(profile.accountId))
        .toIO()
        .crashlyticsTap()
        .attempt()
        .bind()
    val fingerprint = fingerprintOrException.getOrNull().orEmpty()
    if (fingerprint.isNotBlank()) {
        val item = scope.fingerprintPhraseItem(
            id = "fingerprint",
            actionIdPrefix = "account.fingerprint",
            fingerprint = fingerprint,
            copyText = copyText,
        )
        emit(item)
    }
}

private suspend fun FlowCollector<VaultViewItem>.emitEquivalentDomains(
    scope: RememberStateFlowScope,
    account: DAccount,
    counters: AccountCounters,
) {
    if (counters.equivalentDomains <= 0) {
        return
    }

    val equivalentDomainsItem = VaultViewItem.Action(
        id = "equivalent_domains",
        title = scope.translate(Res.string.equivalent_domains),
        leading = {
            BadgedBox(
                badge = {
                    val count = counters.equivalentDomains
                    AnimatedTotalCounterBadge(
                        count = count,
                    )
                },
            ) {
                Icon(Icons.Outlined.Domain, null)
            }
        },
        trailing = {
            ChevronIcon()
        },
        onClick = {
            val route = EquivalentDomainsRoute(
                args = EquivalentDomainsRoute.Args(
                    accountId = account.id,
                ),
            )
            val intent = NavigationIntent.NavigateToRoute(route)
            scope.navigate(intent)
        },
    )
    emit(equivalentDomainsItem)
}
