package com.artemchep.keyguard.feature.sync

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.GetSyncStatus
import com.artemchep.keyguard.common.usecase.QueueSyncAll
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.feature.auth.AccountViewRouteFactory
import com.artemchep.keyguard.feature.auth.certificate.AccountClientCertificateRoute
import com.artemchep.keyguard.feature.auth.keepass.access.KeePassAccessRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.LinkedVaultRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeDeviceAttention
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeWaitCount
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactory
import com.artemchep.keyguard.feature.home.vault.folders.FoldersRoute
import com.artemchep.keyguard.feature.home.vault.folders.FoldersRouteFactory
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.send.failedSendsRoute
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import org.koin.compose.currentKoinScope

@Composable
fun produceSyncStatusState(
) = with(currentKoinScope()) {
    produceSyncStatusState(
        getSyncStatus = get(),
        queueSyncAll = get(),
        queueSyncById = get(),
        accountViewRouteFactory = get(),
        vaultRouteFactory = get(),
        foldersRouteFactory = get(),
        db = get(),
        nativePeople = get(),
        nativeSync = get(),
        pendingInvitations = get<LinkedVaultInvitations>().hasPending,
    )
}

@Composable
fun produceSyncStatusState(
    getSyncStatus: GetSyncStatus,
    queueSyncAll: QueueSyncAll,
    queueSyncById: QueueSyncById,
    accountViewRouteFactory: AccountViewRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
    foldersRouteFactory: FoldersRouteFactory,
    db: VaultDatabaseManager,
    nativePeople: NativeAccountPeople,
    nativeSync: NativeSyncStatus,
    pendingInvitations: Flow<Boolean>,
): Loadable<SyncStatusState> = produceScreenState(
    key = "sync_status",
    initial = Loadable.Loading,
) {
    fun onSyncAccount(accountId: AccountId) {
        queueSyncById(accountId)
            .attempt()
            .launchIn(appScope)
    }

    fun onOpenAccount(accountId: AccountId) {
        val route = accountViewRouteFactory.create(accountId)
        navigateInstead(route)
    }

    fun onReviewFolders(accountId: AccountId) {
        val route = foldersRouteFactory.create(
            args = FoldersRoute.Args(
                filter = failedFilter(accountId),
            ),
        )
        navigateInstead(route)
    }

    fun onSyncAll() {
        queueSyncAll()
            .attempt()
            .launchIn(appScope)
    }
    val statusFlow = getSyncStatus()
        .shareInScreenScope()
    val nativeFlow = syncStatusNativeFlow(statusFlow, db, nativePeople, nativeSync)
    // The status can open before the invitation inbox has loaded.
    val inboxFlow = pendingInvitations.onStart { emit(false) }
    combine(statusFlow, nativeFlow, inboxFlow) { status, native, hasPendingInvitations ->
        val itemsTitle = translate(Res.string.items)
        val sendsTitle = translate(Res.string.sends)
        val titles = status.accounts.associate { it.id to it.title }
        val issues = status.issues
            .map { issue ->
                createIssue(
                    issue = issue,
                    titles = titles,
                    onRecover = { id, recovery ->
                        when (recovery) {
                            SyncRecovery.RETRY -> onSyncAccount(id)
                            SyncRecovery.REPLACE_CERTIFICATE ->
                                navigateInstead(AccountClientCertificateRoute(id.id))
                            SyncRecovery.RECONNECT_DRIVE, SyncRecovery.EDIT_S3, SyncRecovery.EDIT_WEBDAV,
                            SyncRecovery.UPDATE_DATABASE_CREDENTIALS,
                            SyncRecovery.SIGN_IN, SyncRecovery.REVIEW -> onOpenAccount(id)
                            SyncRecovery.RESTORE_DATABASE_ACCESS -> navigateInstead(KeePassAccessRoute(id))
                        }
                    },
                    onReviewItems = { accountId ->
                        navigateInstead(vaultRouteFactory.failedItemsRoute(accountId, itemsTitle))
                    },
                    onReviewFolders = ::onReviewFolders,
                    onReviewSends = { navigateInstead(failedSendsRoute(it.id, sendsTitle)) },
                )
            }
        val accounts = status.accounts
            .map { account -> createAccount(account, native[account.id.id], ::onOpenAccount) }
            .toImmutableList()
        val state = SyncStatusState(
            status = status.state,
            lastSyncTimestamp = status.lastSyncTimestamp,
            exchange = status.exchange,
            problemCount = status.problemCount,
            pendingCount = status.pendingCount,
            syncingAccountCount = status.accounts.count { it.syncing },
            waitingAccountCount = status.waitingAccountCount,
            affectedDeviceCount = status.affectedDeviceCount,
            upload = createUpload(status),
            issues = syncStatusIssues(issues, hasPendingInvitations),
            accounts = accounts,
            onSyncAll = when {
                !status.canSyncAll -> null
                status.manualSyncAccountIds.size == status.accounts.size -> ::onSyncAll
                else -> ({ status.manualSyncAccountIds.forEach(::onSyncAccount) })
            },
            onClose = { navigatePopSelf() },
        )
        Loadable.Ok(state)
    }
}

