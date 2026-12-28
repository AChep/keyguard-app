package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.common.util.PROTOCOL_ANDROID_APP
import com.artemchep.keyguard.common.util.PROTOCOL_IOS_APP
import com.artemchep.keyguard.common.util.ensureUrlScheme
import com.artemchep.keyguard.common.util.parseHttpUrlHostOrNull
import io.ktor.http.DEFAULT_PORT
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * @author Artem Chepurnyi
 */
// TODO: Add special treatments for androidapp:// etc.
class CipherUrlCheckImpl(
    private val tldService: TldService,
) : CipherUrlCheck {
    private val neverMatchResult = io(false)

    override fun forRepeatedChecks(targetHost: String): CipherUrlCheck {
        val cached = cachedDomain(targetHost)
        return CipherUrlCheckImpl(object : TldService by tldService {
            override fun getDomainName(host: String) =
                if (host == targetHost) cached else tldService.getDomainName(host)
        })
    }

    // Run the first lookup in the caller's coroutine. Parallel matches wait for
    // that host only. Failure or cancellation leaves the next caller free to retry.
    private fun cachedDomain(host: String): IO<String> {
        val result = atomic<String?>(null)
        val mutex = Mutex()
        return {
            result.value ?: mutex.withLock {
                result.value ?: tldService.getDomainName(host).bind().also { result.value = it }
            }
        }
    }

    override fun invoke(
        uri: DSecret.Uri,
        url: String,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> {
        return when (uri.match ?: defaultMatchDetection) {
            DSecret.Uri.MatchType.Domain -> {
                if (requiresHostMatch(uri.uri, url)) {
                    checkUrlMatchByHost(uri.uri, url, equivalentDomains)
                } else {
                    checkUrlMatchByDomain(uri.uri, url, equivalentDomains)
                }
            }

            DSecret.Uri.MatchType.Host -> checkUrlMatchByHost(uri.uri, url, equivalentDomains)
            DSecret.Uri.MatchType.StartsWith -> checkUrlMatchByStartsWith(uri.uri, url, equivalentDomains)
            DSecret.Uri.MatchType.Exact -> checkUrlMatchByExact(uri.uri, url, equivalentDomains)
            DSecret.Uri.MatchType.RegularExpression -> {
                checkUrlMatchByRegularExpression(uri.uri, url, equivalentDomains)
            }

            DSecret.Uri.MatchType.Never -> checkUrlMatchByNever(uri.uri, url, equivalentDomains)
        }
    }

    internal fun requiresHostMatch(a: String, b: String) = isAppUri(a) || isAppUri(b)

    internal fun isAppUri(url: String) = url.startsWith(PROTOCOL_ANDROID_APP) || url.startsWith(PROTOCOL_IOS_APP)

    private fun checkUrlMatchByDomain(
        a: String,
        b: String,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        val aHost = hostOf(a)
        val bHost = hostOf(b)
        // Find the actual domain name from the host name. This
        // is quite tricky as there are quite a lot of very different
        // company owned names.
        val bDomain = tldService
            .getDomainName(bHost)
            .bind()
        matchesDomain(aHost, bDomain, equivalentDomains) { domainOf(it) }
    }

    internal inline fun matchesDomain(
        host: String,
        domain: String,
        equivalents: EquivalentDomains,
        resolveDomain: (String) -> String,
    ): Boolean {
        val normalized = host.normalizeDomainSuffixPart()
        val aliases = equivalents.domains[domain.lowercase()]
        return aliases?.any { normalized.matchesDomainSuffix(it, resolveDomain) }
            ?: normalized.matchesDomainSuffix(domain, resolveDomain)
    }

    private inline fun String.matchesDomainSuffix(
        candidate: String,
        resolveDomain: (String) -> String,
    ): Boolean {
        val domain = candidate.normalizeDomainSuffixPart()
        if (!hasDomainSuffix(domain)) return false
        // A suffix alone is insufficient. For example, github.io is itself a public
        // suffix, so a.github.io and b.github.io belong to different sites.
        return compareIgnoreCase(this, domain) || compareIgnoreCase(resolveDomain(this), domain)
    }

    private fun checkUrlMatchByHost(
        a: String,
        b: String,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        val withApp = requiresHostMatch(a, b)
        val simpleAHost = if (withApp) simpleHostForAppMatch(a) else simpleHostOf(a)
        val simpleBHost = if (withApp) simpleHostForAppMatch(b) else simpleHostOf(b)
        if (simpleAHost != null && simpleBHost != null) {
            val bDomain = tldService
                .getDomainName(simpleBHost)
                .bind()
            return@ioEffect matchesHost(simpleAHost, simpleBHost, bDomain, equivalentDomains)
        }

        val aUrl = urlOf(a)
        val bUrl = urlOf(b)

        val bDomain = tldService
            .getDomainName(bUrl.host)
            .bind()
        val bDomainEq = equivalentDomains.findEqDomains(bDomain)

        bDomainEq.any {
            val bHost = bUrl.host.replaceDomainSuffix(
                domain = bDomain,
                replacement = it,
            )

            // If the CIPHER url doesn't have a port specified, then
            // match it with any port.
            if (aUrl.specifiedPort == DEFAULT_PORT) {
                return@any compareIgnoreCase(aUrl.host, bHost)
            }
            // If the TEST url doesn't have a port specified, then
            // match it with any port. This is specifically needed
            // because on Android there's no way to pull a port number
            // from a browser.
            if (bUrl.specifiedPort == DEFAULT_PORT) {
                return@any compareIgnoreCase(aUrl.host, bHost)
            }
            compareIgnoreCase(aUrl.host, bHost) && aUrl.port == bUrl.port
        }
    }

    internal fun matchesHost(
        host: String,
        targetHost: String,
        domain: String,
        equivalents: EquivalentDomains,
    ): Boolean {
        val aliases = equivalents.domains[domain.lowercase()]
        return aliases?.any { compareIgnoreCase(host, targetHost.replaceDomainSuffix(domain, it)) }
            ?: compareIgnoreCase(host, targetHost.replaceDomainSuffix(domain, domain))
    }

    private fun checkUrlMatchByStartsWith(
        a: String,
        b: String,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        val prefix = a.trim().removeSuffix("/")
        runCatchingNonFatal {
            anyEquivalentUrl(b, equivalentDomains) { it.startsWith(prefix) }
        }.getOrElse {
            b.trim().removeSuffix("/").startsWith(prefix)
        }
    }

    private fun checkUrlMatchByExact(
        a: String,
        b: String,
        // An equivalent domain will be negated for an item that uses exact match detection.
        // For example, an item with the saved URI apple.com set to Exact will not offer autofill
        // for icloud.com despite that being a default equivalent.
        // https://bitwarden.com/help/uri-match-detection/#equivalent-domains
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        a.equalsTrimmedWithoutTrailingSlash(b)
    }

    private fun checkUrlMatchByRegularExpression(
        a: String,
        b: String,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        // URIs are mostly case-insensitive, so it makes sense
        // that regular expressions should also be case-insensitive.
        val aRegex = a.toRegex(RegexOption.IGNORE_CASE)
        runCatchingNonFatal {
            anyEquivalentUrl(b, equivalentDomains, aRegex::matches)
        }.getOrElse {
            b.matches(aRegex)
        }
    }

    private suspend inline fun anyEquivalentUrl(
        target: String,
        equivalents: EquivalentDomains,
        match: (String) -> Boolean,
    ): Boolean {
        val url = URLBuilder(target)
        val host = url.host
        val domain = domainOf(host)
        return equivalents.findEqDomains(domain).any { alias ->
            url.host = host.replaceDomainSuffix(domain, alias)
            match(url.buildString())
        }
    }

    // Expand the targets of a repeated prefix or regular expression check
    // once. A failed expansion must fall back to the per-URL matcher.
    internal suspend fun equivalentUrls(target: String, equivalents: EquivalentDomains): List<String>? =
        runCatchingNonFatal {
            buildList {
                anyEquivalentUrl(target, equivalents) { url ->
                    add(url)
                    false
                }
            }
        }.getOrNull()

    private fun checkUrlMatchByNever(
        a: String,
        b: String,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = neverMatchResult

    private fun urlOf(url: String): Url {
        val newUrl = ensureUrlScheme(url)
        return Url(newUrl)
    }

    private fun hostOf(url: String): String = simpleHostOf(url) ?: urlOf(url).host

    internal suspend fun domainOf(host: String): String = tldService.getDomainName(host).bind()

    // A non-simple saved URL (including an app link or an explicit port)
    // is parsed by the same path used for the final Host or Domain check.
    internal fun parsedHostForIndex(url: String): String? = runCatchingNonFatal {
        if (isAppUri(url)) simpleHostForAppMatch(url)?.let { return@runCatchingNonFatal it }
        val host = urlOf(url).host
        if (host.any { it > '\u007f' }) return@runCatchingNonFatal null
        host.lowercase().takeIf { simpleHostOf(it) == it }
    }.getOrNull()

    internal suspend fun simpleTargetDomain(host: String): String? {
        if (host.endsWith('.')) return null
        val domain = domainOf(host)
        // The breach index uses case-sensitive keys. Only index a literal
        // label suffix of a simple, lower-case host.
        return domain.takeIf { host.hasDomainSuffix(it) && host.endsWith(it) }
    }

    internal fun simpleHostOf(url: String): String? =
        parseHttpUrlHostOrNull(url, simpleOnly = true) ?: url.takeIf { it.isSimpleBareHost() }

    // An app link forces Host matching. Ktor validates both URLs, including
    // malformed escapes in the query. Only skip parsing for a bare host,
    // a package name or an HTTP(S) root with no path, query or fragment.
    internal fun simpleHostForAppMatch(url: String): String? {
        val host = when {
            isAppUri(url) -> url.substringAfter("://")
            url.startsWith("https://") || url.startsWith("http://") -> url.substringAfter("://").removeSuffix("/")
            else -> url
        }
        return host.takeIf { it.isSimpleBareHost() }
    }

    private fun String.isSimpleBareHost(): Boolean {
        if (isEmpty() || first() == '.' || last() == '.') return false
        var previousWasDot = false
        return all { char ->
            val valid = when (char) {
                in 'a'..'z', in '0'..'9', '-' -> true
                '.' -> !previousWasDot
                else -> false
            }
            previousWasDot = char == '.'
            valid
        }
    }

    private fun compareIgnoreCase(a: String, b: String) = a.contentEquals(b, ignoreCase = true)

    private fun String.equalsTrimmedWithoutTrailingSlash(other: String): Boolean {
        var start = 0
        while (start < length && this[start].isWhitespace()) {
            start += 1
        }
        var end = length
        while (end > start && this[end - 1].isWhitespace()) {
            end -= 1
        }
        if (end > start && this[end - 1] == '/') {
            end -= 1
        }

        var otherStart = 0
        while (otherStart < other.length && other[otherStart].isWhitespace()) {
            otherStart += 1
        }
        var otherEnd = other.length
        while (otherEnd > otherStart && other[otherEnd - 1].isWhitespace()) {
            otherEnd -= 1
        }
        if (otherEnd > otherStart && other[otherEnd - 1] == '/') {
            otherEnd -= 1
        }

        val contentLength = end - start
        if (contentLength != otherEnd - otherStart) {
            return false
        }
        repeat(contentLength) { offset ->
            if (this[start + offset] != other[otherStart + offset]) {
                return false
            }
        }
        return true
    }

    private fun String.replaceDomainSuffix(
        domain: String,
        replacement: String,
    ): String {
        val host = normalizeDomainSuffixPart()
        val normalizedDomain = domain.normalizeDomainSuffixPart()
        if (!host.hasDomainSuffix(normalizedDomain)) {
            return this
        }
        return if (replacement == normalizedDomain && host.endsWith(normalizedDomain)) {
            host
        } else {
            host.dropLast(normalizedDomain.length) + replacement
        }
    }

    private fun String.hasDomainSuffix(
        domain: String,
    ): Boolean {
        if (domain.isEmpty()) {
            return false
        }
        val prefixLength = length - domain.length
        if (prefixLength < 0) {
            return false
        }
        if (!endsWith(domain, ignoreCase = true)) {
            return false
        }
        return prefixLength == 0 || this[prefixLength - 1] == '.'
    }

    private fun String.normalizeDomainSuffixPart(): String = trim().removeSuffix(".")
}
