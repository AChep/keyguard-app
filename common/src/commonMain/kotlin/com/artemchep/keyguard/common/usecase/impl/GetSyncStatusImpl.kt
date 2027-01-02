package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.displayName
import com.artemchep.keyguard.common.service.permission.Permission
import com.artemchep.keyguard.common.service.permission.PermissionService
import com.artemchep.keyguard.common.service.permission.PermissionState
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppUpdate
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetLocalNetworkAccessHint
import com.artemchep.keyguard.common.usecase.GetMetas
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.common.usecase.GetSyncStatus
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold

@OptIn(ExperimentalCoroutinesApi::class)
class GetSyncStatusImpl(
    private val permissionService: PermissionService,
    private val getAccounts: GetAccounts,
    private val getProfiles: GetProfiles,
    private val getMetas: GetMetas,
    private val getCiphers: GetCiphers,
    private val getFolders: GetFolders,
    private val getSends: GetSends,
    private val syncSupervisor: SupervisorRead,
    private val getLocalNetworkAccessHint: GetLocalNetworkAccessHint,
    private val getAppUpdate: GetAppUpdate,
    private val itemWaits: (accountId: String) -> Flow<DItemWaits>,
    /** How this device reaches the other devices of a native account, by its local id, once that is read. */
    private val presence: (accountId: String) -> Flow<Map<Id, NativePeerPresence>> = { emptyFlow() },
    private val affectedDevices: (accountId: String) -> Flow<Int?> = { flowOf(0) },
) : GetSyncStatus {
    /** Per account counts of the entities that are not synced or failed to sync. */
    private data class Counts(
        val pending: Map<String, Int> = emptyMap(),
        val failedItems: Map<String, Int> = emptyMap(),
        val failedFolders: Map<String, Int> = emptyMap(),
        val failedSends: Map<String, Int> = emptyMap(),
    )

    override fun invoke(): Flow<DSyncStatus> {
        val appUpdateIssueFlow = getAppUpdate()
            .map { update ->
                update?.let(DSyncStatus.Issue::AppUpdate)
            }
            .distinctUntilChanged()
        return combine(
            getAccountsFlow(),
            getPermissionIssuesFlow(),
            appUpdateIssueFlow,
        ) { accounts, permissionIssues, appUpdateIssue ->
            DSyncStatus(
                accounts = accounts,
                issues = accounts.flatMap(::createAccountIssues) +
                        permissionIssues +
                        listOfNotNull(appUpdateIssue),
                lastSyncTimestamp = accounts
                    .mapNotNull { account -> account.lastSyncTimestamp }
                    .maxOrNull(),
            )
        }
            .runningFold(null as DSyncStatus?) { prev, next ->
                next.copy(pendingTotal = pendingTotal(prev, next))
            }
            .filterNotNull()
            .distinctUntilChanged()
    }

    /**
     * Remembers the most pending changes while a sync runs: the uploaded ones
     * are no longer pending, so the current count alone can not tell progress.
     */
    private fun pendingTotal(
        prev: DSyncStatus?,
        next: DSyncStatus,
    ): Int {
        val running = next.accounts.any { it.syncing }
        if (!running) {
            return 0
        }
        return maxOf(prev?.pendingTotal ?: 0, next.pendingCount)
    }

    private fun getAccountsFlow(): Flow<List<DSyncStatus.Account>> {
        val syncingFlow = syncSupervisor
            .get(AccountTask.SYNC)
            .map { accountIds -> accountIds.mapTo(mutableSetOf()) { it.id } }
            .distinctUntilChanged()
        return combine(
            getAccounts(),
            getProfiles(),
            getMetas(),
            getCountsFlow(),
            combine(syncingFlow, getNativeStatusFlow(), ::Pair),
        ) { accounts, profiles, metas, counts, (syncing, nativeStatus) ->
            val profilesById = profiles.associateBy { it.accountId }
            val metasById = metas.associateBy { it.accountId.id }
            accounts.map { account ->
                createAccount(
                    account = account,
                    profile = profilesById[account.id.id],
                    meta = metasById[account.id.id],
                    counts = counts,
                    syncing = account.id.id in syncing,
                    status = nativeStatus[account.id.id],
                )
            }
        }
    }

    private data class NativeStatus(
        val exchange: DSyncStatus.Exchange,
        val waits: DItemWaits,
        val affectedDevices: Int? = 0,
    )

    private fun getNativeStatusFlow(): Flow<Map<String, NativeStatus>> = getAccounts()
        .map { accounts ->
            accounts
                .filter { it.type == AccountType.NATIVE }
                .mapTo(mutableSetOf()) { it.id.id }
        }
        // Other changes of the accounts must not read the devices again.
        .distinctUntilChanged()
        .flatMapLatest { accountIds ->
            if (accountIds.isEmpty()) {
                return@flatMapLatest flowOf(emptyMap())
            }
            val flows = accountIds.map { accountId ->
                val exchange = presence(accountId)
                    .map { devices -> devices.values.toExchange() }
                    // The read waits for the lock of the vault, the status does not.
                    .onStart { emit(DSyncStatus.Exchange.Unknown) }
                    // Nor does it end with a read that failed: it is of the other accounts too.
                    .catch { emit(DSyncStatus.Exchange.Unknown) }
                val waits = itemWaits(accountId)
                    .onStart { emit(DItemWaits.Checking) }
                    .catch { emit(DItemWaits.Unavailable) }
                val devices = affectedDevices(accountId).catch { emit(null) }
                combine(exchange, waits, devices) { last, pending, affected ->
                    accountId to NativeStatus(last, pending, affected)
                }.onStart {
                    emit(accountId to NativeStatus(DSyncStatus.Exchange.Unknown, DItemWaits.Checking))
                }
            }
            combine(flows) { it.toMap() }
        }
        .distinctUntilChanged()

    private fun Collection<NativePeerPresence>.toExchange(): DSyncStatus.Exchange {
        if (any { it.connected }) {
            return DSyncStatus.Exchange.Connected
        }
        return mapNotNull { it.lastMet }
            .maxOrNull()
            ?.let(DSyncStatus.Exchange::Met)
            ?: DSyncStatus.Exchange.Never
    }

    private fun getCountsFlow(): Flow<Counts> = combine(
        getCiphers(),
        getFolders(),
        getSends(),
    ) { ciphers, folders, sends ->
        val pending = buildMap<String, Int> {
            fun add(accountId: String) = put(accountId, getOrElse(accountId) { 0 } + 1)
            ciphers.forEach { if (!it.synced) add(it.accountId) }
            folders.forEach { if (!it.synced) add(it.accountId) }
            sends.forEach { if (!it.synced) add(it.accountId) }
        }
        Counts(
            pending = pending,
            failedItems = ciphers
                .filter { it.hasError }
                .groupingBy { it.accountId }
                .eachCount(),
            failedSends = sends.filter { it.hasError }.groupingBy { it.accountId }.eachCount(),
            failedFolders = folders
                .filter { it.hasError }
                .groupingBy { it.accountId }
                .eachCount(),
        )
    }.distinctUntilChanged()

    private fun createAccount(
        account: DAccount,
        profile: DProfile?,
        meta: DMeta?,
        counts: Counts,
        syncing: Boolean,
        status: NativeStatus?,
    ): DSyncStatus.Account {
        val id = account.id.id
        val native = account.type == AccountType.NATIVE
        val title = profile?.displayName
            ?.takeIf { it.isNotBlank() }
            ?: account.username
            ?: account.host
        return DSyncStatus.Account(
            id = account.id,
            type = account.type,
            title = title,
            host = account.host,
            // For a native account it is when its rows were last written,
            // not when it last met a device.
            lastSyncTimestamp = meta?.lastSyncTimestamp.takeUnless { native },
            syncing = syncing,
            pendingCount = counts.pending[id] ?: 0,
            failedItemCount = counts.failedItems[id] ?: 0,
            failedFolderCount = counts.failedFolders[id] ?: 0,
            failedSendCount = counts.failedSends[id] ?: 0,
            failure = meta?.forProvider(account.type)?.lastSyncResult as? DMeta.LastSyncResult.Failure,
            accountIcons = profile?.accountIcons ?: AccountIcons(),
            exchange = if (native) status?.exchange ?: DSyncStatus.Exchange.Unknown else null,
            itemWaits = if (native) status?.waits ?: DItemWaits.Checking else DItemWaits.None,
            affectedDeviceCount = if (native && status != null) status.affectedDevices else 0,
        )
    }

    private fun createAccountIssues(
        account: DSyncStatus.Account,
    ): List<DSyncStatus.Issue> = buildList {
        val failure = account.failure
        if (failure != null) {
            if (failure.recovery == SyncRecovery.SIGN_IN) {
                add(DSyncStatus.Issue.SignIn(account.id))
            } else if (!account.syncing) {
                // A running sync is the retry, so the old
                // failure is not a problem anymore.
                add(
                    DSyncStatus.Issue.SyncFailed(
                        accountId = account.id,
                        reason = failure.reason,
                        recovery = failure.recovery,
                        cause = failure.cause,
                    ),
                )
            }
        }
        if (account.failedItemCount > 0) {
            add(DSyncStatus.Issue.FailedItems(account.id, account.failedItemCount))
        }
        if (account.failedSendCount > 0) {
            add(DSyncStatus.Issue.FailedSends(account.id, account.failedSendCount))
        }
        if (account.failedFolderCount > 0) {
            add(DSyncStatus.Issue.FailedFolders(account.id, account.failedFolderCount))
        }
    }

    private fun getPermissionIssuesFlow(): Flow<List<DSyncStatus.Issue>> = combine(
        permissionService
            .getState(Permission.LOCAL_NETWORK)
            .flatMapLatest { state ->
                if (state is PermissionState.Declined) {
                    // Only ask for the local network access if
                    // an account might need it.
                    return@flatMapLatest getLocalNetworkAccessHint()
                        .map { showHint -> state.takeIf { showHint } }
                }
                flowOf(null)
            },
        permissionService
            .getState(Permission.POST_NOTIFICATIONS)
            .map { state -> state as? PermissionState.Declined },
    ) { localNetwork, notifications ->
        listOfNotNull(localNetwork, notifications)
            .map { DSyncStatus.Issue.Permission(it) }
    }
}
