package com.artemchep.keyguard.provider.nativeaccount.usecase

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.NativeAccountState
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.provider.nativeaccount.NATIVE_ACCOUNT_ROWS_MODEL
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeClockPass
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeUpgradeRows
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.NeedsLockedRebuild
import com.artemchep.keyguard.provider.nativeaccount.store.nativeHeapHeadroom
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Clock

/**
 * The local part of a standalone sync. Only an upgrade of an unchanged, already
 * projected copy can leave the writer lock. No transaction spans preparation.
 * Every other case uses the ordinary writer with the latest token and clock.
 */
internal class NativeModelUpgrade(
    private val db: VaultDatabaseManager,
    private val crypto: NativeAccountCrypto,
    private val clock: Clock,
    private val session: CoroutineContext = EmptyCoroutineContext,
    /** The vault's statement snapshots: with them, a sync with nothing to do loads no statements. */
    private val snapshots: NativeStatementSnapshots? = null,
) {
    private companion object {
        // Keep room for an item batch, concurrent writes and the ordered ids.
        const val MIN_HEADROOM = 32L * 1024 * 1024
        const val NONCE_BYTES = 16
        const val CHECK_INTERVAL = 128
    }

    private val primitives = Primitives(crypto)
    private val clockPass = NativeClockPass(primitives)
    private val preparing = Mutex()

    suspend fun run(token: NativeAccountToken) {
        session.ensureActive()
        if (token.type == NativeAccountToken.Type.Shareable && needsUpgrade(token.id)) {
            // Bound concurrent working sets without serialising ordinary syncs.
            preparing.withLock { upgrade(token.id) }
        } else {
            finish(token.id)
        }
    }

    private suspend fun needsUpgrade(id: String) = withContext(Dispatchers.Default) {
        val headroom = nativeHeapHeadroom() ?: return@withContext false
        if (headroom < MIN_HEADROOM) return@withContext false
        val state = db.get().bind().nativeAccountStateQueries.getByAccountId(id).executeAsOneOrNull()
        state != null && state.rowsModel != NATIVE_ACCOUNT_ROWS_MODEL
    }

    // Any failure, including cancellation at dispatch, must release our attempt
    // and escape with its original cause even if the database has since closed.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun upgrade(id: String) {
        var armed: Attempt? = null
        try {
            val attempt = db.mutate("NativeUpgrade.arm") { database ->
                database.transactionWithResult {
                    session.ensureActive()
                    arm(database, id)?.also { armed = it }
                }
            }.bind()
            val plan = attempt?.let { prepare(it) }
            finish(id, attempt, plan)
        } catch (failure: Throwable) {
            // Also covers cancellation while returning from a committed arm.
            armed?.let { attempt ->
                try {
                    withContext(NonCancellable) {
                        db.mutate("NativeUpgrade.cleanup") { database ->
                            if (database === attempt.database) attempt.release()
                        }.bind()
                    }
                } catch (cleanup: Exception) {
                    failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }

    private fun arm(
        database: Database,
        id: String,
    ): Attempt? {
        val current = database.nativeAccountToken(id) ?: return null
        val state = database.nativeAccountStateQueries.getByAccountId(id).executeAsOne()
        val limits = NativeUpgradeRows.itemLimit
        val guard = database.nativeUpgradeGuardQueries
        val eligible = current.type == NativeAccountToken.Type.Shareable &&
            state.rowsModel != NATIVE_ACCOUNT_ROWS_MODEL &&
            guard.canPrepare(
                id,
                probe = limits.last + 2L,
                minimum = limits.first + 1L,
                maximum = limits.last + 1L,
                maxBytes = NativeUpgradeRows.MAX_ID_BYTES,
            ).executeAsOne()
        return if (eligible) {
            val nonce = crypto.randomBytes(NONCE_BYTES)
            guard.arm(id, nonce)
            Attempt(database, current, state, nonce)
        } else {
            null
        }
    }

    private suspend fun prepare(attempt: Attempt) = withContext(Dispatchers.Default) {
        val store = NativeAccountStore(attempt.database, attempt.token, primitives)
        val rows = NativeAccountRows(attempt.database, store, primitives)
        var checks = 0
        try {
            rows.prepareUpgrade(clock.now()) {
                session.ensureActive()
                ensureActive()
                if (checks++ % CHECK_INTERVAL == 0 && !attempt.current()) throw NeedsLockedRebuild()
            }
        } catch (_: NeedsLockedRebuild) {
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IllegalStateException) {
            attempt.discardStaleRead(failure)
        } catch (failure: NoSuchElementException) {
            attempt.discardStaleRead(failure)
        } catch (failure: IllegalArgumentException) {
            attempt.discardStaleRead(failure)
        }
    }

    // Reads can straddle a committed change. Only discard inconsistent lookups
    // if a concurrent write actually invalidated this attempt.
    private suspend fun Attempt.discardStaleRead(failure: Exception): NativeUpgradeRows? {
        currentCoroutineContext().ensureActive()
        session.ensureActive()
        if (current()) throw failure
        return null
    }

    private suspend fun finish(
        id: String,
        attempt: Attempt? = null,
        plan: NativeUpgradeRows? = null,
    ) {
        val context = currentCoroutineContext()
        val checkActive = {
            session.ensureActive()
            context.ensureActive()
        }
        db.mutate("Sync.native") { database ->
            database.transaction {
                checkActive()
                val current = database.nativeAccountToken(id)
                val valid = attempt?.consume(database, current, plan) == true
                if (current == null) return@transaction
                val store = NativeAccountStore(database, current, primitives, shared = snapshots?.within(this))
                val rows = NativeAccountRows(database, store, primitives)
                val now = clock.now()
                when {
                    store.rowsModel() == NATIVE_ACCOUNT_ROWS_MODEL -> rows.writeMeta(now)
                    valid && plan != null -> rows.publishUpgrade(plan, now, checkActive)
                    else -> rows.rebuildAdaptive(now, ensureActive = checkActive)
                }
                clockPass.run(database, store, now)
                checkActive()
            }
        }.bind()
    }

    private class Attempt(
        val database: Database,
        val token: NativeAccountToken,
        private val before: NativeAccountState,
        private val nonce: ByteArray,
    ) {
        private val guard = database.nativeUpgradeGuardQueries

        fun current() = guard.isCurrent(token.id, nonce).executeAsOne()

        fun release() {
            guard.releaseAttempt(token.id, nonce)
        }

        fun consume(
            db: Database,
            actual: NativeAccountToken?,
            plan: NativeUpgradeRows?,
        ): Boolean {
            check(db === database)
            if (!current()) return false
            release()
            return plan != null && actual == token && unchanged()
        }

        private fun unchanged(): Boolean {
            val state = database.nativeAccountStateQueries.getByAccountId(token.id).executeAsOne()
            return state.rowsModel == before.rowsModel && state.revision == before.revision &&
                state.stateNumber == before.stateNumber && !guard.hasConflict(token.id).executeAsOne()
        }
    }
}
