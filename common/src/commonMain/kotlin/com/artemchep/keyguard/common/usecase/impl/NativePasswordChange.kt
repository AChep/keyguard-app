package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.FingerprintPassword
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.vault.FingerprintReadWriteRepository
import com.artemchep.keyguard.common.service.vault.updateIfMaster
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeAccountRewrapper
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeAccountRewraps
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex

/** One local fingerprint, including during repair of a single account. */
internal val nativePasswordMutex = Mutex()

/** Coordinates the two stores under the vault's password-change mutex. */
internal class NativePasswordChange(
    private val fingerprints: FingerprintReadWriteRepository,
    private val rewrapper: NativeAccountRewrapper,
    private val warn: (String) -> Unit,
) {
    /** The master key is unchanged. Each replacement of its wrap generates a fresh salt. */
    private val FingerprintPassword.saltId get() = salt.byteArray.toHexString()

    /** A queued unlock emission may predate the change. Read the committed fingerprint if needed. */
    suspend fun recover(db: VaultDatabaseManager) {
        runCatchingUnlessCancelled {
            rewrapper.resolve(db) { checkNotNull(fingerprints.get().first()).master.saltId }
        }.onFailure { warn("Could not finish the native password change. Will retry on open.") }
    }

    /** Finish even before a KDF-only change, which also replaces the salt. */
    suspend fun resolveBeforeChange(
        db: VaultDatabaseManager,
        current: FingerprintPassword,
    ) {
        rewrapper.resolve(db) { current.saltId }
    }

    data class Result(
        val stale: Int,
        val cleanupPending: Boolean = false,
    )

    suspend fun replace(
        db: VaultDatabaseManager,
        before: FingerprintPassword,
        after: FingerprintPassword,
        prepared: NativeAccountRewraps?,
    ): Result {
        if (prepared != null) rewrapper.stage(db, prepared, before.saltId, after.saltId)
        runCatchingUnlessCancelled {
            fingerprints.updateIfMaster(before) { it.copy(master = after) }.bind()
        }.onFailure { failure ->
            // A durable write can still report failure. Only the committed fingerprint decides.
            val committed = fingerprints.get().first()?.master
            if (committed != after) {
                if (prepared != null && committed == before) recover(db)
                throw failure
            }
        }
        if (prepared == null) return Result(0)

        // A cleanup failure leaves both sets durable. The vault password has changed.
        val resolved = runCatchingUnlessCancelled { rewrapper.resolve(db) { after.saltId } }
        if (resolved.isFailure) warn("Native password change cleanup is pending. Will retry on open.")
        if (prepared.stale.isNotEmpty()) warn("Could not open all secrets of ${prepared.stale.size} native accounts.")
        return Result(prepared.stale.size, cleanupPending = resolved.isFailure)
    }
}
