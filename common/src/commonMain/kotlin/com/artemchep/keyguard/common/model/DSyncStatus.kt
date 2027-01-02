package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.common.service.permission.PermissionState
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import kotlin.time.Instant

/**
 * The sync status of the vault: one row per account and the problems
 * that need the user, each with its own fix. Also carries the suggestions
 * the user should know about, such as a newer release of the app.
 *
 * @property lastSyncTimestamp the most recent sync of any account, or `null`
 *   if no account has synced yet. Not of a native one: that has an [Exchange].
 * @property pendingTotal the most changes that waited to be uploaded since the
 *   running sync started, so the upload can show how far it got.
 */
data class DSyncStatus(
    val accounts: List<Account> = emptyList(),
    val issues: List<Issue> = emptyList(),
    val lastSyncTimestamp: Instant? = null,
    val pendingTotal: Int = 0,
    val loading: Boolean = false,
) {
    enum class State {
        UP_TO_DATE,
        DEVICE_ATTENTION,
        WAITING,
        CHECKING,
        UNAVAILABLE,
        SYNCING,
        FAILED,
    }

    val manualSyncAccountIds: List<AccountId> = if (accounts.any { it.syncing }) {
        emptyList()
    } else {
        accounts.filter { it.canSync }.map { it.id }
    }
    val canSyncAll: Boolean get() = manualSyncAccountIds.isNotEmpty()

    /** The number of issues that stop the sync, permissions excluded. */
    val problemCount: Int = issues.count { it.problem }

    val waitingAccountCount: Int = accounts.count { it.itemWaits is DItemWaits.Waiting }

    val affectedDeviceCount: Int = accounts.sumOf { it.affectedDeviceCount ?: 0 }

    /** The number of changes on this device that wait to be uploaded. */
    val pendingCount: Int = accounts.sumOf { it.pendingCount }

    /**
     * The share of the changes that a running sync has uploaded, or `null` if
     * it is not uploading. Only the upload is counted: a sync does not report
     * how much is left to download.
     */
    val uploadProgress: Float? = if (accounts.any { it.syncing } && pendingTotal > 0) {
        (pendingTotal - pendingCount).coerceAtLeast(0).toFloat() / pendingTotal
    } else {
        null
    }

    /**
     * A running sync wins over a problem, so a retry shows its progress. Changes
     * that wait to be uploaded count as syncing once nothing has failed.
     */
    val state: State = when {
        accounts.any { it.syncing } -> State.SYNCING
        problemCount > 0 -> State.FAILED
        pendingCount > 0 -> State.SYNCING
        waitingAccountCount > 0 -> State.WAITING
        accounts.any { it.itemWaits == DItemWaits.Unavailable || it.affectedDeviceCount == null } -> State.UNAVAILABLE
        loading || accounts.any { it.itemWaits == DItemWaits.Checking } -> State.CHECKING
        affectedDeviceCount > 0 -> State.DEVICE_ATTENTION
        else -> State.UP_TO_DATE
    }

    /**
     * How a vault with only native accounts last exchanged with another device,
     * or `null` if any other account is in it: then [lastSyncTimestamp] says it.
     */
    val exchange: Exchange? = run {
        val exchanges = accounts.map { account -> account.exchange ?: return@run null }
        when {
            exchanges.isEmpty() -> null

            Exchange.Connected in exchanges -> Exchange.Connected

            // The account that is not read yet can have the newest time.
            Exchange.Unknown in exchanges -> Exchange.Unknown

            else -> exchanges.filterIsInstance<Exchange.Met>().maxByOrNull { it.at } ?: Exchange.Never
        }
    }

    /**
     * How this device last exchanged with another device of a native account,
     * which has no server to sync with.
     */
    sealed interface Exchange {
        /** Not read yet, as the read can wait for a long write to end. */
        data object Unknown : Exchange

        /** This device never met another one. */
        data object Never : Exchange

        /** A session with another device runs now. */
        data object Connected : Exchange

        /** This device last met another one [at] this time. */
        data class Met(
            val at: Instant,
        ) : Exchange
    }

    /**
     * @property lastSyncTimestamp the last sync of the account, `null` for a native one.
     * @property syncing `true` while a sync of the account runs.
     * @property pendingCount the changes on this device that the server does not have yet.
     * @property failedItemCount the items the server rejected.
     * @property failedFolderCount the folders the server rejected.
     * @property failure the last sync of the account, if it failed.
     * @property exchange what a native account has in place of [lastSyncTimestamp],
     *   `null` for the others.
     */
    data class Account(
        val id: AccountId,
        val type: AccountType,
        val title: String,
        val host: String,
        val lastSyncTimestamp: Instant?,
        val syncing: Boolean,
        val pendingCount: Int,
        val failedItemCount: Int,
        val failedFolderCount: Int,
        val failure: DMeta.LastSyncResult.Failure?,
        val failedSendCount: Int = 0,
        val exchange: Exchange? = null,
        val accountIcons: AccountIcons = AccountIcons(),
        val itemWaits: DItemWaits = DItemWaits.None,
        /** Confirmed live sync obstacles on other devices. Null if the check failed. */
        val affectedDeviceCount: Int? = 0,
    ) {
        enum class Status {
            UP_TO_DATE,
            DEVICE_ATTENTION,
            WAITING,
            CHECKING,
            UNAVAILABLE,
            SYNCING,
            SIGNED_OUT,
            FAILED,
        }

        val canSync: Boolean
            get() = canSyncAccount(syncing, failure?.recovery)

        val failed: Boolean
            get() = failure != null ||
                    failedItemCount > 0 ||
                    failedFolderCount > 0 || failedSendCount > 0

        /** One word for the account, the way the sync status lists it. */
        val status: Status
            get() = when {
                syncing -> Status.SYNCING
                failure?.recovery == SyncRecovery.SIGN_IN -> Status.SIGNED_OUT
                failed -> Status.FAILED
                pendingCount > 0 -> Status.SYNCING
                itemWaits is DItemWaits.Waiting -> Status.WAITING
                itemWaits == DItemWaits.Unavailable || affectedDeviceCount == null -> Status.UNAVAILABLE
                itemWaits == DItemWaits.Checking -> Status.CHECKING
                affectedDeviceCount > 0 -> Status.DEVICE_ATTENTION
                else -> Status.UP_TO_DATE
            }
    }

    sealed interface Issue {
        /** Stable across emissions, so the UI can animate an issue that goes away. */
        val key: String

        /** `true` if the issue stops the sync, `false` for a suggestion. */
        val problem: Boolean

        /** The session of the account expired; sign in again to resume the sync. */
        data class SignIn(
            val accountId: AccountId,
        ) : Issue {
            override val key: String get() = "sign_in:${accountId.id}"
            override val problem: Boolean get() = true
        }

        /** The last sync of the account failed for another reason. */
        data class SyncFailed(
            val accountId: AccountId,
            val reason: String?,
            val recovery: SyncRecovery = SyncRecovery.RETRY,
            val cause: SyncFailureCause? = null,
        ) : Issue {
            override val key: String get() = "sync_failed:${accountId.id}"
            override val problem: Boolean get() = true
        }

        /** The server rejected changes to some items of the account. */
        data class FailedItems(
            val accountId: AccountId,
            val count: Int,
        ) : Issue {
            override val key: String get() = "failed_items:${accountId.id}"
            override val problem: Boolean get() = true
        }

        /** The server rejected changes to some folders of the account. */
        data class FailedFolders(
            val accountId: AccountId,
            val count: Int,
        ) : Issue {
            override val key: String get() = "failed_folders:${accountId.id}"
            override val problem: Boolean get() = true
        }

        /** The server rejected changes to some sends of the account. */
        data class FailedSends(
            val accountId: AccountId,
            val count: Int,
        ) : Issue {
            override val key: String get() = "failed_sends:${accountId.id}"
            override val problem: Boolean get() = true
        }

        /** A newer release of the app is out. */
        data class AppUpdate(
            val update: DAppUpdate,
        ) : Issue {
            override val key: String get() = "app_update"
            override val problem: Boolean get() = false
        }

        /** A permission that sync or its alerts rely on is declined. */
        data class Permission(
            val state: PermissionState.Declined,
        ) : Issue {
            override val key: String get() = "permission:${state.permission.name}"
            override val problem: Boolean get() = false
        }
    }
}
