package com.artemchep.keyguard.provider.bitwarden.usecase.util

import arrow.optics.dsl.notNull
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.shared
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.login
import com.artemchep.keyguard.data.bitwarden.Cipher
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/**
 * @author Artem Chepurnyi
 */
class ModifyCipherById(
    private val modifyDatabase: ModifyDatabase,
) {
    companion object {
        private const val TAG = "ModifyCipherById.bitwarden"
    }

    operator fun invoke(
        cipherIds: Set<String>,
        checkIfStub: Boolean = true,
        checkIfChanged: Boolean = true,
        updateRevisionDate: Boolean = true,
        transform: suspend CipherModifyScope.(Cipher) -> Cipher,
    ): IO<Set<String>> = modifyDatabase { database ->
        val accountHasPremiumMap = mutableMapOf<String, IO<Boolean>>()
        val accountHasPremiumMapLock = SynchronizedObject()

        val dao = database.cipherQueries
        val now = Clock.System.now()
        val models = dao
            .get()
            .executeAsList()
            .filter {
                it.cipherId in cipherIds
            }
            .mapNotNull { model ->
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
                )
                var new = model
                new = scope.transform(new)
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
        if (models.isEmpty()) {
            return@modifyDatabase ModifyDatabase.Result(
                changedAccountIds = emptySet(),
                value = emptySet(),
            )
        }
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
        }

        val changedAccountIds = models
            .map { AccountId(it.accountId) }
            .toSet()
        val changedCipherIds = models
            .map { it.cipherId }
            .toSet()
        ModifyDatabase.Result(
            changedAccountIds = changedAccountIds,
            value = changedCipherIds,
        )
    }

    interface CipherModifyScope {
        val iconPreview: (String) -> String?
        val hasPremium: IO<Boolean>
    }

    class CipherModifyScopeImpl(
        override val iconPreview: (String) -> String?,
        private val hasPremiumProvider: () -> IO<Boolean>,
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
