package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeAccountChanged
import kotlin.time.Clock

/**
 * The save of a native account under the vault's lock: what the app's
 * writers call with the changes their user made. A save needs no app password: its entries
 * are signed by the device's key. After a save is committed, [changed] is told, so that the
 * account's sessions hand on what is new, also where the caller was
 * cancelled after the commit; a save inside a caller's transaction, once the caller's commits.
 * What a device works out signs nothing, and tells nobody.
 */
class NativeAccountSave(
    private val db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    private val clock: Clock,
    private val changed: NativeAccountChanged = NativeAccountChanged.None,
    /** The vault's statement snapshots, which a save and a review take the statements from. */
    snapshots: NativeStatementSnapshots? = null,
) {
    companion object {
        private const val TAG = "NativeSave"
    }

    private val primitives = Primitives(crypto)
    private val saver = NativeSaver(primitives, snapshots = snapshots)
    private val itemReads = NativeItemReads(db, primitives, snapshots)
    internal val review = NativeReview(itemReads, this)
    internal val history = NativeItemHistory(itemReads)

    /**
     * Saves [save] to the account [accountId]: saved, handed back or refused. A save that was
     * committed is told whether or not the caller was cancelled before it returned.
     */
    operator fun invoke(
        accountId: String,
        save: NativeSave,
    ): IO<NativeSaveAnswer> = {
        var saved = false
        var told = false
        try {
            db.mutate(TAG) { database ->
                saver.save(database, accountId, save, clock.now()).also { saved = it is NativeSaveAnswer.Saved }
            }().also { answer ->
                told = true
                if (answer is NativeSaveAnswer.Saved) changed.changed(accountId)
            }
        } finally {
            // Cancelled, or failed, after it committed: told all the same.
            if (saved && !told) changed.changed(accountId)
        }
    }

    /** Writes what the device worked out, signing nothing; handed back where the row was written since. */
    fun workedOut(
        accountId: String,
        workedOut: NativeWorkedOut,
    ): IO<NativeSaveAnswer> = db.mutate(TAG) { database ->
        saver.saveWorkedOut(database, accountId, workedOut)
    }

    /**
     * Saves [save] in the transaction its caller opened under the vault's lock, as
     * [NativeSaver.saveIn] does: a caller that already holds the lock, such as a command of
     * the app, calls this and not [invoke], and rolls its whole transaction back by throwing
     * where the answer is not saved.
     */
    fun inTransaction(
        database: Database,
        accountId: String,
        save: NativeSave,
    ): NativeSaveAnswer {
        if (changed === NativeAccountChanged.None) return saver.saveIn(database, accountId, save, clock.now())
        // A transaction inside the caller's: what it registers runs once the caller's commits.
        return database.transactionWithResult {
            val answer = saver.saveIn(database, accountId, save, clock.now(), this)
            if (answer is NativeSaveAnswer.Saved) afterCommit { notifyCommitted(accountId) }
            answer
        }
    }

    /** Notifies sync of a committed save, including when a query listener prevented the callback. */
    internal fun notifyCommitted(accountId: String) = changed.changed(accountId)

    /** [NativeSaver.laterParts], for a caller that already holds the lock. */
    fun laterPartsInTransaction(
        database: Database,
        accountId: String,
        cipherId: String,
    ): Map<String, String> = saver.laterParts(database, accountId, cipherId)

    /**
     * [workedOut] of each of [workedOut], for a caller that holds the lock and has just saved
     * a save of the account [accountId] in the same transaction ([inTransaction]); it rolls
     * nothing back. See [NativeSaver.saveWorkedOutAfterSave].
     */
    fun workedOutAfterSave(
        database: Database,
        accountId: String,
        workedOut: List<NativeWorkedOut>,
    ): List<NativeSaveAnswer> = saver.saveWorkedOutAfterSave(database, accountId, workedOut)
}
