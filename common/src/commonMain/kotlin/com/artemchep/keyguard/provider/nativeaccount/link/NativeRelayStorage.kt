package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox

/**
 * Turns this device's relay storage of a native account on or off
 * ([NativeAccountToken.relayStorage]). Off, the rows of what was still to be left go with it,
 * in the same transaction: nothing is left there any more, and what is already there expires
 * with the relay's lifetime. A leave under way reads the token before
 * each step (`sync.NativeMailboxLeave`), and stops. [NativeAccountLink] stops its mailbox across all leases
 * and keeps the device sessions running.
 */
class NativeRelayStorage(private val db: VaultDatabaseManager) {
    private companion object {
        const val TAG = "NativeRelayStorage"
    }

    /**
     * Sets the relay storage of the account [accountId] to [on]; `false` where there is no such
     * account in a supported format.
     */
    suspend fun set(
        accountId: String,
        on: Boolean,
    ): Boolean = db.mutate(TAG) { database ->
        database.transactionWithResult {
            val token = database.nativeAccountToken(accountId)
                ?: return@transactionWithResult false
            if (token.relayStorage != on) {
                database.accountQueries.insert(accountId = token.id, data = token.copy(relayStorage = on))
                if (!on) NativeOutbox(database, accountId).clear()
            }
            true
        }
    }.bind()
}
