package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.handleError
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.measure
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachGroup
import kotlinx.coroutines.flow.first

interface CipherBreachCheck : (
    DSecret,
    HibpBreachGroup,
    DSecret.Uri.MatchType,
    EquivalentDomains,
) -> IO<Boolean> {
    fun interface Prepared {
        operator fun invoke(
            cipher: DSecret,
            defaultMatchDetection: DSecret.Uri.MatchType,
            equivalentDomains: EquivalentDomains,
        ): IO<Boolean>
    }

    fun prepare(
        breaches: HibpBreachGroup,
    ): IO<Prepared> = {
        Prepared { cipher, defaultMatchDetection, equivalentDomains ->
            invoke(cipher, breaches, defaultMatchDetection, equivalentDomains)
        }
    }
}

/**
 * Returns the ids of the [ciphers] that have a login on a breached website.
 * The caller removes the ciphers that ignore the alert.
 */
suspend fun CipherBreachCheck.findBreachedCipherIds(
    ciphers: List<DSecret>,
    getBreaches: GetBreaches,
    getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
): Set<String> = newBreachedCipherFinder(
    getBreaches,
    getAutofillDefaultMatchDetection,
    equivalentDomainsBuilderFactory,
)(ciphers)

/** Reuses the catalogue and matcher across serial batches of a single scan. */
internal fun CipherBreachCheck.newBreachedCipherFinder(
    getBreaches: GetBreaches,
    getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
): suspend (List<DSecret>) -> Set<String> {
    var matcher: (suspend (DSecret) -> Boolean)? = null
    return { ciphers ->
        ioEffect {
            val candidates = ciphers.filter { it.login != null && it.uris.isNotEmpty() }
            if (candidates.isEmpty()) return@ioEffect emptySet()

            val matches = matcher ?: prepareBreachMatcher(
                getBreaches,
                getAutofillDefaultMatchDetection,
                equivalentDomainsBuilderFactory,
            ).also { matcher = it }
            candidates.filter { matches(it) }.mapTo(mutableSetOf()) { it.id }
        }
            .measure { duration, _ ->
                println("pwned accounts calculated in $duration")
            }
            .bind()
    }
}

private suspend fun CipherBreachCheck.prepareBreachMatcher(
    getBreaches: GetBreaches,
    getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
): suspend (DSecret) -> Boolean {
    val breaches = getBreaches(false)
        .handleError {
            HibpBreachGroup(emptyList())
        }
        .bind()
    if (breaches.breaches.isEmpty()) {
        return { false }
    }

    val equivalentDomainsBuilder = equivalentDomainsBuilderFactory
        .build()
    val defaultMatchDetection = getAutofillDefaultMatchDetection()
        .first()
    val preparedCheck = prepare(breaches)
        .bind()
    val equivalentDomainsByAccount = mutableMapOf<String, EquivalentDomains>()
    return { cipher ->
        val equivalentDomains = equivalentDomainsByAccount[cipher.accountId]
            ?: equivalentDomainsBuilder
                .getAndCache(cipher.accountId)
                .also { equivalentDomainsByAccount[cipher.accountId] = it }
        preparedCheck(cipher, defaultMatchDetection, equivalentDomains)
            .handleError { false }
            .bind()
    }
}
