package com.artemchep.keyguard.feature.qr

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.displayName
import com.artemchep.keyguard.common.service.googleauthenticator.OtpMigrationService
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.impl.ImportPlanBuilder
import com.artemchep.keyguard.common.service.imports.impl.login
import com.artemchep.keyguard.common.service.imports.mapping.ImportedItemMeta
import com.artemchep.keyguard.common.usecase.ChangeCipherTotpById
import com.artemchep.keyguard.common.usecase.CommitImportPlan
import com.artemchep.keyguard.common.usecase.CommitImportPlanRequest
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.feature.imports.otp.otpMigrationTargets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.scope.Scope
import kotlin.time.Clock

fun Scope.scanAuthenticator(
    scope: CoroutineScope,
    scan: VaultQrScan,
    fallback: String,
) = ScanAuthenticator(
    scope = scope,
    scan = scan,
    fallback = fallback,
    session = get(),
    migration = get(),
    verify = get(),
    vault = AuthenticatorVault(get(), get(), get(), get(), get(), get()),
)

enum class AuthenticatorStep { LOADING, KEYS, TARGET, CONFIRM, SAVED, FAILED }

class AuthenticatorRow internal constructor(
    val title: String,
    val detail: String,
    val suggested: Boolean = false,
    val create: Boolean = false,
    val replaces: Boolean = false,
    val reprompt: Boolean = false,
)

class AuthenticatorView internal constructor(
    val step: AuthenticatorStep,
    val title: String = "",
    val detail: String = "",
    val rows: List<AuthenticatorRow> = emptyList(),
    val partial: Boolean = false,
    val submit: (Int, String) -> Unit = { _, _ -> },
)

private class Decision(
    val index: Int,
    val password: String,
)

/** The code stays in the unlocked session. Views expose labels and single-use decisions only. */
class ScanAuthenticator internal constructor(
    scope: CoroutineScope,
    scan: VaultQrScan,
    private val fallback: String,
    private val session: GetVaultSession,
    private val migration: OtpMigrationService,
    private val verify: ConfirmAccessByPasswordUseCase,
    private val vault: AuthenticatorVault,
) {
    private val owner = session.valueOrNull as? MasterSession.Key
    private var partial = false
    private val mutable = MutableStateFlow(AuthenticatorView(AuthenticatorStep.LOADING))
    val state = mutable.asStateFlow()

    init {
        scope.launch(Dispatchers.Main.immediate) {
            val result = runCatchingUnlessCancelled {
                val keys = read(scan)
                require(keys.isNotEmpty())
                val multiple = keys.size > 1 || partial
                while (keys.isNotEmpty()) {
                    val index = if (multiple) pick(keys) else 0
                    if (save(keys[index])) keys.removeAt(index)
                }
            }
            val step = if (result.isSuccess) AuthenticatorStep.SAVED else AuthenticatorStep.FAILED
            mutable.value = AuthenticatorView(step)
        }
    }

    private fun read(scan: VaultQrScan): MutableList<ScannedKey> {
        val text = checkNotNull(scan.take())
        if (scan.action == VaultQrAction.AUTHENTICATOR) return mutableListOf(scannedKey(text))
        check(scan.action == VaultQrAction.MIGRATION)
        val batch = checkNotNull(migration.parse(text).getOrNull())
        partial = batch.batchSize > 1 || batch.unsupportedCount != 0
        return batch.entries.distinctBy { it.secret }.mapTo(mutableListOf()) {
            ScannedKey(it.issuer, it.name, it.uri)
        }
    }

    private suspend fun pick(keys: List<ScannedKey>): Int {
        val rows = keys.map { AuthenticatorRow(it.issuer ?: it.username ?: fallback, it.username.orEmpty()) }
        return prompt(AuthenticatorStep.KEYS, rows).index
    }

    private suspend fun save(key: ScannedKey): Boolean {
        val targets = vault.targets(key)
        check(targets.isNotEmpty())
        val choice = prompt(AuthenticatorStep.TARGET, targets.map { it.row }, key)
        val target = targets[choice.index]
        val decision = prompt(AuthenticatorStep.CONFIRM, listOf(target.row), key)
        if (decision.index == BACK) return false
        check(decision.index == 0)
        mutable.value = AuthenticatorView(AuthenticatorStep.LOADING)
        if (target.row.reprompt) check(verify(decision.password).bind())
        val fresh = vault.targets(key).single { it.matches(target) }
        currentCoroutineContext().ensureActive()
        check(session.valueOrNull === owner && owner?.session?.active?.value == true)
        vault.save(key, fresh, fallback)
        return true
    }

    private suspend fun prompt(
        step: AuthenticatorStep,
        rows: List<AuthenticatorRow>,
        key: ScannedKey? = null,
    ): Decision {
        val reply = CompletableDeferred<Decision>()
        mutable.value = AuthenticatorView(
            step,
            key?.issuer ?: key?.username ?: fallback,
            key?.username.orEmpty(),
            rows,
            partial,
        ) { index, password -> reply.complete(Decision(index, password)) }
        return try {
            reply.await()
        } finally {
            reply.cancel()
        }
    }

    companion object {
        const val BACK = -1
    }
}

