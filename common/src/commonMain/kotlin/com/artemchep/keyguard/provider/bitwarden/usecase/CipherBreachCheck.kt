package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.usecase.CipherBreachCheck
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachGroup
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * @author Artem Chepurnyi
 */
class CipherBreachCheckImpl(
    private val cipherUrlCheck: CipherUrlCheck,
) : CipherBreachCheck {
    // https://haveibeenpwned.com/api/v3/dataclasses
    private val sensitiveDataClass = setOf(
        "Passwords",
        // Other. These are not necessarily require password change, but
        // are serious enough that there might have been an unknown breach
        // that actually leaked the passwords.
        "Auth tokens",
        "Bank account numbers",
        "Biometric data",
        "Bios",
        "Chat logs",
        "Credit card CVV",
        "Credit cards",
        "Encrypted keys",
        "Historical passwords",
        "MAC addresses",
        "Payment histories",
        "Payment methods",
        "Personal health data",
        "PINs",
        "Private messages",
        "Purchases",
        "Security questions and answers",
    )

    override fun invoke(
        cipher: DSecret,
        breaches: HibpBreachGroup,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        val prepared = prepare(breaches)
            .bind()
        prepared(cipher, defaultMatchDetection, equivalentDomains)
            .bind()
    }

    override fun prepare(
        breaches: HibpBreachGroup,
    ): IO<CipherBreachCheck.Prepared> = ioEffect {
        val entries = buildSensitiveEntries(breaches)
        if (entries.isEmpty()) {
            EmptyPreparedBreachCheck
        } else {
            PreparedBreachCheck(
                cipherUrlCheck = cipherUrlCheck,
                entries = entries,
            )
        }
    }

    /**
     * Returns the latest breach of each domain, newest first.
     */
    private fun buildSensitiveEntries(
        breaches: HibpBreachGroup,
    ): List<BreachEntry> {
        val newest = mutableMapOf<String, BreachEntry>()
        for (breach in breaches.breaches) {
            val date = breach.breachDate ?: breach.addedDate
            val domain = breach.domain
            if (date == null || domain.isNullOrBlank() || breach.dataClasses.none { it in sensitiveDataClass }) continue
            val previous = newest[domain]
            if (previous == null || previous.latestDate < date) {
                newest[domain] = BreachEntry(domain, date)
            }
        }
        return newest.values.sortedByDescending { it.latestDate }
    }
}

private object EmptyPreparedBreachCheck : CipherBreachCheck.Prepared {
    private val falseIo: IO<Boolean> = ioEffect { false }

