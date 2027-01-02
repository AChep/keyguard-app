package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.service.permission.Permission
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncDevice
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlin.time.Instant

data class SyncStatusState(
    val status: DSyncStatus.State,
    val lastSyncTimestamp: Instant?,
    /** In place of [lastSyncTimestamp] if the vault has only native accounts, otherwise `null`. */
    val exchange: DSyncStatus.Exchange?,
    val problemCount: Int,
    val pendingCount: Int,
    val syncingAccountCount: Int,
    /**
     * How far a running sync got with uploading the changes, or `null` if it
     * does not upload: a sync does not tell how much it has left to download.
     */
    val upload: Upload?,
    val issues: ImmutableList<Issue>,
    val accounts: ImmutableList<Account>,
    /** Syncs every account, or `null` while a sync runs. */
    val onSyncAll: (() -> Unit)?,
    val onClose: () -> Unit,
    val waitingAccountCount: Int = 0,
    val affectedDeviceCount: Int = 0,
) {
    /**
     * A problem or suggestion with a single action.
     *
     * @property accountTitle the account the issue belongs to, if any.
     * @property count the number of failed entities, if the issue counts them.
     * @property version the version of the app update, if the issue is one.
     * @property onClick the fix, or `null` if there is nothing to do, such as
     *   an app update without a link to open.
     */
    data class Issue(
        val key: String,
        val kind: Kind,
        val problem: Boolean,
        val accountTitle: String? = null,
        val count: Int = 0,
        val reason: String? = null,
        val recovery: SyncRecovery = SyncRecovery.RETRY,
        val cause: SyncFailureCause? = null,
        val permission: Permission? = null,
        val version: String? = null,
        val onClick: (() -> Unit)?,
    ) {
        enum class Kind {
            SYNC_FAILED,
            FAILED_ITEMS,
            FAILED_FOLDERS,
            FAILED_SENDS,
            VAULT_INVITATIONS,
            PERMISSION,
            APP_UPDATE,
        }
    }

    data class Upload(
        val progress: Float,
        val uploaded: Int,
        val total: Int,
    )

    data class Account(
        val key: String,
        val type: AccountType,
        val title: String,
        val host: String,
        val status: DSyncStatus.Account.Status,
        val lastSyncTimestamp: Instant?,
        val onClick: () -> Unit,
        /** What a native account shows in place of [lastSyncTimestamp] and [host], `null` until it is read. */
        val native: Native? = null,
        val accountIcons: AccountIcons = AccountIcons(),
    )

    /**
     * What the row of a native account says of its sync.
     *
     * @property title a word or two for the side of the row while the account is up to date.
     * @property text the line under the name. If it is `null`, the line is the time since
     *   [lastExchangeAt], or the account's host without that too.
     * @property devices the account's other devices, for the list under the row. It is empty
     *   where the line says all there is to them: with fewer than two, or on a removed device.
     * @property onShowAll opens the full list, or `null` if [devices] has all of them.
     */
    data class Native(
        val title: String?,
        val text: String?,
        val lastExchangeAt: Instant?,
        val devices: ImmutableList<NativeSyncDevice> = persistentListOf(),
        val onShowAll: (() -> Unit)? = null,
        /** The account's own headline already takes these devices into account. */
        val hasDeviceIssues: Boolean = false,
    )
}
