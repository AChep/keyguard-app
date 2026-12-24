package com.artemchep.keyguard.common.usecase.impl

import arrow.core.getOrElse
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.model.LinkInfoAndroid
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.model.ResolvedAutofillTarget
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.common.util.PROTOCOL_ANDROID_APP
import com.artemchep.keyguard.common.util.PROTOCOL_IOS_APP
import com.artemchep.keyguard.common.util.normalizeSha256FingerprintOrNull
import com.artemchep.keyguard.common.util.parseAndroidAppPackageNameOrNull
import com.artemchep.keyguard.feature.home.vault.search.findAlike

internal class AndroidMatchTarget(
    val link: LinkInfoPlatform.Android,
    appName: String?,
    signingCertificates: LinkInfoAndroid.SigningCertificates?,
    val allowFuzzyMatch: Boolean = false,
) {
    val hasMultipleSigners = signingCertificates?.hasMultipleSigners == true
    val fingerprints = signingCertificates?.let {
        val signers = if (hasMultipleSigners) it.current else it.history
        signers.mapNotNull(String::normalizeSha256FingerprintOrNull)
    }.orEmpty()
    val appIdTokens = if (allowFuzzyMatch) link.packageName.lowercase().split(".", "_") else emptyList()
    val appNameTokens = if (allowFuzzyMatch) appName?.lowercase()?.split(" ").orEmpty() else emptyList()
}

internal class WebsiteMatchTarget(link: LinkInfoPlatform.Web) {
    val blockUri = "${link.url.protocol.name}://${link.url.host}"
    val url = link.url.toString()
    val host = link.url.host
    val tokens = host.lowercase().split(".", "_")
}

internal sealed interface AutofillMatch {
    data object Card : AutofillMatch

    data class Login(
        val website: WebsiteMatch?,
        val application: ApplicationMatch?,
        val usernameMatched: Boolean,
    ) : AutofillMatch
}

internal data class WebsiteMatch(
    val bestUriMatch: DSecret.Uri.MatchType?,
    val relyingPartyMatched: Boolean,
    val hostSimilarity: Float,
) {
    val matched: Boolean get() = bestUriMatch != null || relyingPartyMatched || hostSimilarity > 0f
}

internal data class ApplicationMatch(
    val uriMatched: Boolean,
    val packageSimilarity: Float,
    val labelSimilarity: Float,
) {
    val matched: Boolean get() = uriMatched || packageSimilarity > 0f || labelSimilarity > 0f
}

/** Account-specific checks shared by the block rules and the saved login URIs. */
internal class AutofillUrlMatcher(
    private val cipherUrlCheck: CipherUrlCheck,
    private val defaultMatchDetection: DSecret.Uri.MatchType,
    private val equivalentDomains: EquivalentDomains,
    private val androidRequest: Boolean,
) {
    suspend fun matches(uri: DSecret.Uri, url: String): Boolean {
        val mode = uri.match ?: defaultMatchDetection
        // On Android a package name must not count as evidence for a website, or vice versa.
        if (androidRequest && (mode == DSecret.Uri.MatchType.Host || mode == DSecret.Uri.MatchType.Domain)) {
            val saved = uri.uri.trim()
            val android = saved.startsWith(PROTOCOL_ANDROID_APP, ignoreCase = true)
            if (android != url.startsWith(PROTOCOL_ANDROID_APP) ||
                saved.startsWith(PROTOCOL_IOS_APP, ignoreCase = true)
            ) {
                return false
            }
        }
        return cipherUrlCheck(uri, url, defaultMatchDetection, equivalentDomains)
            .attempt()
            .bind()
            .getOrElse { false }
    }

    suspend fun matchedMode(uri: DSecret.Uri, url: String): DSecret.Uri.MatchType? =
        if (matches(uri, url)) uri.match ?: defaultMatchDetection else null
}

/** Prepared once per account, with just the targets its rules allow. */
internal class AutofillSuggestionMatcher(
    private val target: ResolvedAutofillTarget,
    private val website: WebsiteMatchTarget?,
    private val application: AndroidMatchTarget?,
    private val urls: AutofillUrlMatcher,
) {
    private val allowFuzzyMatch = website != null || application?.allowFuzzyMatch == true
    // A username alone cannot satisfy a request requiring an explicit app link.
    private val usernameFallback = target.username != null && allowFuzzyMatch

    suspend fun match(cipher: DSecret): AutofillMatch? = when {
        target.username != null && cipher.login?.username != target.username -> null
        target.loginRequested -> matchLogin(cipher)
        target.cardRequested -> AutofillMatch.Card
        else -> null
    }

    private suspend fun matchLogin(cipher: DSecret): AutofillMatch.Login? {
        val tokens = if (allowFuzzyMatch) cipher.autofillTokens() else emptySet()
        val site = website?.matchWebsite(cipher, tokens)
        // A direct website match always takes precedence over the app fallback.
        val app = if (site?.bestUriMatch != null || site?.relyingPartyMatched == true) {
            null
        } else {
            application?.matchApplication(cipher, tokens)
        }
        if (!usernameFallback && app?.matched != true && site?.matched != true) return null
        return AutofillMatch.Login(
            website = site,
            application = app,
            usernameMatched = target.username != null,
        )
    }

    private suspend fun WebsiteMatchTarget.matchWebsite(
        cipher: DSecret,
        tokens: Set<String>,
    ): WebsiteMatch {
        var best: DSecret.Uri.MatchType? = null
        for (uri in cipher.uris) {
            val mode = urls.matchedMode(uri, url) ?: continue
            if (best == null || AutofillScorer.uriWeight(mode) > AutofillScorer.uriWeight(best)) {
                best = mode
            }
        }
        return WebsiteMatch(
            bestUriMatch = best,
            relyingPartyMatched = cipher.login?.fido2Credentials.orEmpty().any {
                isSubdomain(domain = it.rpId, request = host)
            },
            hostSimilarity = findAlike(tokens, this.tokens),
        )
    }

    private fun AndroidMatchTarget.matchApplication(
        cipher: DSecret,
        tokens: Set<String>,
    ) = ApplicationMatch(
        uriMatched = cipher.uris.any { uri ->
            uri.match != DSecret.Uri.MatchType.Never && uri.matchesAndroidApp(this)
        },
        packageSimilarity = findAlike(tokens, appIdTokens),
        labelSimilarity = findAlike(tokens, appNameTokens),
    )
}

internal fun DSecret.Uri.matchesAndroidApp(
    target: AndroidMatchTarget,
): Boolean {
    if (parseAndroidAppPackageNameOrNull(uri) != target.link.packageName) return false
    return signatures.isEmpty() || target.matchesSignatures(signatures)
}

internal fun AndroidMatchTarget.matchesSignatures(signatures: List<DSecret.Uri.Signature>): Boolean {
    if (fingerprints.isEmpty()) return false
    val stored = signatures.mapNotNullTo(mutableSetOf()) {
        it.certFingerprintSha256.normalizeSha256FingerprintOrNull()
    }
    return if (hasMultipleSigners) {
        fingerprints.all(stored::contains)
    } else {
        fingerprints.any(stored::contains)
    }
}