internal class AuthenticatorTarget(
    val row: AuthenticatorRow,
    val accountId: String,
    val cipher: DSecret?,
    val collectionId: String? = null,
) {
    fun matches(other: AuthenticatorTarget): Boolean = accountId == other.accountId &&
        collectionId == other.collectionId &&
        cipher?.id == other.cipher?.id && cipher?.revisionDate == other.cipher?.revisionDate &&
        cipher?.login?.totpRaw == other.cipher?.login?.totpRaw && row.reprompt == other.row.reprompt
}

internal class AuthenticatorVault(
    private val getProfiles: GetProfiles,
    private val getCiphers: GetCiphers,
    private val getCollections: GetCollections,
    private val canWrite: GetCanWrite,
    private val commit: CommitImportPlan,
    private val write: ChangeCipherTotpById,
) {
    suspend fun targets(key: ScannedKey): List<AuthenticatorTarget> = withContext(Dispatchers.Default) {
        check(canWrite().first())
        val accounts = getProfiles().first().filterNot { it.hidden }.associate {
            it.accountId to listOf(it.displayName, it.email, it.accountHost).filter(String::isNotBlank).distinct()
                .joinToString(" · ")
        }
        val groups = getCollections().first().associateBy { it.accountId to it.id }
        val logins = getCiphers().first().otpMigrationTargets().mapNotNull { item ->
            val account = accounts[item.accountId] ?: return@mapNotNull null
            if (item.archived || item.collectionIds.any { groups[item.accountId to it]?.readOnly != false }) {
                return@mapNotNull null
            }
            val username = item.login?.username
            val row = AuthenticatorRow(
                item.name,
                listOfNotNull(username, account).joinToString(" · "),
                suggested = key.suggests(item.name, username),
                replaces = !item.login?.totpRaw.isNullOrBlank(),
                reprompt = item.reprompt,
            )
            AuthenticatorTarget(row, item.accountId, item)
        }.sortedBy { it.row.title.lowercase() }
        val (suggestions, others) = logins.partition { it.row.suggested }
        val destinations = commit.destinations(accounts.keys)
        val create = accounts.flatMap { (id, name) ->
            destinations[id]?.sorted()?.map { collection ->
                val detail = if (collection.hidden) "" else collection.name
                AuthenticatorTarget(AuthenticatorRow(name, detail, create = true), id, null, collection.id)
            } ?: listOf(AuthenticatorTarget(AuthenticatorRow(name, "", create = true), id, null))
        }
        suggestions + create + others
    }

    suspend fun save(
        key: ScannedKey,
        target: AuthenticatorTarget,
        fallback: String,
    ) {
        val item = target.cipher
        if (item != null) {
            val request = ChangeCipherTotpById.Request(item.login?.totpRaw, key.uri)
            check(item.id in write(mapOf(item.id to request)).bind())
            return
        }
        val accountId = target.accountId
        val builder = ImportPlanBuilder(ImportPlan.Source(displayName = fallback))
        builder.login(
            meta = ImportedItemMeta(now = Clock.System.now(), title = key.issuer ?: key.username ?: fallback),
            username = key.username,
            password = null,
            totp = key.uri,
        )
        val request = CommitImportPlanRequest(
            plan = builder.build(),
            accountId = AccountId(accountId),
            untitledTitle = fallback,
            attachments = null,
            collectionId = target.collectionId,
        )
        check(commit(request).bind().itemCount == 1)
    }
}

internal fun ScannedKey.suggests(
    name: String,
    login: String?,
): Boolean {
    val matchesIssuer = !issuer.isNullOrBlank() && name.contains(issuer, ignoreCase = true)
    val matchesUser = !username.isNullOrBlank() && username.equals(login, ignoreCase = true)
    return if (issuer.isNullOrBlank()) matchesUser else matchesIssuer && (username.isNullOrBlank() || matchesUser)
}
