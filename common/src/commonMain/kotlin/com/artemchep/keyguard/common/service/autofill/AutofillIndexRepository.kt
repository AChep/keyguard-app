package com.artemchep.keyguard.common.service.autofill

import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.database.exposed.ExposedDatabaseManager
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.dataexposed.AutofillItem
import com.artemchep.keyguard.dataexposed.DatabaseExposed
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString
import okio.ByteString.Companion.toByteString

internal data class AutofillIndexItem(
    val accountId: String,
    val cipherId: String,
    val name: String,
    val usernameHint: String?,
    val hasUsername: Boolean,
    val hasPassword: Boolean,
    val hasOtp: Boolean,
    val favorite: Boolean,
    val targets: Set<Target>,
) {
    // ByteString compares by content, including across snapshots and database reads.
    data class Target(
        val hash: ByteString,
        val signatures: String,
    )
}

/** Bump independently of SQL migrations when URI normalization or indexing rules change. */
private const val INDEX_FORMAT = 1

internal fun autofillIndexStamp(
    suffixVersion: String,
    mode: DSecret.Uri.MatchType,
) = "$INDEX_FORMAT:${mode.name}:$suffixVersion"

/** Device-local login labels for Android Autofill while the vault is locked. */
class AutofillIndexRepository(
    private val database: ExposedDatabaseManager,
    private val settings: SettingsReadWriteRepository,
) {
    val enabled = settings.getAutofillLockedSuggestions().distinctUntilChanged()

    // SQLDelight notifies synchronously after a vault transaction commits.
    // Keep only the public database here, never a vault or a session.
    private val observed = atomic<DatabaseExposed?>(null)

    private val invalidationFailed = atomic(false)
    private val toggle = Mutex()

    fun setEnabled(value: Boolean): IO<Unit> = ioEffect {
        toggle.withLock {
            if (value && enabled.first()) return@withLock
            // Close the read gate even if opening or clearing the mirror fails.
            if (!value) settings.setAutofillLockedSuggestions(false).bind()
            database.mutate("AutofillIndex.toggle") { db ->
                db.clearIndex()
                observed.value = db.takeIf { value }
                if (value) settings.setAutofillLockedSuggestions(true).bind()
            }.bind()
        }
    }

    /** Also handles interrupted opt-outs and interrupted rebuilds after a restart. */
    internal fun reconcile(stamp: String): IO<Unit> = database.mutate("AutofillIndex.reconcile") { db ->
        val active = enabled.first()
        observed.value = db.takeIf { active }
        val state = db.autofillIndexStateQueries.get().executeAsOneOrNull()
        when {
            invalidationFailed.value -> db.clearIndex()
            state == null -> if (active) db.autofillIndexStateQueries.invalidate()
            state.stamp == null -> if (db.autofillItemQueries.itemCount().executeAsOne() > 0) db.clearIndex()
            !active || state.stamp != stamp -> db.clearIndex()
        }
    }

    private fun DatabaseExposed.clearIndex() {
        transaction {
            autofillIndexStateQueries.invalidate()
            autofillItemQueries.deleteAll()
        }
        invalidationFailed.value = false
    }

    /**
     * Register before Android hands the database to writers. SQLDelight also
     * notifies these queries on a cascading account deletion. The database
     * owns the listener so the index never retains an unlocked vault.
     */
    internal fun observeChanges(
        vault: Database,
        onFailure: (Throwable) -> Unit,
    ): IO<Unit> = ioEffect {
        val listener = Query.Listener {
            runCatchingNonFatal { invalidate() }.onFailure {
                invalidationFailed.value = true
                onFailure(it)
            }
        }
        vault.cipherQueries.getCipherSnapshotKeys().addListener(listener)
        vault.profileQueries.get().addListener(listener)
        runCatchingNonFatal {
            if (enabled.first()) {
                database.mutate("AutofillIndex.observe") { db ->
                    if (enabled.first()) observed.value = db
                }.bind()
            }
        }.onFailure {
            invalidationFailed.value = true
            onFailure(it)
        }
    }

    internal fun invalidate() {
        observed.value?.autofillIndexStateQueries?.invalidate()
    }

    internal fun generations(): Flow<Long> = flow {
        val db = database.get().bind()
        val query = db.autofillIndexStateQueries.get()
        emitAll(query.asFlow().map { it.executeAsOne().generation })
    }.distinctUntilChanged()

    /** Each item carries just the targets matching this request, including all signer alternatives. */
    internal fun matching(
        targets: Collection<ByteString>,
        stamp: String,
    ): IO<List<AutofillIndexItem>> = ioEffect(Dispatchers.IO) {
        if (targets.isEmpty() || invalidationFailed.value || !enabled.first()) return@ioEffect emptyList()
        val db = database.get().bind()
        db.transactionWithResult {
            if (db.autofillIndexStateQueries.get().executeAsOneOrNull()?.stamp != stamp) {
                return@transactionWithResult emptyList()
            }
            db.autofillTargetQueries.matching(targets.map { it.toByteArray() }).executeAsList()
        }
            .groupBy { it.id }
            .values.map { rows ->
                val item = rows.first()
                AutofillIndexItem(
                    accountId = item.accountId,
                    cipherId = item.cipherId,
                    name = item.name,
                    usernameHint = item.usernameHint,
                    hasUsername = item.hasUsername,
                    hasPassword = item.hasPassword,
                    hasOtp = item.hasOtp,
                    favorite = item.favorite,
                    targets = rows.mapTo(mutableSetOf()) {
                        AutofillIndexItem.Target(it.targetHash.toByteString(), it.signatures)
                    },
                )
            }
    }

    internal fun publish(
        items: List<AutofillIndexItem>,
        stamp: String,
        generation: Long,
        previous: List<AutofillIndexItem>? = null,
        isActive: () -> Boolean = { true },
    ): IO<Boolean> = database.mutate("AutofillIndex.publish") { db ->
        if (!enabled.first() || !isActive()) return@mutate false
        db.transactionWithResult {
            val state = db.autofillIndexStateQueries
            // A vault write or an opt-out may have overtaken a slow projection.
            if (state.get().executeAsOne().generation != generation) return@transactionWithResult false
            // An off/on toggle can clear the rows even when the settings flow
            // coalesces both changes and the projection is identical.
            if (items != previous || db.autofillItemQueries.itemCount().executeAsOne() != items.size.toLong()) {
                db.autofillItemQueries.deleteAll()
                items.distinctBy { it.accountId to it.cipherId }.forEachIndexed { index, item ->
                    db.insertItem(index.toLong() + 1, item)
                }
            }
            if (!isActive()) rollback(false)
            state.publish(stamp, generation)
            true
        }
    }

    private fun DatabaseExposed.insertItem(
        id: Long,
        item: AutofillIndexItem,
    ) {
        autofillItemQueries.insert(
            AutofillItem(
                id = id,
                accountId = item.accountId,
                cipherId = item.cipherId,
                name = item.name,
                usernameHint = item.usernameHint,
                hasUsername = item.hasUsername,
                hasPassword = item.hasPassword,
                hasOtp = item.hasOtp,
                favorite = item.favorite,
            ),
        )
        item.targets.forEach { target ->
            autofillTargetQueries.insert(id, target.hash.toByteArray(), target.signatures)
        }
    }
}
