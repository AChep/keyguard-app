package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.common.usecase.CipherUrlDuplicateCheck

/**
 * @author Artem Chepurnyi
 */
class CipherUrlDuplicateCheckImpl(
    private val cipherUrlCheck: CipherUrlCheck,
) : CipherUrlDuplicateCheck {
    companion object {
        private const val IGNORE_EQUIVALENT_DOMAINS = false
    }

    private val emptyEquivalentDomains = EquivalentDomains(
        domains = emptyMap(),
    )

    override fun prepare(
        uris: List<DSecret.Uri>,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): CipherUrlDuplicateCheck.Prepared {
        val check = cipherUrlCheck as? CipherUrlCheckImpl
        val hosts = check?.simpleHosts(uris, defaultMatchDetection)
        if (check == null || hosts == null) {
            return super.prepare(uris, defaultMatchDetection, equivalentDomains)
        }
        val equivalents = equivalentDomains.takeUnless { IGNORE_EQUIVALENT_DOMAINS } ?: emptyEquivalentDomains
        return PreparedHosts(check, uris, defaultMatchDetection, equivalents, hosts)
    }

    private class PreparedHosts(
        private val check: CipherUrlCheckImpl,
        private val uris: List<DSecret.Uri>,
        private val defaultMatchDetection: DSecret.Uri.MatchType,
        private val equivalents: EquivalentDomains,
        private val hosts: List<String>,
    ) : CipherUrlDuplicateCheck.Prepared {
        private val domains = arrayOfNulls<String>(hosts.size)

        override suspend fun invoke(a: Int, b: Int): Boolean {
            val domain = domains[b] ?: resolve(b)
            val match = uris[a].match ?: defaultMatchDetection
            return if (match == DSecret.Uri.MatchType.Domain && !check.requiresHostMatch(uris[a].uri, uris[b].uri)) {
                check.matchesDomain(hosts[a], domain, equivalents) { normalized ->
                    if (normalized == hosts[a]) domains[a] ?: resolve(a) else check.domainOf(normalized)
                }
            } else {
                check.matchesHost(hosts[a], hosts[b], domain, equivalents)
            }
        }

        private suspend fun resolve(index: Int): String =
            check.domainOf(hosts[index]).also { domains[index] = it }
    }

    private fun CipherUrlCheckImpl.simpleHosts(
        uris: List<DSecret.Uri>,
        defaultMatchDetection: DSecret.Uri.MatchType,
    ): List<String>? {
        val withApp = uris.any { isAppUri(it.uri) }
        return uris.map { uri ->
            when (uri.match ?: defaultMatchDetection) {
                DSecret.Uri.MatchType.Domain, DSecret.Uri.MatchType.Host ->
                    if (withApp) simpleHostForAppMatch(uri.uri) else simpleHostOf(uri.uri)
                else -> null
            } ?: return null
        }
    }

    override fun invoke(
        a: DSecret.Uri,
        b: DSecret.Uri,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): IO<DSecret.Uri?> {
        val aMatch = a.match ?: defaultMatchDetection
        val bMatch = b.match ?: defaultMatchDetection

        // If one of the URIs are set to never match then
        // ignore it, it can not be a duplicate.
        if (
            aMatch == DSecret.Uri.MatchType.Never ||
            bMatch == DSecret.Uri.MatchType.Never
        ) {
            return io(null)
        }

        // If both a RegEx, then the only thing we can do is
        // to check if they are equal.
        if (
            aMatch == DSecret.Uri.MatchType.RegularExpression &&
            bMatch == DSecret.Uri.MatchType.RegularExpression
        ) {
            val result = a.takeIf { it.uri == b.uri }
            return io(result)
        }

        val finalEquivalentDomains = equivalentDomains.takeUnless { IGNORE_EQUIVALENT_DOMAINS }
            ?: emptyEquivalentDomains
        return cipherUrlCheck(a, b.uri, defaultMatchDetection, finalEquivalentDomains)
            .effectMap { areMatching ->
                a.takeIf { areMatching }
            }
    }

}
