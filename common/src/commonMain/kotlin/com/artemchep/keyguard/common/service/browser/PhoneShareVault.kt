package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.displayName
import com.artemchep.keyguard.common.model.isPasswordHidden
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.blocksFill
import com.artemchep.keyguard.feature.sharing.ShareGrant
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.SharedItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Only local keys, names and the username are used by the chooser. */
class PhoneLogin internal constructor(
    internal val ref: SharedItem,
    val title: String,
    val account: String,
    private val kind: Kind,
    internal val reprompt: Boolean,
) {
    internal enum class Kind { MATCHED, SUGGESTED, SCOPE_ONLY }

    val matches get() = kind == Kind.MATCHED
    val suggested get() = kind == Kind.SUGGESTED
    val offered get() = kind != Kind.SCOPE_ONLY
    val accountId get() = ref.account
}

internal class PhoneShareVault(
    private val profiles: GetProfiles,
    private val ciphers: GetCiphers,
    private val collections: GetCollections,
    private val matcher: BrowserLoginMatcher,
) {
    suspend fun watch(grant: ShareGrant) {
        profiles().collect { profiles ->
            grant.account?.let { id -> check(profiles.any { it.accountId == id && !it.hidden }) }
        }
    }

    /** Grant changes are serialized with review. No mutable grant is retained by the worker. */
    suspend fun choices(
        request: ShareMessage.Fill,
        grant: ShareGrant,
    ): List<PhoneLogin> {
        val candidates = permitted(grant)
        return withContext(Dispatchers.Default) {
            val page = matcher.forPage(request.page())
            if (page.blocks().any { it.blocksFill }) return@withContext emptyList()
            val accounts = profiles().first().filterNot { it.hidden }.associate { it.accountId to it.displayName }
            val groups = collections().first()
            val eligible = candidates.filter { item ->
                currentCoroutineContext().ensureActive()
                item.accountId in accounts && item.shareable(groups)
            }
            val offered = page.suggest(eligible.filter { it.hasRequestedField(request) }).items
            // The scope list is independent of the suggestion cutoff and keeps all eligible items.
            val remaining = eligible.associateByTo(linkedMapOf()) { it.ref() }
            fun option(
                item: DSecret,
                kind: PhoneLogin.Kind,
            ): PhoneLogin {
                val title = listOfNotNull(item.name, item.login?.username).joinToString(" · ")
                return PhoneLogin(item.ref(), title, accounts.getValue(item.accountId), kind, item.reprompt)
            }
            buildList(eligible.size) {
                for (result in offered) {
                    remaining.remove(result.cipher.ref())
                    val kind = if (result.matched) PhoneLogin.Kind.MATCHED else PhoneLogin.Kind.SUGGESTED
                    add(option(result.cipher, kind))
                }
                remaining.values.mapTo(this) { option(it, PhoneLogin.Kind.SCOPE_ONLY) }
            }
        }
    }

    suspend fun resolve(
        request: ShareMessage.Fill,
        grant: ShareGrant,
        login: PhoneLogin,
    ): DSecret.Login? {
        if (!login.offered || !grant.permits(login.ref)) return null
        return withContext(Dispatchers.Default) {
            val page = matcher.forPage(request.page())
            if (page.blocks().any { it.blocksFill }) return@withContext null
            if (profiles().first().none { it.accountId == login.accountId && !it.hidden }) return@withContext null
            val item = ciphers().first().singleOrNull {
                it.id == login.ref.id && it.ref() == login.ref && it.reprompt == login.reprompt
            } ?: return@withContext null
            if (!item.shareable(collections().first()) || !item.hasRequestedField(request)) return@withContext null
            val covered = if (login.matches) page.matchesUri(item) else page.matches(listOf(item)).isNotEmpty()
            item.login.takeIf { covered }
        }
    }

    private suspend fun permitted(grant: ShareGrant): List<DSecret> {
        if (grant.ended) return emptyList()
        val items = ciphers().first()
        return if (grant.account == null) items else items.filter { grant.permits(it.ref()) }
    }

    private fun DSecret.ref() = SharedItem(accountId, id, revisionDate.toString())

    private fun DSecret.shareable(groups: List<DCollection>) = type == DSecret.Type.Login &&
        canShare(groups) && (!login?.username.isNullOrEmpty() || !login?.password.isNullOrEmpty())

    private fun DSecret.hasRequestedField(request: ShareMessage.Fill) =
        (request.username && !login?.username.isNullOrEmpty()) || (request.password && !login?.password.isNullOrEmpty())
}

internal fun DSecret.canShare(groups: List<DCollection>): Boolean {
    if (deleted || archived || type == DSecret.Type.None) return false
    return !isPasswordHidden(groups) && collectionIds.all { id ->
        groups.any { it.accountId == accountId && it.id == id }
    }
}
