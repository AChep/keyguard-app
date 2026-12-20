package com.artemchep.keyguard.common.service.editor

import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A new item belongs to an account and type until it has a permanent ID. */
internal data class DraftTarget(
    val accountId: String,
    val kind: String,
    val cipherId: String? = null,
    val sendId: String? = null,
    val prefilled: Boolean = false,
) {
    val newItem get() = cipherId == null && sendId == null

    init {
        require(cipherId == null || sendId == null)
        require(!prefilled || newItem)
    }

    fun exists(db: Database): Boolean = when {
        cipherId != null -> db.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull()?.accountId == accountId
        sendId != null -> db.sendQueries.getBySendId(sendId).executeAsOneOrNull()?.accountId == accountId
        else -> db.accountQueries.getByAccountId(accountId).executeAsOneOrNull() != null
    }
}

/**
 * Local to the unlocked vault. A window can reclaim its own draft, or one from
 * an earlier session. A retired writer can never recreate a deleted draft.
 */
class EditorDraftStore(private val database: VaultDatabaseManager) {
    private val owner = Uuid.random().toString()

    internal fun prune() = database.mutate("PruneEditorDrafts") { db ->
        db.pruneDrafts(Clock.System.now())
    }

    private fun Database.pruneDrafts(now: Instant) {
        editorDraftQueries.prune(owner, (now - 1.days).toEpochMilliseconds())
    }

    internal suspend fun open(
        target: DraftTarget,
        previousId: String?,
    ): DraftLease? = database.mutate("OpenEditorDraft") { db ->
        val dao = db.editorDraftQueries
        dao.transactionWithResult {
            val now = Clock.System.now()
            db.pruneDrafts(now)
            if (!target.exists(db)) return@transactionWithResult null
            val old = when {
                // The last selected account may have changed in another window while locked.
                target.newItem && previousId != null ->
                    dao.findNewItemById(previousId, target.kind).executeAsOneOrNull()

                target.prefilled -> null

                else -> dao.findDraft(
                    target.accountId,
                    target.kind,
                    target.cipherId,
                    target.sendId,
                    previousId.orEmpty(),
                    owner,
                ).executeAsOneOrNull()
            }
            val id = old?.id ?: Uuid.random().toString()
            val lease = Uuid.random().toString()
            if (old == null) {
                dao.reserve(
                    id,
                    target.accountId,
                    target.cipherId,
                    target.sendId,
                    target.kind,
                    owner,
                    lease,
                    now.toEpochMilliseconds(),
                )
            } else {
                dao.claim(owner, lease, id)
            }
            DraftLease(database, id, lease, old?.payload, old?.updatedAt)
        }
    }()
}

internal class DraftLease(
    private val database: VaultDatabaseManager,
    val id: String,
    val token: String,
    val restored: String?,
    val updatedAt: Long?,
) {
    /** False if another editor already has a saved draft for this destination. */
    suspend fun checkpoint(
        payload: String?,
        newAccountId: String? = null,
    ): Boolean = database.mutate("SaveEditorDraft") { db ->
        val time = Clock.System.now().toEpochMilliseconds()
        val dao = db.editorDraftQueries
        if (newAccountId == null) {
            dao.checkpoint(payload, time, token)
            true
        } else {
            // A late write after save or discard is harmless.
            dao.checkpointNewItem(newAccountId, payload, time, token).value != 0L ||
                dao.hasLease(token).executeAsOneOrNull() == null
        }
    }()

    /** Clear only this editor's payload, keeping its reservation for future edits. */
    suspend fun clear() {
        database.mutate("ClearEditorDraft") { db ->
            val now = Clock.System.now().toEpochMilliseconds()
            // Fail when another editor has taken over the row.
            check(db.editorDraftQueries.checkpoint(null, now, token).value > 0L)
        }()
    }

    suspend fun discard() {
        database.mutate("DiscardEditorDraft") { db -> db.editorDraftQueries.remove(token) }()
    }

    suspend fun release() {
        database.mutate("ReleaseEditorDraft") { db -> db.editorDraftQueries.release(token) }()
    }
}
