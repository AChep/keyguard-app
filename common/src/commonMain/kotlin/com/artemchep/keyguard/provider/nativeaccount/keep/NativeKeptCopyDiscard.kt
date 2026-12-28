package com.artemchep.keyguard.provider.nativeaccount.keep

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlin.time.Clock

/**
 * Discards the kept copy of one collection on this device: every copy the device fixed of it, at
 * once, under the vault's lock and in one transaction, with the rows they have and what only they
 * held, as `keep.discard` answers; then the rows are rebuilt. The files of the blobs that went
 * are deleted after it, each by its name (`NativeBlobStore.deleteFreed`): the transaction wrote
 * them into `nativeCleanup`, and one that is open then stays there until a later sweep deletes
 * it. It runs no sweep, so no other file goes. It asks for no password, signs nothing, and
 * nothing of it is handed to another device: each device discards its own.
 */
class NativeKeptCopyDiscard(
    private val db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    private val clock: Clock,
    private val blobs: NativeBlobStore? = null,
    /** The vault's statement snapshots, which the discard's store takes the statements from. */
    private val snapshots: NativeStatementSnapshots? = null,
) {
    companion object {
        private const val TAG = "NativeKeptCopy"
    }

    private val primitives = Primitives(crypto)

    /**
     * Discards the kept copy of [collection] of the account [accountId]: `true` where there was
     * one, `false` where the device keeps none of it, a second discard included.
     */
    operator fun invoke(
        accountId: String,
        collection: Id,
    ): IO<Boolean> = {
        val discarded = db.mutate(TAG) { database ->
            database.transactionWithResult {
                val token = database.nativeAccountToken(accountId) ?: return@transactionWithResult false
                val store = NativeAccountStore(database, token, primitives, shared = snapshots?.within(this))
                val now = clock.now()
                NativeKeptCopies(database, store).discard(collection, now)
                    ?: return@transactionWithResult false
                NativeAccountRows(database, store, primitives).rebuildAdaptive(now)
                true
            }
        }.bind()
        if (discarded) blobs?.deleteFreed(accountId)
        discarded
    }
}
