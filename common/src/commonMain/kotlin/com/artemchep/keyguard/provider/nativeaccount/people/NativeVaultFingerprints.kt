package com.artemchep.keyguard.provider.nativeaccount.people

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.VaultFingerprint
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * The fingerprint [hash] and the 30 digits derived from it in six [groups] of five ([VaultFingerprint]).
 */
data class NativeVaultFingerprint(
    val hash: String,
    val groups: List<String>,
)

/**
 * The fingerprints of native accounts' vaults, for a screen: worked out of the account's id and
 * its host's signing key, which every device of every person holds, so that all of them show
 * one. Nothing of it is stored.
 */
class NativeVaultFingerprints(
    private val db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
) {
    private val primitives = Primitives(crypto)

    private companion object {
        const val TAG = "NativeVaultFingerprints"
    }

    /**
     * The fingerprint of the account [accountId], by its local id, as the device's statements
     * change; null where the account is not there, has an unsupported format, or the device does not
     * hold its host's keys.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun fingerprint(accountId: String): Flow<NativeVaultFingerprint?> = flow { emit(db.get().bind()) }
        .flatMapLatest { database ->
            database.nativeStatementQueries.countByAccountId(accountId).asFlow()
                // Under the vault's lock, as every other read of the account.
                .map { db.mutate(TAG) { it.transactionWithResult { read(it, accountId) } }.bind() }
        }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    /** The fingerprint of the account [accountId], inside the caller's transaction; see [fingerprint]. */
    fun read(
        database: Database,
        accountId: String,
    ): NativeVaultFingerprint? {
        val store = database.nativeAccountToken(accountId)
            ?.let { NativeAccountStore(database, it, primitives) }
            ?: return null
        val host = store.account.host
        return store.personKeys(host)?.let { (signKey, _) ->
            val fingerprint = VaultFingerprint.of(primitives, host, signKey)
            NativeVaultFingerprint(
                hash = fingerprint.hash.toString(),
                groups = fingerprint.groups,
            )
        }
    }
}
