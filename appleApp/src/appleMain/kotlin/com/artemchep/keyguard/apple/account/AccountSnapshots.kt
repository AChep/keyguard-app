package com.artemchep.keyguard.apple.account

import com.artemchep.keyguard.feature.auth.AccountViewState
import com.artemchep.keyguard.apple.model.VaultActionSnapshot
import com.artemchep.keyguard.apple.model.VaultItemSnapshot

data class AccountListItemSnapshot(
    val id: String,
    val accountId: String,
    val name: String,
    val title: String,
    val host: String?,
    val error: Boolean,
    val hidden: Boolean,
    val premium: Boolean,
    val syncing: Boolean,
    /** `true` while a multi-selection is active (the row shows a checkmark). */
    val selecting: Boolean,
    /** `true` when this account is part of the active multi-selection. */
    val selected: Boolean,
    /**
     * Handler id that toggles this account's selection membership, routed back via
     * [KeyguardAccountsCore.invokeAccountListAction]. Always present, but kept nullable to mirror the folders
     * projection.
     */
    val toggleActionId: String?,
)

data class AccountListSnapshot(
    val loaded: Boolean,
    val items: List<AccountListItemSnapshot>,
    /** Number of selected accounts in the active multi-selection; `0` when none. */
    val selectionCount: Int,
    /** The shared producer's bulk actions of the active multi-selection; empty unless [selectionCount] > 0. */
    val selectionActions: List<VaultActionSnapshot>,
    /**
     * Handler id for the selection's "Sync" bulk action (mirrors the dedicated Sync
     * button on the Compose `AccountsSelection` bar); null when not selecting.
     */
    val selectionSyncActionId: String?,
    /**
     * Handler id for "Select all" (selects every account); null when not selecting,
     * or when all accounts are already selected (the producer's `onSelectAll` is null).
     */
    val selectionSelectAllActionId: String?,
    /** Handler id that clears the active multi-selection; null when not selecting. */
    val selectionClearActionId: String?,
) {
    companion object {
        val empty = AccountListSnapshot(
            loaded = false,
            items = emptyList(),
            selectionCount = 0,
            selectionActions = emptyList(),
            selectionSyncActionId = null,
            selectionSelectAllActionId = null,
            selectionClearActionId = null,
        )
    }
}
/**
 * Projects the shared `DSyncStatus`. The permission suggestions are dropped: no native surface
 * renders them, and notification authorization is requested on the first posted alert. The app
 * update is dropped too: the native popup reads it from the app update snapshot.
 *
 * @property syncing `true` while a sync runs or changes wait to be uploaded.
 * @property failed `true` if nothing syncs and [errorCount] problems need the user.
 * @property errorCount the number of problems; each one is an entry of [issues].
 * @property pendingTotal the changes a running sync is uploading; the ones still
 *   [pendingCount] are not uploaded yet. `0` if it does not upload.
 */
data class SyncStatusSnapshot(
    val loaded: Boolean,
    val syncing: Boolean,
    val failed: Boolean,
    val errorCount: Int,
    val pendingCount: Int,
    val pendingTotal: Int,
    val canSyncAll: Boolean,
    val manualSyncAccountIds: List<String>,
    val syncingAccountCount: Int,
    val lastSyncTimestampMs: Long?,
    val issues: List<SyncStatusIssueSnapshot>,
    val accounts: List<SyncStatusAccountSnapshot>,
    val waitingAccountCount: Int = 0,
    val checkingChanges: Boolean = false,
    val changesUnavailable: Boolean = false,
    val affectedDeviceCount: Int = 0,
) {
    val upToDate: Boolean
        get() = loaded && !syncing && !failed && waitingAccountCount == 0 && affectedDeviceCount == 0 &&
            !checkingChanges && !changesUnavailable

    companion object {
        val empty = SyncStatusSnapshot(
            loaded = false,
            syncing = false,
            failed = false,
            errorCount = 0,
            pendingCount = 0,
            pendingTotal = 0,
            canSyncAll = false,
            manualSyncAccountIds = emptyList(),
            syncingAccountCount = 0,
            lastSyncTimestampMs = null,
            issues = emptyList(),
            accounts = emptyList(),
        )
    }
}

/**
 * A problem of the sync and its fix.
 *
 * @property kind the problem to show. The action is chosen separately for this platform.
 * @property count the number of failed items, folders or Sends.
 */
data class SyncStatusIssueSnapshot(
    val key: String,
    val kind: String,
    val accountId: String,
    val accountTitle: String,
    val count: Int,
    val reason: String?,
    val action: String?,
) {
    companion object {
        const val ACTION_SYNC = "sync"
        const val ACTION_ACCOUNT = "account"
        const val ACTION_SENDS = "sends"
        const val KIND_FAILED_SENDS = "failed_sends"
        const val KIND_SIGN_IN = "sign_in"
        const val KIND_SYNC_FAILED = "sync_failed"
        const val KIND_FAILED_ITEMS = "failed_items"
        const val KIND_FAILED_FOLDERS = "failed_folders"
    }
}

/**
 * @property status the shared account status, including local changes still to receive.
 * @property waitingItemCount the visible item count when [status] is [STATUS_WAITING].
 * @property local `true` for a local vault file, such as KeePass.
 */
data class SyncStatusAccountSnapshot(
    val id: String,
    val title: String,
    val host: String,
    val local: Boolean,
    val status: String,
    val lastSyncTimestampMs: Long?,
    val waitingItemCount: Int = 0,
    val affectedDeviceCount: Int = 0,
) {
    companion object {
        const val STATUS_WAITING = "waiting"
        const val STATUS_DEVICE_ATTENTION = "device_attention"
        const val STATUS_CHECKING = "checking"
        const val STATUS_UNAVAILABLE = "unavailable"
        const val STATUS_UP_TO_DATE = "up_to_date"
        const val STATUS_SYNCING = "syncing"
        const val STATUS_SIGNED_OUT = "signed_out"
        const val STATUS_FAILED = "failed"
    }
}

/** Projects the shared [AccountViewState]; [actions] are its header context actions. */
data class AccountDetailSnapshot(
    val loaded: Boolean,
    val notFound: Boolean,
    val syncing: Boolean,
    val title: String,
    val host: String?,
    val email: String?,
    /** The shared `AccountType` name ("BITWARDEN" / "KEEPASS"), or null while loading. */
    val accountType: String?,
    /** Action id of "open web vault" (Bitwarden), or null when unavailable. */
    val openWebVaultActionId: String?,
    /** Action id of "reveal the local database file" (KeePass), or null when unavailable. */
    val openLocalVaultActionId: String?,
    val items: List<VaultItemSnapshot>,
    val actions: List<VaultActionSnapshot>,
    /** The shared recovery action, such as signing in again after a sync failure. */
    val primaryAction: VaultActionSnapshot?,
) {
    companion object {
        val empty = AccountDetailSnapshot(
            loaded = false,
            notFound = false,
            syncing = false,
            title = "",
            host = null,
            email = null,
            accountType = null,
            openWebVaultActionId = null,
            openLocalVaultActionId = null,
            items = emptyList(),
            actions = emptyList(),
            primaryAction = null,
        )
    }
}