/** Put the inbox after sync failures and before permission and update suggestions. */
internal fun RememberStateFlowScope.syncStatusIssues(
    issues: List<SyncStatusState.Issue>,
    hasPendingInvitations: Boolean,
): ImmutableList<SyncStatusState.Issue> {
    val rows = issues.toPersistentList()
    if (!hasPendingInvitations) return rows
    val invitations = SyncStatusState.Issue(
        key = "vault_invitations",
        kind = SyncStatusState.Issue.Kind.VAULT_INVITATIONS,
        problem = false,
        onClick = { navigateInstead(LinkedVaultRoute()) },
    )
    return rows.addingAt(rows.indexOfLast { it.problem } + 1, invitations)
}

internal suspend fun RememberStateFlowScope.createAccount(
    account: DSyncStatus.Account,
    native: SyncStatusState.Native?,
    onOpenAccount: (AccountId) -> Unit,
) = SyncStatusState.Account(
    key = account.id.id,
    accountIcons = account.accountIcons,
    type = account.type,
    title = account.title,
    host = account.host,
    status = account.status,
    lastSyncTimestamp = account.lastSyncTimestamp,
    onClick = {
        if (account.status == DSyncStatus.Account.Status.WAITING ||
            account.status == DSyncStatus.Account.Status.DEVICE_ATTENTION ||
            account.status == DSyncStatus.Account.Status.UNAVAILABLE
        ) {
            navigateInstead(NativeAccountSyncRoute(account.id.id))
        } else {
            onOpenAccount(account.id)
        }
    },
    native = syncStatusWaiting(account, native),
)

// Keep the count visible while device details load or a higher-priority status is showing.
private suspend fun RememberStateFlowScope.syncStatusWaiting(
    account: DSyncStatus.Account,
    native: SyncStatusState.Native?,
): SyncStatusState.Native? {
    val count = account.affectedDeviceCount
    val shown = account.status == DSyncStatus.Account.Status.DEVICE_ATTENTION && native?.hasDeviceIssues == true
    val message = when (val waits = account.itemWaits) {
        DItemWaits.None -> when {
            count == null -> translate(Res.string.native_waiting_failed)
            count == 0 || shown -> null
            else -> nativeDeviceAttention(count)
        }
        is DItemWaits.Waiting -> nativeWaitCount(waits)
        DItemWaits.Unavailable -> translate(Res.string.native_waiting_failed)
        DItemWaits.Checking -> translate(Res.string.native_waiting_checking)
    } ?: return native
    return native?.copy(title = null, text = message, lastExchangeAt = null)
        ?: SyncStatusState.Native(title = null, text = message, lastExchangeAt = null)
}

private fun createUpload(
    status: DSyncStatus,
) = status.uploadProgress?.let { progress ->
    SyncStatusState.Upload(
        progress = progress,
        uploaded = status.pendingTotal - status.pendingCount,
        total = status.pendingTotal,
    )
}

private fun failedFilter(accountId: AccountId) = DFilter.And(
    listOf(
        DFilter.ById(
            id = accountId.id,
            what = DFilter.ById.What.ACCOUNT,
        ),
        DFilter.ByError(
            error = true,
        ),
    ),
)

