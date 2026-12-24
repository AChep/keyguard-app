package com.artemchep.keyguard.feature.sync

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.usecase.GetSyncStatus
import com.artemchep.keyguard.common.usecase.QueueSyncAll
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.feature.auth.AccountViewRouteFactory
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
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.map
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
): Loadable<SyncStatusState> = produceScreenState(
    key = "sync_status",
    initial = Loadable.Loading,
) {
    // The popup closes when it leads to another screen, so
    // Back returns to where the user opened it from.
    fun navigateInstead(route: Route) {
        val intent = NavigationIntent.Composite(
            listOf(
                NavigationIntent.PopById(screenId, exclusive = false),
                NavigationIntent.NavigateToRoute(route),
            ),
        )
        navigate(intent)
    }

    fun onSyncAccount(accountId: AccountId) {
        queueSyncById(accountId)
            .attempt()
            .launchIn(appScope)
    }

    fun onOpenAccount(accountId: AccountId) {
        val route = accountViewRouteFactory.create(accountId)
        navigateInstead(route)
    }

    fun onReviewItems(accountId: AccountId, title: String) {
        val route = vaultRouteFactory.create(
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

    val onSyncAll: () -> Unit = {
        queueSyncAll()
            .attempt()
            .launchIn(appScope)
    }
    val onClose: () -> Unit = {
        navigatePopSelf()
    }
    getSyncStatus()
        .map { status ->
            val itemsTitle = translate(Res.string.items)
            val titles = status.accounts.associate { it.id to it.title }
            val issues = status.issues
                .map { issue ->
                    createIssue(
                        issue = issue,
                        titles = titles,
                        onOpenAccount = ::onOpenAccount,
                        onSyncAccount = ::onSyncAccount,
                        onReviewItems = { accountId ->
                            onReviewItems(accountId, itemsTitle)
                        },
                        onReviewFolders = ::onReviewFolders,
                    )
                }
                .toImmutableList()
            val accounts = status.accounts
                .map { account ->
                    createAccount(
                        account = account,
                        onOpenAccount = ::onOpenAccount,
                    )
                }
                .toImmutableList()
            val state = SyncStatusState(
                status = status.state,
                lastSyncTimestamp = status.lastSyncTimestamp,
                problemCount = status.problemCount,
                pendingCount = status.pendingCount,
                syncingAccountCount = status.accounts.count { it.syncing },
                upload = createUpload(status),
                issues = issues,
                accounts = accounts,
                onSyncAll = onSyncAll
                    .takeIf { status.accounts.none { it.syncing } },
                onClose = onClose,
            )
            Loadable.Ok(state)
        }
}

private fun createAccount(
    account: DSyncStatus.Account,
    onOpenAccount: (AccountId) -> Unit,
) = SyncStatusState.Account(
    key = account.id.id,
    type = account.type,
    title = account.title,
    host = account.host,
    status = account.status,
    lastSyncTimestamp = account.lastSyncTimestamp,
    onClick = {
        onOpenAccount(account.id)
    },
)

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
    onOpenAccount: (AccountId) -> Unit,
    onSyncAccount: (AccountId) -> Unit,
    onReviewItems: (AccountId) -> Unit,
    onReviewFolders: (AccountId) -> Unit,
): SyncStatusState.Issue = when (issue) {
    is DSyncStatus.Issue.SignIn -> SyncStatusState.Issue(
        key = issue.key,
        kind = SyncStatusState.Issue.Kind.SIGN_IN,
        problem = issue.problem,
        accountTitle = titles[issue.accountId],
        // The account screen asks for the password again.
        onClick = { onOpenAccount(issue.accountId) },
    )

    is DSyncStatus.Issue.SyncFailed -> SyncStatusState.Issue(
        key = issue.key,
        kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
        problem = issue.problem,
        accountTitle = titles[issue.accountId],
        reason = issue.reason,
        onClick = { onSyncAccount(issue.accountId) },
    )

    is DSyncStatus.Issue.FailedItems -> SyncStatusState.Issue(
        key = issue.key,
        kind = SyncStatusState.Issue.Kind.FAILED_ITEMS,
        problem = issue.problem,
        accountTitle = titles[issue.accountId],
        count = issue.count,
        onClick = { onReviewItems(issue.accountId) },
    )

    is DSyncStatus.Issue.FailedFolders -> SyncStatusState.Issue(
        key = issue.key,
        kind = SyncStatusState.Issue.Kind.FAILED_FOLDERS,
        problem = issue.problem,
        accountTitle = titles[issue.accountId],
        count = issue.count,
        onClick = { onReviewFolders(issue.accountId) },
    )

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
