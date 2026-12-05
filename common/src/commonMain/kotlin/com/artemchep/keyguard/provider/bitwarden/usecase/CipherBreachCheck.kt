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
    ): List<BreachEntry> = breaches.breaches
        .mapNotNull { breach ->
            val date = breach.breachDate ?: breach.addedDate
            val domain = breach.domain?.takeIf { it.isNotBlank() }
            // We show only accounts that have leaked the sensitive data
            // in some form. For these web-sites you should change the
            // password.
            val sensitive = breach.dataClasses.any { it in sensitiveDataClass }
            if (date != null && domain != null && sensitive) {
                BreachEntry(
                    rawDomain = domain,
                    latestDate = date,
                )
            } else {
                null
            }
        }
        .groupBy { it.rawDomain }
        .map { (_, entries) -> entries.maxBy { it.latestDate } }
        .sortedByDescending { it.latestDate }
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

private class PreparedBreachCheck(
    private val cipherUrlCheck: CipherUrlCheck,
    /** The breaches, newest first. */
    private val entries: List<BreachEntry>,
) : CipherBreachCheck.Prepared {
    override fun invoke(
        cipher: DSecret,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        val revision = cipherRevisionDateOrNull(cipher, defaultMatchDetection)
            ?: return@ioEffect false
        entries
            .asSequence()
            // Only the breaches that happened after the
            // password was last changed are relevant.
            .takeWhile { entry -> entry.latestDate >= revision }
            .any { entry ->
                cipher.uris.any { uri ->
                    cipherUrlCheck.matchesOrFalse(
                        uri = uri,
                        url = entry.rawDomain,
                        defaultMatchDetection = defaultMatchDetection,
                        equivalentDomains = equivalentDomains,
                    )
                }
            }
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
