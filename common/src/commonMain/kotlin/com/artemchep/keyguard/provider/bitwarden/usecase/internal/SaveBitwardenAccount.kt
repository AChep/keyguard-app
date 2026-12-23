package com.artemchep.keyguard.provider.bitwarden.usecase.internal

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.provider.bitwarden.usecase.commitAccountRepair
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.measure
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.premium
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.provider.bitwarden.mapper.needsSignIn
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.model.Login
import com.artemchep.keyguard.provider.bitwarden.model.PasswordResult

fun interface SaveBitwardenAccount {
    /**
     * Saves the token produced by [login]. The premium check
     * runs before [login], so a refused user does not log in first.
     */
    operator fun invoke(login: IO<BitwardenToken>, existingAccountId: String?): IO<AccountId>
}

class SaveBitwardenAccountImpl(
    private val getPurchased: GetPurchased,
    private val getAccounts: GetAccounts,
    private val queueSyncById: QueueSyncById,
    private val windowCoroutineScope: WindowCoroutineScope,
    private val logRepository: LogRepository,
    private val db: VaultDatabaseManager,
    private val markBackupAsDirty: MarkBackupAsDirty,
    private val verifyLogin: VerifyBitwardenLogin,
) : SaveBitwardenAccount {
    companion object {
        private const val TAG = "AddAccount.bitwarden"
    }

    override operator fun invoke(login: IO<BitwardenToken>, existingAccountId: String?): IO<AccountId> = ioEffect {
        val previous = existingAccountId?.let { id ->
            db.get().bind().accountQueries.getByAccountId(id).executeAsOneOrNull()?.data_ as? BitwardenToken
                ?: throw SignInConflictException()
        }
        val previousStamp = previous?.let {
            db.get().bind().profileQueries.getByAccountId(it.id).executeAsOneOrNull()?.data_?.securityStamp
        }
        val token = login.bind()
        val id = AccountId(token.id)
        if (previous == null) {
            db.mutate(TAG) { database ->
                database.accountQueries.insert(accountId = token.id, data = token)
            }.bind()
            runCatchingNonFatal { queueSyncById(id).launchIn(windowCoroutineScope) }
            runCatchingNonFatal { markBackupAsDirty().bind() }
        } else {
            val verified = verifyLogin(previous, token)
            val scheduled = db.commitAccountRepair(TAG, id, queueSyncById, markBackupAsDirty) { database ->
                database.transaction {
                    val current = database.accountQueries.getByAccountId(previous.id)
                        .executeAsOneOrNull()?.data_ as? BitwardenToken
                        ?: throw SignInConflictException()
                    val profile = database.profileQueries.getByAccountId(previous.id).executeAsOneOrNull()?.data_
                    if (!current.hasSameCredentialsAs(previous) || previousStamp != profile?.securityStamp) {
                        throw SignInConflictException()
                    }
                    val trusted = verified.requireMatches(current, profile)
                    database.profileQueries.insert(
                        accountId = current.id,
                        profileId = trusted.profileId,
                        data = trusted,
                    )
                    database.prepareVerification(current.id)
                    database.accountQueries.insert(
                        accountId = current.id,
                        data = token.copy(env = current.env, loginGeneration = current.loginGeneration + 1),
                    )
                }
            }
            if (!scheduled) logRepository.post(TAG, "Could not schedule sync after sign-in.")
        }
        id
    }
        .let { save ->
            if (existingAccountId != null) save else save.premium(
                getPurchased = getPurchased,
                predicate = AddAccountUtils.getPremiumAddAccountPredicateIo(getAccounts),
            )
        }
        // Log the time spent adding an account.
        .measure { duration, _ ->
            val message = "Added an account in $duration."
            logRepository.post(TAG, message)
        }
}

private fun BitwardenToken.hasSameCredentialsAs(expected: BitwardenToken): Boolean =
    copy(token = expected.token, env = env.copy(mutualTls = expected.env.mutualTls)) == expected

/** Fetch a full snapshot after login and preserve unrelated failures. */
private fun Database.prepareVerification(accountId: String) {
    val meta = metaQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_ ?: return
    val failure = meta.lastSyncResult as? BitwardenMeta.LastSyncResult.Failure
    val result = when {
        failure == null -> meta.lastSyncResult
        !failure.needsSignIn && failure.causeCode != SyncFailureCause.UNTRUSTED_PROFILE.code -> meta.lastSyncResult
        else -> null
    }
    metaQueries.insert(accountId = accountId, data = meta.copy(lastServerRevisionDate = null, lastSyncResult = result))
}

internal fun Base64Service.bitwardenToken(
    id: String,
    secrets: PasswordResult,
    login: Login,
    email: String,
    env: ServerEnv,
    sso: BitwardenToken.Sso? = null,
) = BitwardenToken(
    id = id,
    key = BitwardenToken.Key(
        masterKeyBase64 = encodeToString(secrets.masterKey),
        passwordKeyBase64 = encodeToString(secrets.passwordKey),
        encryptionKeyBase64 = encodeToString(secrets.encryptionKey),
        macKeyBase64 = encodeToString(secrets.macKey),
    ),
    token = BitwardenToken.Token(
        refreshToken = login.refreshToken,
        accessToken = login.accessToken,
        expirationDate = login.accessTokenExpiryDate,
    ),
    user = BitwardenToken.User(
        email = email,
    ),
    env = BitwardenToken.Environment.of(
        model = env,
    ),
    sso = sso,
)
