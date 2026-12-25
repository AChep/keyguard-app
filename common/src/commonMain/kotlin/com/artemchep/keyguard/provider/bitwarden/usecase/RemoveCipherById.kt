package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.exception.NativePurgeRefusedException
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.RemoveCipherById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken.Secret
import com.artemchep.keyguard.core.store.bitwarden.deleted
import com.artemchep.keyguard.core.store.bitwarden.service
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherParts
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyCipherById
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.nativeItemsByAccount
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_password_finishing
import com.artemchep.keyguard.res.native_password_repair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/**
 * @author Artem Chepurnyi
 */
class RemoveCipherByIdImpl(
    private val modifyCipherById: ModifyCipherById,
    private val nativeHost: NativeHostStatements,
    private val db: VaultDatabaseManager,
) : RemoveCipherById {
    override val signedPurge: RemoveCipherById.Approvals = object : RemoveCipherById.Approvals {
        override val manager get() = nativeHost.approvals

        override fun singleAccount(ids: Set<String>): IO<String?> =
            nativeItemsByAccount(ids).map { it.keys.singleOrNull() }

        override fun purgeApproved(reads: Map<String, Long>, approval: NativeApproval): IO<Unit> =
            performPurge(reads, approval)
    }

    companion object {
        private const val TAG = "RemoveCipherById.bitwarden"
    }

    override fun invoke(
        cipherIds: Set<String>,
    ): IO<Unit> = performRemoveCipher(
        cipherIds = cipherIds,
    ).map { Unit }

    override fun nativeOf(
        cipherIds: Set<String>,
    ): IO<Set<String>> = modifyCipherById.nativeCipherIds(cipherIds)

    override fun purge(
        reads: Map<String, Long>,
        password: String,
    ): IO<Unit> = performPurge(reads, NativeApproval.Password(password))

    private fun performPurge(
        reads: Map<String, Long>,
        approval: NativeApproval,
    ): IO<Unit> = ioEffect {
        val byAccount = nativeItemsByAccount(reads.keys).bind()
        if (approval is NativeApproval.Device && byAccount.size != 1) throw NativeItemChangedException()
        // A row that went since the screen read it: nothing is deleted.
        if (byAccount.values.sumOf { it.size } != reads.size) throw NativeItemChangedException()
        // Every account's rows are checked before any account signs: a row of one written
        // since deletes nothing of another. Each purge below still checks its own.
        if (!areCurrent(reads).bind()) throw NativeItemChangedException()
        byAccount.forEach { (accountId, ids) ->
            // Each signs a purge of its own: an account the password does
            // not open stops the rest, and deletes nothing of its own.
            val rows = ids.map { NativeRead(NativeRowKind.Cipher, it, reads.getValue(it)) }
            when (val answer = nativeHost.purgeApproved(accountId, rows, approval).bind()) {
                is NativeHostAnswer.Signed -> Unit
                NativeHostAnswer.WrongPassword -> throw PasswordMismatchException()
                NativeHostAnswer.NoAccount -> throw NativeSaveRefusedException(NativeRefusal.NoAccount)
                is NativeHostAnswer.Changed -> throw NativeItemChangedException()
                // Even a refusal without a reason must stop the rest of the selection.
                is NativeHostAnswer.Refused,
                NativeHostAnswer.PlanChanged,
                NativeHostAnswer.CutsItself,
                -> throw NativePurgeRefusedException()
            }
        }
    }

    /** Whether each row of [reads] is there, under the lock, with the revision it was read at. */
    private fun areCurrent(
        reads: Map<String, Long>,
    ): IO<Boolean> = db.mutate(TAG) { database ->
        reads.all { (cipherId, revision) ->
            database.cipherQueries.getRevisionByCipherId(cipherId).executeAsOneOrNull() == revision
        }
    }

    /** The items of [cipherIds] that are of a native account, by their account. */
    private fun nativeItemsByAccount(
        cipherIds: Set<String>,
    ): IO<Map<String, List<String>>> = db
        .get()
        .effectMap(Dispatchers.IO) { database ->
            // Check all accounts before prompting, then again before the first one signs.
            database.nativeItemsByAccount(cipherIds) { token ->
                when {
                    token.pendingRewrap != null ->
                        throw NativePurgeRefusedException(Res.string.native_password_finishing.wrap())
                    Secret.SigningSeed in token.repair ->
                        throw NativePurgeRefusedException(Res.string.native_password_repair.wrap())
                }
            }
        }

    private fun performRemoveCipher(
        cipherIds: Set<String>,
    ) = modifyCipherById(
        cipherIds = cipherIds,
        // A native row is never marked: deleting it for good is the host's purge.
        parts = CipherParts.None,
        checkIfStub = false, // we want to be able to delete failed items
    ) { model ->
        var new = model
        new = new.copy(
            data_ = BitwardenCipher.service.deleted.set(new.data_, true),
        )
        new
    }
}