    override fun invoke(
        cipher: DSecret,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = falseIo
}

private data class BreachEntry(
    val rawDomain: String,
    val latestDate: LocalDate,
)

private const val MAX_HOST_LENGTH = 253

// Exact matching trims whitespace and one slash. It preserves case and ignores aliases.
private fun String.exactKey() = trim().removeSuffix("/")

private inline fun List<BreachEntry>.anySince(
    revision: LocalDate,
    matches: (BreachEntry) -> Boolean,
): Boolean {
    for (entry in this) {
        if (entry.latestDate < revision) break
        if (matches(entry)) return true
    }
    return false
}

private class PreparedBreachCheck(
    private val cipherUrlCheck: CipherUrlCheck,
    /** The breaches, newest first. */
    private val entries: List<BreachEntry>,
) : CipherBreachCheck.Prepared {
    private val indexes = mutableMapOf<String?, BreachIndex>()
    private val mutex = Mutex()
    private val exactDates by lazy {
        // Keep the newest date when trimming merges distinct catalogue entries.
        entries.asReversed().associateBy({ it.rawDomain.exactKey() }, { it.latestDate })
    }

    override fun invoke(
        cipher: DSecret,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        val revision = cipherRevisionDateOrNull(cipher, defaultMatchDetection)
            ?: return@ioEffect false
        if (entries.first().latestDate < revision) return@ioEffect false

        if (cipherUrlCheck is CipherUrlCheckImpl && entries.size > 1 && entries[1].latestDate >= revision) {
            return@ioEffect checkIndexed(cipherUrlCheck, cipher, revision, defaultMatchDetection, equivalentDomains)
        }

        // Custom URL matchers may implement different semantics.
        entries.anySince(revision) { entry ->
            cipher.uris.any { uri ->
                cipherUrlCheck.matchesOrFalse(uri, entry.rawDomain, defaultMatchDetection, equivalentDomains)
            }
        }
    }

    private suspend fun checkIndexed(
        check: CipherUrlCheckImpl,
        cipher: DSecret,
        revision: LocalDate,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): Boolean {
        var index: BreachIndex? = null
        return cipher.uris.any { uri ->
            val mode = uri.match ?: defaultMatchDetection
            when (mode) {
                DSecret.Uri.MatchType.Never -> false
                DSecret.Uri.MatchType.Exact -> exactDates[uri.uri.exactKey()]?.let { it >= revision } == true
                else -> {
                    val current = index ?: indexFor(check, cipher.accountId, equivalentDomains).also { index = it }
                    if (mode == DSecret.Uri.MatchType.StartsWith || mode == DSecret.Uri.MatchType.RegularExpression) {
                        matchPattern(check, uri, mode, revision, current)
                    } else {
                        matchHost(check, uri, mode, revision, current)
                    }
                }
            }
        }
    }

    private suspend fun matchHost(
        check: CipherUrlCheckImpl,
        uri: DSecret.Uri,
        mode: DSecret.Uri.MatchType,
        revision: LocalDate,
        index: BreachIndex,
    ): Boolean {
        val simpleHost = check.simpleHostOf(uri.uri)
        val host = simpleHost ?: check.parsedHostForIndex(uri.uri)
        val indexableHost = host?.takeIf { it.length <= MAX_HOST_LENGTH && !it.endsWith('.') }
        if (indexableHost == null) {
            return entries.anySince(revision) {
                check.matchesOrFalse(uri, it.rawDomain, mode, index.equivalents)
            }
        }
        return index.fallback.anySince(revision) {
            check.matchesOrFalse(uri, it.rawDomain, mode, index.equivalents)
        } || index.anyTarget(indexableHost, revision) { target ->
            when {
                simpleHost == null -> check.matchesOrFalse(uri, target.host, mode, index.equivalents)
                mode == DSecret.Uri.MatchType.Domain -> runCatchingNonFatal {
                    check.matchesDomain(simpleHost, target.domain, index.equivalents) { check.domainOf(it) }
                }.getOrDefault(false)
                else -> check.matchesHost(simpleHost, target.host, target.domain, index.equivalents)
            }
        }
    }

    private inline fun BreachIndex.anyTarget(
        host: String,
        revision: LocalDate,
        matches: (BreachTarget) -> Boolean,
    ): Boolean {
        var start = 0
        do {
            for (target in byDomain[host.substring(start)].orEmpty()) {
                if (target.latestDate < revision) break
                if (matches(target)) return true
            }
            start = host.indexOf('.', start) + 1
        } while (start > 0)
        return false
    }

    private suspend fun matchPattern(
        check: CipherUrlCheckImpl,
        uri: DSecret.Uri,
        mode: DSecret.Uri.MatchType,
        revision: LocalDate,
        index: BreachIndex,
    ): Boolean {
        val predicate: (String) -> Boolean = if (mode == DSecret.Uri.MatchType.RegularExpression) {
            val pattern = runCatchingNonFatal { uri.uri.toRegex(RegexOption.IGNORE_CASE) }.getOrNull() ?: return false
            pattern::matches
        } else {
            val prefix = uri.uri.trim().removeSuffix("/")
            fun(url: String) = url.startsWith(prefix)
        }
        val variants = mutex.withLock {
            index.variants ?: entries.map { check.equivalentUrls(it.rawDomain, index.equivalents) }
                .also { index.variants = it }
        }
        var i = 0
        return entries.anySince(revision) { entry ->
            val urls = variants[i++]
            runCatchingNonFatal { urls?.any(predicate) }.getOrNull()
                ?: check.matchesOrFalse(uri, entry.rawDomain, mode, index.equivalents)
        }
    }

    private suspend fun indexFor(
        check: CipherUrlCheckImpl,
        accountId: String,
        equivalents: EquivalentDomains,
    ): BreachIndex = mutex.withLock {
        // Accounts with no aliases share a single index. A changed set of
        // equivalents must never reuse an earlier account's matches.
        val key = accountId.takeIf { equivalents.domains.isNotEmpty() }
        indexes[key]?.takeIf { key == null || it.equivalents === equivalents }
            ?: buildIndex(check, equivalents).also { indexes[key] = it }
    }

    /**
     * Both Domain and Host require a label suffix of the saved host to be the
     * breach's registrable domain or an alias. Expand aliases from the breach
     * towards the saved host, as the groups need not be symmetric. Only prune
     * obvious misses. The normal URL matcher decides every positive.
     */
    private suspend fun buildIndex(
        check: CipherUrlCheckImpl,
        equivalents: EquivalentDomains,
    ): BreachIndex {
        val byDomain = mutableMapOf<String, MutableList<BreachTarget>>()
        val fallback = mutableListOf<BreachEntry>()
        for (entry in entries) {
            // Only bare, unambiguous hosts can be used as keys for both
            // the lightweight matcher and the full URL parser.
            val host = check.simpleHostOf(entry.rawDomain)?.takeIf { it == entry.rawDomain }
            val domain = host?.let { runCatchingNonFatal { check.simpleTargetDomain(it) }.getOrNull() }
            val aliases = domain?.let { equivalents.domains[it] }
            if (host == null || domain == null || aliases?.any { check.simpleHostOf(it) != it } == true) {
                fallback += entry
                continue
            }
            val target = BreachTarget(host, domain, entry.latestDate)
            fun add(key: String) {
                byDomain.getOrPut(key) { mutableListOf() } += target
            }
            if (aliases == null) add(domain) else aliases.forEach { add(it) }
        }
        return BreachIndex(equivalents, byDomain, fallback)
    }

    private class BreachTarget(
        val host: String,
        val domain: String,
        val latestDate: LocalDate,
    )

    private class BreachIndex(
        val equivalents: EquivalentDomains,
        val byDomain: Map<String, List<BreachTarget>>,
        val fallback: List<BreachEntry>,
    ) {
        var variants: List<List<String>?>? = null
    }
}

/**
 * Checks a single pair of the cipher URI and the breach domain;
 * a pair that fails to be checked does not match.
 */
private suspend fun CipherUrlCheck.matchesOrFalse(
    uri: DSecret.Uri,
    url: String,
    defaultMatchDetection: DSecret.Uri.MatchType,
    equivalentDomains: EquivalentDomains,
): Boolean = runCatchingNonFatal {
    invoke(uri, url, defaultMatchDetection, equivalentDomains)
        .bind()
}.getOrDefault(false)

private fun cipherRevisionDateOrNull(
    cipher: DSecret,
    defaultMatchDetection: DSecret.Uri.MatchType,
): LocalDate? {
    val login = cipher.login
        ?.takeIf {
            cipher.uris.any { uri ->
                (uri.match ?: defaultMatchDetection) != DSecret.Uri.MatchType.Never
            }
        }
    return login?.let {
        (it.passwordRevisionDate ?: cipher.revisionDate)
            .toLocalDateTime(TimeZone.UTC)
            .date
    }
}
