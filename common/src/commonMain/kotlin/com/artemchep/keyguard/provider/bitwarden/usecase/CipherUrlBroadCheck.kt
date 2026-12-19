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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * @author Artem Chepurnyi
 */
class CipherUrlBroadCheckImpl(
    private val tldService: TldService,
) : CipherUrlBroadCheck {
    companion object {
        private const val TAG = "CipherUrlBroadCheck"
    }

    override fun invoke(
        ciphers: List<DSecret>,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomainsBuilder: EquivalentDomainsBuilder,
    ): IO<List<DSecretBroadUrlGroup>> = ioEffect {
        // Collect all of the urls with the host
        // detection. The idea is that if we have a URL
        // that uses host detection, then the base domain URL
        // is likely too broad.
        val domainsWithHostDetection = mutableSetOf<String>()
        val equivalentDomainsByAccount = mutableMapOf<String, EquivalentDomains>()
        val context = currentCoroutineContext()
        ciphers.forEach { cipher ->
            context.ensureActive()
            cipher.uris.forEach uriForEach@{ uri ->
                val matchDetection = uri.match
                    ?: defaultMatchDetection
                if (matchDetection != DSecret.Uri.MatchType.Host) {
                    return@uriForEach
                }
                if (
                    uri.uri.startsWith(PROTOCOL_ANDROID_APP) ||
                    uri.uri.startsWith(PROTOCOL_IOS_APP)
                ) {
                    return@uriForEach
                }

                // Extract top level domain from the
                // given URI.
                val domain = try {
                    val host = parseHttpUrlHostOrNull(
                        url = uri.uri,
                        removeWww = true,
                    )
                        ?: Url(ensureUrlScheme(uri.uri)).host
                    tldService.getDomainName(host).bind()
                } catch (e: Throwable) {
                    e.throwIfFatalOrCancellation()
                    return@uriForEach
                }
                domainsWithHostDetection += domain
            }
        }
        return@ioEffect ciphers
            .flatMap cipherFlatMap@{ cipher ->
                context.ensureActive()
                cipher
                    .uris
                    .mapNotNull uriMap@{ uri ->
                        val matchDetection = uri.match
                            ?: defaultMatchDetection
                        if (matchDetection != DSecret.Uri.MatchType.Domain) {
                            return@uriMap null
                        }
                        if (
                            uri.uri.startsWith(PROTOCOL_ANDROID_APP) ||
                            uri.uri.startsWith(PROTOCOL_IOS_APP)
                        ) {
                            return@uriMap null
                        }

                        // Extract top level domain from the
                        // given URI.
                        val domain = try {
                            val host = parseHttpUrlHostOrNull(
                                url = uri.uri,
                                removeWww = true,
                            )
                                ?: Url(ensureUrlScheme(uri.uri)).host
                            tldService.getDomainName(host).bind()
                        } catch (e: Throwable) {
                            e.throwIfFatalOrCancellation()
                            return@uriMap null
                        }
                        val equivalentDomains = equivalentDomainsByAccount[cipher.accountId]
                            ?: equivalentDomainsBuilder
                                .getAndCache(cipher.accountId)
                                .also { equivalentDomainsByAccount[cipher.accountId] = it }
                        val domainEq = equivalentDomains.findEqDomains(domain)
                        val match = domainEq.any { d -> d in domainsWithHostDetection }
                        if (!match) {
                            return@uriMap null
                        }

                        val value = domain + "|" + uri.uri
                        DSecretBroadUrlGroup(
                            value = value,
                            cipher = cipher,
                        )
                    }
            }
    }
}
