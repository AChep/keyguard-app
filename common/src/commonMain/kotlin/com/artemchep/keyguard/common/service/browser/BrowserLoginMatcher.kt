package com.artemchep.keyguard.common.service.browser

import arrow.core.getOrElse
import arrow.optics.Getter
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.service.browser.BrowserVaultOperations.Companion.MAX_SUGGESTIONS
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.BlockedUrlCheck
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetCipherLastUsed
import com.artemchep.keyguard.common.usecase.GetSuggestions
import com.artemchep.keyguard.common.usecase.GetUrlBlocks
import com.artemchep.keyguard.common.usecase.impl.AutofillUrlMatcher
import kotlinx.coroutines.flow.first
import org.koin.core.scope.Scope
import kotlin.time.Instant

internal fun Scope.browserLoginMatcher() = BrowserLoginMatcher(
    getSuggestions = get(),
    equivalentDomainsBuilderFactory = get(),
    getUrlBlocks = get(),
    blockedUrlCheck = get(),
    cipherUrlCheck = get(),
    getAutofillDefaultMatchDetection = get(),
    getCipherLastUsed = get(),
    logRepository = get(),
)

/** The caller supplies only the items this browser session may use. This class never issues a handle or grant. */
@Suppress("LongParameterList")
class BrowserLoginMatcher internal constructor(
    private val getSuggestions: GetSuggestions<Any?>,
    private val equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
    private val getUrlBlocks: GetUrlBlocks,
    private val blockedUrlCheck: BlockedUrlCheck,
    private val cipherUrlCheck: CipherUrlCheck,
    private val getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    private val getCipherLastUsed: GetCipherLastUsed,
    private val logRepository: LogRepository,
) {
    internal class Result(
        val items: List<Item>,
        val truncated: Boolean,
    )

    internal data class Item(
        val cipher: DSecret,
        val matched: Boolean,
        val lastUsed: Boolean,
    )

    internal fun forPage(page: BrowserPage) = Page(page)

    internal suspend fun lastUsed(ids: Set<String>): Map<String, Instant> =
        getCipherLastUsed(ids).attempt().bind().getOrElse { e ->
            val message = "Failed to read the last use of the logins: ${e::class.simpleName}"
            logRepository.post("BrowserLoginMatcher", message, LogLevel.WARNING)
            emptyMap()
        }

    /** Recreate after approval so both blocks and explicit URI checks see current equivalent groups. */
    internal inner class Page(private val page: BrowserPage) {
        private val domains = equivalentDomainsBuilderFactory.forRequest()

        suspend fun blocks(): List<DGlobalUrlBlock> {
            val rules = getUrlBlocks().first().filter { it.enabled }
            if (rules.isEmpty()) return emptyList()
            val default = getAutofillDefaultMatchDetection().first()
            val equivalents = domains.build().getAndCacheAll()
            val host = "${page.scheme}://${page.host}"
            val withPort = "$host:${page.url.port}"
            val origin = if (page.url.port == page.url.protocol.defaultPort) host else withPort
            val targets = setOf(host, origin, page.link.url.toString())
            // Host matching treats an omitted port as unknown. Browsers know even the default port.
            val hostTargets = listOf(withPort)
            return rules.filter { rule ->
                val mode = rule.mode.matchType ?: default
                val candidates = if (mode == DSecret.Uri.MatchType.Host) hostTargets else targets
                candidates.any { target ->
                    blockedUrlCheck(rule, target, default, equivalents).attempt().bind().getOrElse { false }
                }
            }
        }

        suspend fun matches(logins: List<DSecret>): List<DSecret> {
            if (logins.isEmpty()) return emptyList()
            val target = AutofillTarget(
                links = listOf(page.link),
                hints = listOf(AutofillHint.USERNAME, AutofillHint.PASSWORD),
                maxCount = MAX_SUGGESTIONS,
            )
            return getSuggestions(logins, Getter { it as DSecret }, target, domains).bind().filterIsInstance<DSecret>()
        }

        /** Rank first, merge passkey-only results, then apply the stable last-use order before truncation. */
        suspend fun suggest(
            logins: List<DSecret>,
            passkeys: List<DSecret> = emptyList(),
        ): Result {
            val ranked = matches(logins)
            val ids = ranked.mapTo(mutableSetOf()) { it.accountId to it.id }
            val found = ranked + passkeys.filterNot { (it.accountId to it.id) in ids }
            val used = lastUsed(found.mapTo(mutableSetOf()) { it.id })
            val listed = found.sortedByDescending { used[it.id] }.take(MAX_SUGGESTIONS)
            val matchesUri = uriMatcher()
            val items = listed.mapIndexed { index, cipher ->
                val matched = (cipher.accountId to cipher.id) in ids && matchesUri(cipher)
                Item(cipher, matched, index == 0 && cipher.id in used)
            }
            return Result(items, found.size > listed.size)
        }

        suspend fun matchesUri(cipher: DSecret): Boolean = uriMatcher()(cipher)

        /** A name or passkey can suggest a login. Only a saved URI can mark it as matched. */
        suspend fun uriMatcher(strictHttp: Boolean = true): suspend (DSecret) -> Boolean {
            val httpOnly = strictHttp && page.scheme == "http"
            val default = getAutofillDefaultMatchDetection().first()
            val url = page.link.url.toString()
            val checker = cipherUrlCheck.forRepeatedChecks(page.host)
            val accounts = mutableMapOf<String, AutofillUrlMatcher>()
            return { cipher ->
                val matcher = accounts.getOrPut(cipher.accountId) {
                    AutofillUrlMatcher(checker, default, domains.build().getAndCache(cipher.accountId), false)
                }
                cipher.uris.any { uri ->
                    (!httpOnly || uri.uri.trim().startsWith("http://", ignoreCase = true)) && matcher.matches(uri, url)
                }
            }
        }
    }
}
