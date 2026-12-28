package com.artemchep.keyguard.provider.bitwarden.usecase.util

import arrow.optics.dsl.notNull
import com.artemchep.keyguard.common.exception.NativeAccountNotSupportedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.shared
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.login
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.bitwarden.Cipher
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.nativeAccountIds
import com.artemchep.keyguard.provider.nativeaccount.save.nativeCipherIds
import com.artemchep.keyguard.provider.nativeaccount.save.requireSaved
import com.artemchep.keyguard.provider.nativeaccount.save.workedOutOf
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/**
 * Changes stored rows with a transform, under the vault's lock.
 *
 * A row of a native account is not written here: its account's save is given the row before
 * and after with the parts the caller means, and signs exactly those.
 * For such a row the modifier's own additions do not apply: a row's dates come from its
 * entries, and a missing password date is not filled in.
 *
 * @author Artem Chepurnyi
 */
class ModifyCipherById(
    private val modifyDatabase: ModifyDatabase,
    private val nativeSave: NativeAccountSave,
) {
    companion object {
        private const val TAG = "ModifyCipherById.bitwarden"
    }

    /**
     * @param parts what the call means of a row of a native account.
     * @param checkIfStub skips a row that was not decoded. A native row is never such a row,
     * so for it the switch changes nothing.
     * @param checkIfChanged skips a row the transform left as it was. For a native row it
     * always holds: an unchanged row has nothing to sign.
     * @param updateRevisionDate sets the row's revision date, and fills in a missing password
     * date. Neither applies to a native row.
     * @param reads the revision each row had where the caller decided on what a screen read
     * earlier, by cipher id. A native row whose revision is another hands the call back. A
     * caller that decides from the stored row, under the lock, gives none.
     */
    operator fun invoke(
        cipherIds: Set<String>,
        parts: CipherParts,
        checkIfStub: Boolean = true,
        checkIfChanged: Boolean = true,
        updateRevisionDate: Boolean = true,
        reads: Map<String, Long> = emptyMap(),
        transform: suspend CipherModifyScope.(Cipher) -> Cipher,
    ): IO<Set<String>> = modifyDatabase { database ->
        val accountHasPremiumMap = mutableMapOf<String, IO<Boolean>>()
        val accountHasPremiumMapLock = SynchronizedObject()

        val dao = database.cipherQueries
        val now = Clock.System.now()
        val rows = dao
            .get()
            .executeAsList()
            .filter {
                it.cipherId in cipherIds
            }
        // A native row is known by its account's token, read under the lock.
        val nativeAccountIds = database.nativeAccountIds(rows.map { it.accountId })
        val nativeModels = mutableListOf<Pair<Cipher, Cipher>>()
        val models = rows
            .mapNotNull { model ->
                val native = model.accountId in nativeAccountIds
                if (native && !parts.writesNative()) {
                    return@mapNotNull null
                }
                // If the cipher was not properly decoded, then
                // prevent it from being pushed to backend.
                val service = model.data_.service
                if (checkIfStub && !service.canEdit()) {
                    return@mapNotNull null
                }
                val scope = CipherModifyScopeImpl(
                    iconPreview = { id ->
                        database.entryIconQueries.getPreview(model.accountId, id).executeAsOneOrNull()
                    },
                    hasPremiumProvider = {
                        val accountId = model.accountId
                        synchronized(accountHasPremiumMapLock) {
                            accountHasPremiumMap.getOrPut(accountId) {
                                ioEffect(Dispatchers.IO) {
                                    val profile = database.profileQueries
                                        .getByAccountId(accountId)
                                        .executeAsOneOrNull()
                                    profile?.data_?.premium != false
                                }.shared(tag = "ModifyCipher:premium")
                            }
                        }
                    },
                    isNative = native,
                )
                var new = model
                new = scope.transform(new)
                if (native) {
                    // An unchanged native row has nothing to sign.
                    if (new != model) nativeModels += model to new
                    return@mapNotNull null
                }
                requireNotMovedIntoNative(database, model, new)
                // If the cipher was not changed, then we do not need to
                // update it in the database.
                if (checkIfChanged && new == model) {
                    return@mapNotNull null
                }

                if (updateRevisionDate) {
                    new = new.copy(data_ = new.data_.withRevisionDate(now))
                }
                new
            }
        if (models.isEmpty() && nativeModels.isEmpty()) {
            return@modifyDatabase ModifyDatabase.Result(
                changedAccountIds = emptySet(),
                value = emptySet(),
            )
        }
        // All of the call, or none: a native save that is not saved
        // throws, which rolls back the rows of every account.
        dao.transaction {
            models.forEach { cipher ->
                dao.insert(
                    cipherId = cipher.cipherId,
                    accountId = cipher.accountId,
                    folderId = cipher.folderId,
                    data = cipher.data_,
                    updatedAt = now,
                )
            }
            nativeModels
                .groupBy { (model, _) -> model.accountId }
                .forEach { (accountId, pairs) ->
                    saveNative(
                        database = database,
                        accountId = accountId,
                        pairs = pairs,
                        parts = parts as CipherParts.Of,
                        reads = reads,
                    )
                }
        }

        val changed = models + nativeModels.map { (_, new) -> new }
        val changedAccountIds = changed
            .map { AccountId(it.accountId) }
            .toSet()
        val changedCipherIds = changed
            .map { it.cipherId }
            .toSet()
        ModifyDatabase.Result(
            changedAccountIds = changedAccountIds,
            value = changedCipherIds,
        )
    }

    /** Whether a native row goes to its save: a call that means nothing of it leaves it. */
    private fun CipherParts.writesNative(): Boolean = when (this) {
        is CipherParts.Of -> true
        CipherParts.None -> false
    }

    /**
     * Moving a row here would bypass the native account's save operation. Only that
     * operation may write its rows.
     */
    private fun requireNotMovedIntoNative(
        database: Database,
        model: Cipher,
        new: Cipher,
    ) {
        if (
            new.accountId != model.accountId &&
            database.nativeAccountIds(listOf(new.accountId)).isNotEmpty()
        ) {
            throw NativeAccountNotSupportedException()
        }
    }

    /**
     * The rows of one native account of the call as one save: each row before and after with
     * the [parts] the caller means. Then what the device worked out of them, a password's
     * strength or a GPG key's metadata, is written by a save of its own that signs nothing.
     */
    private fun saveNative(
        database: Database,
        accountId: String,
        pairs: List<Pair<Cipher, Cipher>>,
        parts: CipherParts.Of,
        reads: Map<String, Long>,
    ) {
        val pointers = parts.parts.mapTo(mutableSetOf()) { it.pointer }
        val changes = pairs.flatMap { (model, new) ->
            listOfNotNull(
                NativeChange.Rows(
                    before = model.data_,
                    after = new.data_,
                    parts = pointers,
                ).takeIf { pointers.isNotEmpty() },
                NativeChange.Parts(
                    cipherId = model.cipherId,
                    parts = parts.emptied.map { NativePartChange.EmptyList(it.pointer) },
                ).takeIf { parts.emptied.isNotEmpty() },
            )
        }
        val save = NativeSave(
            changes = changes,
            reads = pairs.mapNotNull { (model, _) ->
                val revision = reads[model.cipherId] ?: return@mapNotNull null
                NativeRead(NativeRowKind.Cipher, model.cipherId, revision)
            },
        )
        val saved = nativeSave.inTransaction(database, accountId, save).requireSaved()
        nativeSave.workedOutOf(database, accountId, saved, pairs.map { (_, new) -> new.data_ })
    }

    /**
     * Of [cipherIds], those whose row is of a native account, read outside the lock: for a
     * caller that must not start what it cannot finish for such a row.
     */
    fun nativeCipherIds(
        cipherIds: Set<String>,
    ): IO<Set<String>> = modifyDatabase.read { database ->
        database.nativeCipherIds(cipherIds)
    }

    /** Of [accountIds], those of a native account, read outside the lock. */
    fun nativeAccountIds(
        accountIds: Set<String>,
    ): IO<Set<String>> = modifyDatabase.read { database ->
        database.nativeAccountIds(accountIds)
    }

    interface CipherModifyScope {
        val iconPreview: (String) -> String?
        val hasPremium: IO<Boolean>

        /** The row is of a native account: the call signs the parts it means. */
        val isNative: Boolean
    }

    class CipherModifyScopeImpl(
        override val iconPreview: (String) -> String?,
        private val hasPremiumProvider: () -> IO<Boolean>,
        override val isNative: Boolean = false,
    ) : CipherModifyScope {
        override val hasPremium: IO<Boolean>
            get() = hasPremiumProvider()
    }
}

/** Preserve the password's original date when advancing its item's revision. */
internal fun BitwardenCipher.withRevisionDate(now: Instant): BitwardenCipher =
    BitwardenCipher.login.notNull.modify(this) { login ->
        val passwordDate = login.passwordRevisionDate ?: revisionDate.takeIf {
            login.password != null || passwordHistory.isNotEmpty()
        }
        login.copy(passwordRevisionDate = passwordDate)
    }.copy(revisionDate = now)