private fun RememberStateFlowScope.createIssue(
    issue: DSyncStatus.Issue,
    titles: Map<AccountId, String>,
    onRecover: (AccountId, SyncRecovery) -> Unit,
    onReviewItems: (AccountId) -> Unit,
    onReviewFolders: (AccountId) -> Unit,
    onReviewSends: (AccountId) -> Unit,
): SyncStatusState.Issue = when (issue) {
    is DSyncStatus.Issue.SignIn -> SyncStatusState.Issue(
        key = issue.key,
        kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
        recovery = SyncRecovery.SIGN_IN,
        problem = issue.problem,
        accountTitle = titles[issue.accountId],
        onClick = if (SyncRecovery.SIGN_IN.isAvailable()) {
            { onRecover(issue.accountId, SyncRecovery.SIGN_IN) }
        } else {
            null
        },
    )

    is DSyncStatus.Issue.SyncFailed -> SyncStatusState.Issue(
        key = issue.key,
        kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
        problem = issue.problem,
        accountTitle = titles[issue.accountId],
        reason = issue.reason,
        recovery = issue.recovery,
        cause = issue.cause,
        onClick = if (issue.recovery.isAvailable()) {
            { onRecover(issue.accountId, issue.recovery) }
        } else {
            null
        },
    )

    is DSyncStatus.Issue.FailedItems -> reviewIssue(
        issue, SyncStatusState.Issue.Kind.FAILED_ITEMS, titles[issue.accountId], issue.count,
    ) { onReviewItems(issue.accountId) }

    is DSyncStatus.Issue.FailedFolders -> reviewIssue(
        issue, SyncStatusState.Issue.Kind.FAILED_FOLDERS, titles[issue.accountId], issue.count,
    ) { onReviewFolders(issue.accountId) }

    is DSyncStatus.Issue.FailedSends -> reviewIssue(
        issue, SyncStatusState.Issue.Kind.FAILED_SENDS, titles[issue.accountId], issue.count,
    ) { onReviewSends(issue.accountId) }

    is DSyncStatus.Issue.AppUpdate -> SyncStatusState.Issue(
        key = issue.key,
        kind = SyncStatusState.Issue.Kind.APP_UPDATE,
        problem = issue.problem,
        version = issue.update.version,
        // The release page, or the store listing.
        onClick = issue.update.url?.let { url ->
            // lambda
            {
                val intent = NavigationIntent.NavigateToBrowser(url)
                navigate(intent)
            }
        },
    )

    is DSyncStatus.Issue.Permission -> SyncStatusState.Issue(
        key = issue.key,
        kind = SyncStatusState.Issue.Kind.PERMISSION,
        problem = issue.problem,
        permission = issue.state.permission,
        onClick = { issue.state.ask(context) },
    )
}

// The popup closes when it leads to another screen, so
// Back returns to where the user opened it from.
internal fun RememberStateFlowScope.navigateInstead(route: Route) {
    val intent = NavigationIntent.Composite(
        listOf(
            NavigationIntent.PopById(screenId, exclusive = false),
            NavigationIntent.NavigateToRoute(route),
        ),
    )
    navigate(intent)
}

private fun reviewIssue(
    issue: DSyncStatus.Issue,
    kind: SyncStatusState.Issue.Kind,
    accountTitle: String?,
    count: Int,
    onClick: () -> Unit,
) = SyncStatusState.Issue(
    key = issue.key,
    kind = kind,
    problem = issue.problem,
    accountTitle = accountTitle,
    count = count,
    onClick = onClick.takeIf { SyncRecovery.REVIEW.isAvailable() },
)

private fun VaultRouteFactory.failedItemsRoute(accountId: AccountId, title: String) = create(
    args = VaultRoute.Args(
        appBar = VaultRoute.Args.AppBar(
            title = title,
            subtitle = TextHolder.Res(Res.string.syncstatus_header_title),
        ),
        filter = failedFilter(accountId),
        trash = null,
        preselect = false,
        canAddSecrets = false,
    ),
)
