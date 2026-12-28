package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSecretBroadUrlGroup
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilder
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.CipherUrlBroadCheck
import com.artemchep.keyguard.common.util.PROTOCOL_ANDROID_APP
import com.artemchep.keyguard.common.util.PROTOCOL_IOS_APP
import com.artemchep.keyguard.common.util.ensureUrlScheme
import com.artemchep.keyguard.common.util.parseHttpUrlHostOrNull
import io.ktor.http.Url
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * @author Artem Chepurnyi
 */
class CipherUrlBroadCheckImpl(
    private val tldService: TldService,
) : CipherUrlBroadCheck {
    override fun invoke(
        ciphers: List<DSecret>,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomainsBuilder: EquivalentDomainsBuilder,
    ): IO<List<DSecretBroadUrlGroup>> = ioEffect {
        val context = currentCoroutineContext()
        if (!hasDomainMatch(ciphers, defaultMatchDetection, context)) return@ioEffect emptyList()

        val domainsWithHostDetection = mutableSetOf<String>()
        for (cipher in ciphers) {
            context.ensureActive()
            for (uri in cipher.uris) {
                val domain = domainOrNull(uri, defaultMatchDetection, DSecret.Uri.MatchType.Host) ?: continue
                domainsWithHostDetection += domain
            }
        }
        // A Domain URI can only be too broad if there is a Host URI for
        // the same domain or one of its equivalents.
        if (domainsWithHostDetection.isEmpty()) return@ioEffect emptyList()

        val equivalentDomainsByAccount = mutableMapOf<String, EquivalentDomains>()
        val results = mutableListOf<DSecretBroadUrlGroup>()
        for (cipher in ciphers) {
            context.ensureActive()
            for (uri in cipher.uris) {
                val domain = domainOrNull(uri, defaultMatchDetection, DSecret.Uri.MatchType.Domain) ?: continue
                val equivalents = equivalentDomainsByAccount.getOrPut(cipher.accountId) {
                    equivalentDomainsBuilder.getAndCache(cipher.accountId)
                }
                val aliases = equivalents.domains[domain.lowercase()]
                val match = aliases?.any { it in domainsWithHostDetection } ?: (domain in domainsWithHostDetection)
                if (match) {
                    results += DSecretBroadUrlGroup(
                        value = domain + "|" + uri.uri,
                        cipher = cipher,
                    )
                }
            }
        }
        results
    }

    private fun hasDomainMatch(
        ciphers: List<DSecret>,
        defaultMatchDetection: DSecret.Uri.MatchType,
        context: CoroutineContext,
    ): Boolean = ciphers.any { cipher ->
        context.ensureActive()
        cipher.uris.any { (it.match ?: defaultMatchDetection) == DSecret.Uri.MatchType.Domain }
    }

    private suspend inline fun domainOrNull(
        uri: DSecret.Uri,
        defaultMatchDetection: DSecret.Uri.MatchType,
        required: DSecret.Uri.MatchType,
    ): String? {
        val url = uri.uri
        if ((uri.match ?: defaultMatchDetection) != required ||
            url.startsWith(PROTOCOL_ANDROID_APP) || url.startsWith(PROTOCOL_IOS_APP)
        ) return null
        return try {
            val host = parseHttpUrlHostOrNull(url, removeWww = true)
                ?: Url(ensureUrlScheme(url)).host
            tldService.getDomainName(host).bind()
        } catch (e: Throwable) {
            e.throwIfFatalOrCancellation()
            null
        }
    }
}
