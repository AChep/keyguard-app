package com.artemchep.keyguard.apple.account

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.authrequest.AuthRequestSession
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable

/**
 * The account list, account details, sync status, client certificates and access requests.
 * Reached through [KeyguardCore.accounts].
 */
class KeyguardAccountsCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val context get() = controllers.context
    private val accountsController get() = controllers.accountsController
    private val authRequestsController get() = controllers.authRequestsController

    private fun newFormDialogController() = controllers.newFormDialogController()

    // Account list / detail

    fun observeAccountList(
        onChange: (AccountListSnapshot) -> Unit,
    ): KeyguardCancellable = accountsController.observeAccountList(onChange)

    fun observeSyncStatus(
        onChange: (SyncStatusSnapshot) -> Unit,
    ): KeyguardCancellable = accountsController.observeSyncStatus(onChange)

    /** Queues a sync of one account, as the sync status popup offers it. */
    fun syncAccount(accountId: String) = accountsController.syncAccount(accountId)

    fun makeAccountClientCertificateSession(accountId: String): AccountClientCertificateSession =
        AccountClientCertificateSession(
            context, accountId,
            com.artemchep.keyguard.apple.dialog.FormDialogsSession(newFormDialogController()),
        )

    fun makeAccountDetailSession(accountId: String): AccountDetailSession =
        accountsController.makeDetailSession(accountId)

    fun invokeAccountListAction(id: String) = accountsController.invokeAccountListAction(id)

    // Access requests

    /** The pending access requests of an account. */
    fun makeAuthRequestsSession(accountId: String): AuthRequestSession =
        authRequestsController.makeListSession(accountId)

    /** One access request of an account, to confirm or deny. */
    fun makeAuthRequestSession(accountId: String, requestId: String): AuthRequestSession =
        authRequestsController.makeDetailSession(accountId, requestId)
}
