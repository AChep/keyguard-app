package com.artemchep.keyguard.provider.nativeaccount.keys

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken.Secret
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

private const val TAG = "NativeAccountRewrap"

/** Keep the snapshot even for stale secrets so a concurrent replacement aborts staging. */
class NativeAccountRewrap(
    val before: NativeAccountToken,
    val after: NativeAccountToken,
)

class NativeAccountRewraps(
    val rewraps: List<NativeAccountRewrap>,
    /** Accounts with at least one secret the old password could not open. */
    val stale: List<String>,
)

/**
 * The fingerprint and vault database commit separately. Under the password-change
 * mutex, [stage] both sets in one transaction before replacing the fingerprint.
 * [resolve] can then finish either side of an interrupted change without a password.
 */
interface NativeAccountRewrapper {
    suspend fun prepare(
        db: VaultDatabaseManager,
        oldPassword: String,
        newPassword: String,
    ): NativeAccountRewraps

    suspend fun stage(
        db: VaultDatabaseManager,
        prepared: NativeAccountRewraps,
        oldSalt: String,
        newSalt: String,
    )

    /** Read the committed fingerprint only if there is unfinished work. */
    suspend fun resolve(
        db: VaultDatabaseManager,
        committedSalt: suspend () -> String,
    )
}

fun NativeAccountRewrapper(
    wrapping: NativeKeyWrapping = NativeKeyWrapping(
        hardwareKey = NoNativeHardwareKey(),
    ),
): NativeAccountRewrapper = object : NativeAccountRewrapper {
    override suspend fun prepare(
        db: VaultDatabaseManager,
        oldPassword: String,
        newPassword: String,
    ): NativeAccountRewraps {
        val tokens = db.get().effectMap(Dispatchers.IO) { it.nativeAccountTokens() }.bind()
        return withContext(Dispatchers.Default) {
            val stale = mutableListOf<String>()
            val rewraps = tokens.map { token ->
                val after = wrapping.rewrap(token, oldPassword, newPassword) ?: token
                val repair = buildSet {
                    if (after.signingSeed == token.signingSeed) add(Secret.SigningSeed)
                    if (token.kitCode != null && after.kitCode == token.kitCode) add(Secret.RecoveryCode)
                }
                if (repair.isNotEmpty()) stale += token.id
                NativeAccountRewrap(token, after.copy(repair = repair))
            }
            NativeAccountRewraps(rewraps, stale)
        }
    }

    override suspend fun stage(
        db: VaultDatabaseManager,
        prepared: NativeAccountRewraps,
        oldSalt: String,
        newSalt: String,
    ) {
        check(oldSalt != newSalt)
        val byId = prepared.rewraps.associateBy { it.before.id }
        db.mutate(TAG) { database ->
            database.transaction {
                // Re-read every surviving account, including any installed during preparation.
                database.nativeAccountTokens().forEach { current ->
                    val change = checkNotNull(byId[current.id]) { "Native account added during password change" }
                    val updated = current.stage(change, oldSalt, newSalt)
                    if (updated != current) database.accountQueries.insert(accountId = current.id, data = updated)
                }
            }
        }.bind()
    }

    override suspend fun resolve(
        db: VaultDatabaseManager,
        committedSalt: suspend () -> String,
    ) {
        db.mutate(TAG) { database ->
            if (database.nativeAccountTokens().none { it.pendingRewrap != null }) return@mutate
            val salt = committedSalt()
            database.transaction {
                database.nativeAccountTokens().forEach { current ->
                    val pending = current.pendingRewrap ?: return@forEach
                    val updated = when (salt) {
                        pending.oldSalt -> current.copy(pendingRewrap = null)

                        pending.newSalt -> (
                            if (Secret.SigningSeed in pending.repair) {
                                database.retireApproval(current)
                            } else {
                                current
                            }
                            ).copy(
                            signingSeed = pending.signingSeed,
                            repair = pending.repair,
                            kitCode = pending.kitCode,
                            pendingRewrap = null,
                        )

                        else -> error("Unrecognized vault fingerprint during native password change")
                    }
                    database.accountQueries.insert(accountId = current.id, data = updated)
                }
            }
        }.bind()
    }
}

private fun NativeAccountToken.stage(
    change: NativeAccountRewrap,
    oldSalt: String,
    newSalt: String,
): NativeAccountToken {
    check(pendingRewrap == null && signingSeed == change.before.signingSeed)
    // A code saved or discarded during preparation stays gone.
    check(kitCode == null || kitCode == change.before.kitCode)
    val seed = change.after.signingSeed
    val code = kitCode?.let { checkNotNull(change.after.kitCode) }
    val flags = if (code == null) change.after.repair - Secret.RecoveryCode else change.after.repair
    if (seed == signingSeed && code == kitCode && flags == repair) return this
    return copy(pendingRewrap = NativeAccountToken.PendingRewrap(oldSalt, newSalt, seed, code, flags))
}
