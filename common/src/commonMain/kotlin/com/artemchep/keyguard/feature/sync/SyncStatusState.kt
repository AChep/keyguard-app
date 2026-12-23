package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.service.permission.Permission
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import kotlinx.collections.immutable.ImmutableList
import kotlin.time.Instant

data class SyncStatusState(
    val status: DSyncStatus.State,
    val lastSyncTimestamp: Instant?,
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
) {
    /**
     * A problem with its single fix.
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
    )
}
