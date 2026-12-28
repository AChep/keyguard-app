package com.artemchep.keyguard.provider.nativeaccount.keys

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken.Secret
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/** What asking for a waiting kit's code answered (see [NativeWaitingKit.show]). */
sealed interface NativeKitShowAnswer {
    /**
     * The code as the format writes it on paper: 56 characters in groups of
     * four. They are the caller's, to show to the person and then wipe.
     */
    class Shown(val paper: CharArray) : NativeKitShowAnswer {
        override fun toString(): String = "Shown([redacted])"
    }

    /** The app password does not open the code: nothing is shown. */
    data object WrongPassword : NativeKitShowAnswer

    data object NeedsRepair : NativeKitShowAnswer

    data object Pending : NativeKitShowAnswer

    /** No code waits on this device: it was saved or discarded, or the device never drew one. */
    data object NoneWaits : NativeKitShowAnswer

    /** The account is not on this device, or its format is unsupported. */
    data object NoAccount : NativeKitShowAnswer
}

/**
 * The code of an account's recovery kit while it waits on the device that drew it: wrapped under
 * the app password in the account's token, as the person's signing seed is, until the person saves
 * it or discards it. Three commands, for an account of any type: whether a code [waits], [show] it
 * with the app password, and [done] with it. Once done, this device cannot show it again: a person
 * who did not save it has no kit. A code saved is kept as when, by the [clock].
 */
class NativeWaitingKit(
    private val db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    private val wrapping: NativeKeyWrapping,
    private val clock: Clock,
) {
    private val kit = RecoveryKit(Primitives(crypto))

    private companion object {
        const val TAG = "NativeWaitingKit"

        /** What the characters of a code not handed out are overwritten with. */
        const val WIPED = '\u0000'
    }

    /**
     * Whether a kit's code waits on this device for the account [accountId], by its local id, as
     * its token changes; `false` where the account is not there or its format is unsupported.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun waits(accountId: String): Flow<Boolean> = flow { emit(db.get().bind()) }
        .flatMapLatest { database ->
            database.accountQueries.getByAccountId(accountId).asFlow()
                // Under the vault's lock, as every other read of the account.
                .map { db.mutate(TAG) { it.nativeAccountToken(accountId)?.kitCode != null }.bind() }
        }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    /**
     * The waiting code of the account [accountId], opened with the app [password] outside the
     * vault's lock and written as the format writes it on paper. A wrong password shows nothing.
     * The characters are handed out only where, under the lock again after the opening, the token
     * still holds the very wrapping that was opened: a code let go, an account removed or a
     * wrapping changed meanwhile gets the answer a call made now gets. The code's bytes are wiped
     * before this returns, and the characters too unless the caller got them; then they are the
     * caller's.
     */
    suspend fun show(
        accountId: String,
        password: String,
    ): NativeKitShowAnswer {
        while (true) {
            // Null where the wrapping that was opened is no longer the token's: asked again.
            showOnce(accountId, password)?.let { return it }
        }
    }

    @Suppress("ReturnCount") // No account, no code waits, a wrong password, or overtaken.
    private suspend fun showOnce(
        accountId: String,
        password: String,
    ): NativeKitShowAnswer? {
        val token = db.mutate(TAG) { it.nativeAccountToken(accountId) }.bind() ?: return NativeKitShowAnswer.NoAccount
        val wrapped = token.kitCode ?: return NativeKitShowAnswer.NoneWaits
        if (token.pendingRewrap != null) return NativeKitShowAnswer.Pending
        if (Secret.RecoveryCode in token.repair) return NativeKitShowAnswer.NeedsRepair
        // Made on another dispatcher: kept where this call sees it, so that it is wiped unless handed out.
        var made: CharArray? = null
        var handed = false
        try {
            // Argon2id: never under the lock.
            val paper = withContext(Dispatchers.Default) {
                val opened = wrapping.open(
                    account = Id.parseHex(token.account),
                    person = Id.parseHex(token.person),
                    purpose = NativeWrapPurpose.KitCode,
                    password = password,
                    wrapped = wrapped,
                ) ?: return@withContext null
                opened.use { kit.paper(it.secret).also { made = it } }
            } ?: return NativeKitShowAnswer.WrongPassword
            val still = db.mutate(TAG) { database ->
                val current = database.nativeAccountToken(accountId)
                current?.kitCode == wrapped && current.pendingRewrap == null && Secret.RecoveryCode !in current.repair
            }.bind()
            if (!still) return null
            handed = true
            return NativeKitShowAnswer.Shown(paper)
        } finally {
            if (!handed) made?.fill(WIPED)
        }
    }

    /**
     * The person [saved] the code of the account [accountId], or discards it: the wrapped code is
     * removed from the token, and nothing can show it again. A saved code is kept as when; a
     * discarded one as none. `false` where none waited.
     */
    suspend fun done(
        accountId: String,
        saved: Boolean,
    ): Boolean {
        val now = clock.now()
        return db.mutate(TAG) { database ->
            database.transactionWithResult {
                val token = database.nativeAccountToken(accountId)?.takeIf { it.kitCode != null }
                    ?: return@transactionWithResult false
                val updated = token.copy(
                    kitCode = null,
                    repair = token.repair - Secret.RecoveryCode,
                    pendingRewrap = token.pendingRewrap?.let {
                        it.copy(kitCode = null, repair = it.repair - Secret.RecoveryCode)
                    },
                    kitSavedAt = now.takeIf { saved },
                )
                database.accountQueries.insert(accountId = token.id, data = updated)
                true
            }
        }.bind()
    }
}
