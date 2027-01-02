package com.artemchep.keyguard.apple.account

import org.jetbrains.compose.resources.StringResource
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.RemoteSettingsSheets
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.feature.sync.messageResource
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.usecase.GetSyncStatus
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.feature.auth.accountStateProducer
import com.artemchep.keyguard.feature.home.settings.accounts.AccountListState
import com.artemchep.keyguard.feature.home.settings.accounts.accountListScreenStateProducer
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountItem
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.newDetailStateFlowScope
import com.artemchep.keyguard.apple.core.newHeadlessStateFlowScope
import com.artemchep.keyguard.apple.dialog.DialogController
import com.artemchep.keyguard.apple.model.buildSelectionActionSnapshots
import com.artemchep.keyguard.apple.model.collectDetailOnMain
import com.artemchep.keyguard.apple.model.invokeAction
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.scope.Scope

internal class AccountsController(
    private val ctx: CoreContext,
    private val dialogController: DialogController,
) {
    /**
     * Defaults to the dialog-only interceptor; [CoreControllers] late-binds it to the
     * navigation stack so the account's "view items" (a [VaultRoute]) pushes onto
     * the Settings-scope stack instead of being dropped.
     */
    var navigationInterceptorProvider: (Scope) -> ((NavigationIntent) -> Boolean) =
        { sessionKoin -> dialogController.navigationInterceptor(sessionKoin = sessionKoin) }

    /** List actions are separate from each presentation's detail session. */
    private var accountListActionHandlers: Map<String, () -> Unit> = emptyMap()

    fun observeAccountList(
        onChange: (AccountListSnapshot) -> Unit,
    ): KeyguardCancellable {
        val leContext = ctx.koin.get<LeContext>()
        return ctx.launchSessionObserver(
            onLocked = {
                accountListActionHandlers = emptyMap()
                onChange(AccountListSnapshot.empty)
            },
        ) { state ->
            val producerScope = this
            // The selection's bulk actions navigate; thread the same interceptor the detail
            // pane uses so those intents are handled instead of being dropped.
            val producerFlow = with(state.sessionKoin) {
                ctx.koin.newHeadlessStateFlowScope(
                    "account_list",
                    producerScope,
                    navigationInterceptorProvider(state.sessionKoin),
                )
                    .accountListScreenStateProducer(
                        rootRouterName = null,
                        queueSyncById = get(),
                        syncSupervisor = get(),
                        removeAccountById = get(),
                        getAccounts = get(),
                        getProfiles = get(),
                        getAccountHasError = get(),
                        getCanAddAccount = get(),
                        vaultRouteFactory = get(),
                        accountViewRouteFactory = get(),
                        confirmationRouteFactory = get(),
                        windowCoroutineScope = get(),
                    )
            }
            producerFlow
                .map { wrapper ->
                    // SwiftUI owns account-list navigation by id.
                    val accountListState = wrapper.unwrap(onAddAccount = {})
                    val handlers = LinkedHashMap<String, () -> Unit>()
                    val snapshot = buildAccountListSnapshot(accountListState, leContext, handlers)
                    snapshot to handlers
                }
                .collectOnMain { (snapshot, handlers) ->
                    accountListActionHandlers = handlers
                    onChange(snapshot)
                }
        }
    }

    private suspend fun buildAccountListSnapshot(
        state: AccountListState,
        leContext: LeContext,
        handlers: LinkedHashMap<String, () -> Unit>,
    ): AccountListSnapshot {
        val selection = state.selection
        val selecting = selection != null
        val items = state.items.mapNotNull { item ->
            when (item) {
                is AccountItem.Item -> {
                    // The per-row tap (while selecting) / long-press (to start a
                    // selection) both toggle this account's membership; register both
                    // under one id so the Swift checkmark drives the producer selection.
                    val toggleActionId = (item.onClick.takeIf { selecting } ?: item.onLongClick)
                        ?.let { onClick ->
                            val id = "${item.id}:toggle"
                            handlers[id] = onClick
                            id
                        }
                    AccountListItemSnapshot(
                        id = item.id,
                        accountId = item.id,
                        name = item.name,
                        title = item.title?.text?.takeIf { it.isNotBlank() } ?: item.name,
                        host = item.text,
                        error = item.error,
                        hidden = item.hidden,
                        premium = item.premium,
                        syncing = item.syncing,
                        selecting = item.selecting,
                        selected = item.isSelected,
                        toggleActionId = toggleActionId,
                    )
                }

                is AccountItem.Section -> null
            }
        }

        // Besides the overflow actions, the Compose AccountsSelection bar renders dedicated
        // Sync / Select-all / Clear affordances.
        val selectionActions =
            buildSelectionActionSnapshots(selection?.actions, leContext, handlers)
        val selectionSyncActionId = selection?.onSync?.let { onSync ->
            handlers["selection:sync"] = onSync
            "selection:sync"
        }
        val selectionSelectAllActionId = selection?.onSelectAll?.let { onSelectAll ->
            handlers["selection:select_all"] = onSelectAll
            "selection:select_all"
        }
        val selectionClearActionId = selection?.onClear?.let { onClear ->
            handlers["selection:clear"] = onClear
            "selection:clear"
        }

        return AccountListSnapshot(
            loaded = !state.isLoading,
            items = items,
            selectionCount = selection?.count ?: 0,
            selectionActions = selectionActions,
            selectionSyncActionId = selectionSyncActionId,
            selectionSelectAllActionId = selectionSelectAllActionId,
            selectionClearActionId = selectionClearActionId,
        )
    }

    fun invokeAccountListAction(id: String) {
        accountListActionHandlers.invokeAction(id)
    }

    fun observeSyncStatus(
        onChange: (SyncStatusSnapshot) -> Unit,
    ): KeyguardCancellable {
        return ctx.launchSessionObserver(
            onLocked = {
                onChange(SyncStatusSnapshot.empty)
            },
        ) { state ->
            val leContext = ctx.koin.get<LeContext>()
            val getSyncStatus: GetSyncStatus = state.sessionKoin.get()
            getSyncStatus()
                .map { status -> status.toSnapshot { textResource(it, leContext) } }
                // The snapshot leaves out some issues, so a change
                // of those alone must not reach the native UI.
                .distinctUntilChanged()
                .collectOnMain { onChange(it) }
        }
    }

    /** Queues a sync of one account; the observed sync status shows its progress. */
    fun syncAccount(accountId: String) {
        ctx.scope.launch {
            // Sync dependencies belong to the unlocked session, not the app DI.
            val state = ctx.currentState() as? VaultState.Main ?: return@launch
            val queueSyncById = state.sessionKoin.get<QueueSyncById>()
            queueSyncById(AccountId(accountId)).bind()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun makeDetailSession(
        accountId: String,
    ): AccountDetailSession = AccountDetailSession(RemoteSettingsSheets(ctx)) { publish, owner ->
        val leContext = ctx.koin.get<LeContext>()
        ctx.launchSessionObserver(
            onLocked = {
                owner.settingsSheets?.cancel()
                publish(AccountDetailSnapshot.empty, emptyMap())
            },
        ) { state ->
            state.sessionKoin.accountDetails(accountId, this, owner)
                .accountDetailSnapshots(leContext)
                .collectDetailOnMain { update ->
                    publish(update.snapshot, update.handlers)
                }
        }
    }

    private suspend fun Scope.accountDetails(
        accountId: String,
        producerScope: CoroutineScope,
        owner: AccountDetailSession,
    ) = accountStateProducer(
        screen = ctx.koin.newDetailStateFlowScope(
            sessionKoin = this,
            name = "account_view",
            scope = producerScope,
            navigationInterceptor = owner.interceptor(producerScope, this, navigationInterceptorProvider(this)),
        ),
        accountId = AccountId(accountId),
        includeNative = false,
    )
}

internal suspend fun DSyncStatus.toSnapshot(
    text: suspend (StringResource) -> String,
): SyncStatusSnapshot {
    val titles = accounts.associate { it.id to it.title }
    val issues = issues.mapNotNull { issue ->
        val (kind, accountId) = issue.appleKind() ?: return@mapNotNull null
        SyncStatusIssueSnapshot(
            key = issue.key,
            kind = kind,
            accountId = accountId.id,
            accountTitle = titles[accountId].orEmpty(),
            count = when (issue) {
                is DSyncStatus.Issue.FailedItems -> issue.count
                is DSyncStatus.Issue.FailedFolders -> issue.count
                is DSyncStatus.Issue.FailedSends -> issue.count
                else -> 0
            },
            reason = (issue as? DSyncStatus.Issue.SyncFailed)?.let { failure ->
                failure.recovery.messageResource(failure.cause)?.let { text(it) } ?: failure.reason
            },
            action = issue.appleAction(),
        )
    }
    return SyncStatusSnapshot(
        loaded = true,
        syncing = state == DSyncStatus.State.SYNCING,
        failed = state == DSyncStatus.State.FAILED,
        waitingAccountCount = waitingAccountCount,
        affectedDeviceCount = affectedDeviceCount,
        checkingChanges = state == DSyncStatus.State.CHECKING,
        changesUnavailable = state == DSyncStatus.State.UNAVAILABLE,
        errorCount = problemCount,
        pendingCount = pendingCount,
        pendingTotal = if (uploadProgress != null) pendingTotal else 0,
        canSyncAll = this.canSyncAll,
        manualSyncAccountIds = manualSyncAccountIds.map { it.id },
        syncingAccountCount = accounts.count { it.syncing },
        lastSyncTimestampMs = lastSyncTimestamp?.toEpochMilliseconds(),
        issues = issues,
        accounts = accounts.map { it.toSyncAccountSnapshot() },
    )
}

private fun DSyncStatus.Account.toSyncAccountSnapshot() = SyncStatusAccountSnapshot(
    id = id.id,
    title = title,
    host = host,
    local = type.local,
    status = when (status) {
        DSyncStatus.Account.Status.UP_TO_DATE -> SyncStatusAccountSnapshot.STATUS_UP_TO_DATE
        DSyncStatus.Account.Status.WAITING -> SyncStatusAccountSnapshot.STATUS_WAITING
        DSyncStatus.Account.Status.DEVICE_ATTENTION -> SyncStatusAccountSnapshot.STATUS_DEVICE_ATTENTION
        DSyncStatus.Account.Status.CHECKING -> SyncStatusAccountSnapshot.STATUS_CHECKING
        DSyncStatus.Account.Status.UNAVAILABLE -> SyncStatusAccountSnapshot.STATUS_UNAVAILABLE
        DSyncStatus.Account.Status.SYNCING -> SyncStatusAccountSnapshot.STATUS_SYNCING
        DSyncStatus.Account.Status.SIGNED_OUT -> SyncStatusAccountSnapshot.STATUS_SIGNED_OUT
        DSyncStatus.Account.Status.FAILED -> SyncStatusAccountSnapshot.STATUS_FAILED
    },
    lastSyncTimestampMs = lastSyncTimestamp?.toEpochMilliseconds(),
    waitingItemCount = (itemWaits as? DItemWaits.Waiting)?.count ?: 0,
    affectedDeviceCount = affectedDeviceCount ?: 0,
)

private fun DSyncStatus.Issue.appleAction(): String? = when (this) {
    is DSyncStatus.Issue.FailedSends -> SyncStatusIssueSnapshot.ACTION_SENDS
    is DSyncStatus.Issue.SyncFailed -> when (recovery) {
        SyncRecovery.RETRY -> SyncStatusIssueSnapshot.ACTION_SYNC
        SyncRecovery.RESTORE_DATABASE_ACCESS -> null
        SyncRecovery.REPLACE_CERTIFICATE, SyncRecovery.RECONNECT_DRIVE, SyncRecovery.EDIT_S3,
        SyncRecovery.EDIT_WEBDAV, SyncRecovery.UPDATE_DATABASE_CREDENTIALS,
        SyncRecovery.REVIEW, SyncRecovery.SIGN_IN -> SyncStatusIssueSnapshot.ACTION_ACCOUNT
    }
    else -> SyncStatusIssueSnapshot.ACTION_ACCOUNT
}

private fun DSyncStatus.Issue.appleKind(): Pair<String, AccountId>? = when (this) {
    is DSyncStatus.Issue.SignIn -> SyncStatusIssueSnapshot.KIND_SIGN_IN to accountId
    is DSyncStatus.Issue.SyncFailed -> SyncStatusIssueSnapshot.KIND_SYNC_FAILED to accountId
    is DSyncStatus.Issue.FailedItems -> SyncStatusIssueSnapshot.KIND_FAILED_ITEMS to accountId
    is DSyncStatus.Issue.FailedSends -> SyncStatusIssueSnapshot.KIND_FAILED_SENDS to accountId
    is DSyncStatus.Issue.FailedFolders -> SyncStatusIssueSnapshot.KIND_FAILED_FOLDERS to accountId
    // See the note on the snapshot.
    is DSyncStatus.Issue.Permission,
    is DSyncStatus.Issue.AppUpdate,
    -> null
}
