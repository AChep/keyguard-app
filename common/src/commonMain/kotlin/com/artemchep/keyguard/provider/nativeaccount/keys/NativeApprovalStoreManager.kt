package com.artemchep.keyguard.provider.nativeaccount.keys

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.impl.nativePasswordMutex
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken.Secret
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountTokens
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

internal class IncorrectApprovalPassword : Exception()

private const val TAG = "NativeApproval"
internal const val APPROVAL_CLEANUP = "nativeApproval"
internal val enrollingApprovals = MutableStateFlow(emptySet<String>())

internal fun Database.enqueueApprovalDeletion(
    token: NativeAccountToken,
    id: String,
) {
    nativeCleanupQueries.insert(accountId = token.id, account = token.account, kind = APPROVAL_CLEANUP, target = id)
}

internal fun Database.retireApproval(token: NativeAccountToken): NativeAccountToken {
    val id = token.approvalId ?: return token
    enqueueApprovalDeletion(token, id)
    return token.copy(approvalId = null)
}

/** Vault-scoped. Approval key operations never hold the database lock while a system dialog is visible. */
class NativeApprovalStoreManager(
    private val db: VaultDatabaseManager,
    private val people: NativeAccountPeople,
    private val wrapping: NativeKeyWrapping,
    private val confirm: ConfirmAccessByPasswordUseCase,
    private val store: NativeApprovalStore,
    private val cleanup: NativeAccountCleanup,
) {
    private val active = MutableStateFlow(true)
    private val enrollmentGeneration = MutableStateFlow(0L)

    internal fun close() {
        active.value = false
    }

    data class Status(
        val accountId: String,
        val pending: Boolean,
        val repair: Set<Secret>,
        val enabled: Boolean,
    )

    internal suspend fun status(accountId: String): Status? = db.approvalToken(accountId)?.status()

    fun statuses() = flow {
        val database = db.get().bind()
        emitAll(
            database.accountQueries.get().asFlow().map {
                db.mutate(TAG) { current ->
                    current.nativeAccountTokens().map { it.status() }
                }.bind()
            },
        )
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    fun eligible(accountId: String) = people.thisDevice(accountId).map { device ->
        device != null && !device.stopped && !device.belowMinimum
    }

    val available: Boolean get() = store.available()

    suspend fun enabled(accountId: String): Boolean = available && db.approvalToken(accountId)?.approvalId != null

    private fun Database.canSign(snapshot: NativeAccountToken): Boolean {
        if (!active.value || !snapshot.sameSigningKey(nativeAccountToken(snapshot.id))) return false
        val device = people.readThisDevice(this, snapshot.id)
        return device != null && !device.stopped && !device.belowMinimum
    }

    suspend fun authorize(
        accountId: String,
        context: LeContext,
        title: String,
        action: NativeSigningAction,
        subtitle: String? = null,
    ): NativePromptResult<NativeApproval> {
        val before = db.mutate(TAG) { database ->
            database.nativeAccountToken(accountId)?.takeIf { it.approvalId != null && database.canSign(it) }
        }.bind() ?: return NativePromptResult.Cancelled
        val id = checkNotNull(before.approvalId)
        val operation = try {
            store.authorize(context, title, subtitle, NativeBinding(id, before))
        } catch (e: InvalidNativeBinding) {
            disable(accountId, id)
            throw e
        }
        val current = operation != NativePromptResult.Cancelled && active.value
        return if (current && db.mutate(TAG) { it.canSign(before) }.bind()) {
            operation.mapApproved { unseal ->
                NativeApproval.Device(before, action, unseal, { active.value }) { disable(accountId, id) }
            }
        } else {
            NativePromptResult.Cancelled
        }
    }

    /** Pending enrollment is already on the durable deletion queue if this process dies. */
    suspend fun enroll(
        accountId: String,
        password: String,
        context: LeContext,
        title: String,
    ): Boolean = withContext(Dispatchers.Default) {
        val generation = enrollmentGeneration.value
        val snapshot = db.approvalToken(accountId) ?: return@withContext false
        if (!available) return@withContext false
        if (!confirm(password).bind()) throw IncorrectApprovalPassword()
        val id = Uuid.random().toString()
        enrollingApprovals.update { it + id }
        try {
            val ready = db.mutate(TAG) { database ->
                database.transactionWithResult {
                    if (!database.canSign(snapshot)) return@transactionWithResult false
                    database.enqueueApprovalDeletion(snapshot, id)
                    true
                }
            }.bind()
            if (!ready) return@withContext false
            val binding = NativeBinding(id, snapshot)
            val success = wrapping.openSigningSeed(snapshot, password)?.use {
                store.enroll(context, title, binding, it.secret)
            }
            success == true && activate(snapshot, id, generation)
        } finally {
            enrollingApprovals.update { it - id }
            withContext(NonCancellable) {
                runCatchingUnlessCancelled { cleanup.finish(approvalsOnly = true).bind() }
            }
        }
    }

    private suspend fun activate(
        before: NativeAccountToken,
        id: String,
        generation: Long,
    ): Boolean = db.mutate(TAG) { database ->
        database.transactionWithResult {
            if (generation != enrollmentGeneration.value || !database.canSign(before)) {
                return@transactionWithResult false
            }
            val token = checkNotNull(database.nativeAccountToken(before.id))
            val queued = database.nativeCleanupQueries.getByAccount(token.account).executeAsList()
                .single { it.kind == APPROVAL_CLEANUP && it.target == id }
            database.nativeCleanupQueries.deleteByCleanupId(queued.cleanupId)
            val active = database.retireApproval(token).copy(approvalId = id)
            database.accountQueries.insert(accountId = active.id, data = active)
            true
        }
    }.bind()

    suspend fun disable(
        accountId: String? = null,
        expected: String? = null,
    ) {
        db.mutate(TAG) { database ->
            database.transaction {
                // A setup prompt already in flight must not reactivate approvals after turning them off.
                enrollmentGeneration.update { it + 1 }
                database.nativeAccountTokens()
                    .filter { it.approvalId != null && (accountId == null || it.id == accountId) }
                    .filter { expected == null || it.approvalId == expected }
                    .forEach { token ->
                        database.accountQueries.insert(accountId = token.id, data = database.retireApproval(token))
                    }
            }
        }.bind()
        cleanup.finish(approvalsOnly = true).bind()
    }

    suspend fun repair(
        accountId: String,
        current: String,
        earlier: String,
    ): Boolean = nativePasswordMutex.withLock {
        val before = db.approvalToken(accountId) ?: return@withLock false
        if (before.pendingRewrap != null || before.repair.isEmpty() || !confirm(current).bind()) return@withLock false
        val changed = withContext(Dispatchers.Default) {
            wrapping.rewrap(before, earlier, current)
        } ?: return@withLock false
        db.mutate(TAG) { database ->
            database.transactionWithResult {
                if (database.nativeAccountToken(accountId) != before) return@transactionWithResult false
                val fixed = before.repairedWith(changed) ?: return@transactionWithResult false
                database.accountQueries.insert(accountId = accountId, data = fixed)
                true
            }
        }.bind()
    }
}

private suspend fun VaultDatabaseManager.approvalToken(accountId: String) =
    mutate(TAG) { it.nativeAccountToken(accountId) }.bind()

private fun NativeAccountToken.status() =
    NativeApprovalStoreManager.Status(id, pendingRewrap != null, repair, approvalId != null)

/** Only replace secrets that were stale and opened with the earlier password. */
private fun NativeAccountToken.repairedWith(changed: NativeAccountToken): NativeAccountToken? {
    val fixed = repair.filter { secret ->
        when (secret) {
            Secret.SigningSeed -> changed.signingSeed != signingSeed
            Secret.RecoveryCode -> changed.kitCode != kitCode
        }
    }
    if (fixed.isEmpty()) return null
    return copy(
        signingSeed = if (Secret.SigningSeed in fixed) changed.signingSeed else signingSeed,
        kitCode = if (Secret.RecoveryCode in fixed) changed.kitCode else kitCode,
        repair = repair - fixed.toSet(),
    )
}
