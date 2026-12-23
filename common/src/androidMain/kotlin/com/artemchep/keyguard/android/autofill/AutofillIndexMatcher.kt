package com.artemchep.keyguard.android.autofill

import android.os.Parcelable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSecret.Uri.MatchType
import com.artemchep.keyguard.common.model.LinkInfoAndroid
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.model.ResolvedAutofillTarget
import com.artemchep.keyguard.common.service.autofill.AutofillIndexItem
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.impl.AndroidMatchTarget
import com.artemchep.keyguard.common.usecase.impl.matchesSignatures
import com.artemchep.keyguard.common.util.ensureUrlScheme
import com.artemchep.keyguard.common.util.normalizeSha256FingerprintOrNull
import com.artemchep.keyguard.common.util.parseAndroidAppPackageNameOrNull
import com.artemchep.keyguard.common.util.parseHttpUrlHostOrNull
import com.artemchep.keyguard.util.foundation.crypto.sha256
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.parcelize.Parcelize
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * A deliberately narrow subset of unlocked matching. Hashes keep raw URLs out
 * of the mirror, but a known app or site can still be looked up while locked.
 */
internal class AutofillIndexMatcher(private val tldService: TldService) {
    suspend fun items(
        ciphers: List<DSecret>,
        defaultMode: MatchType,
    ): List<AutofillIndexItem> = ciphers.mapNotNull { cipher ->
        currentCoroutineContext().ensureActive()
        val login = cipher.indexableLogin() ?: return@mapNotNull null
        val targets = cipher.uris.mapNotNullTo(mutableSetOf()) { uri ->
            val hash = targetHash(uri, defaultMode) ?: return@mapNotNullTo null
            val signatures = uri.indexedSignatures() ?: return@mapNotNullTo null
            AutofillIndexItem.Target(hash, signatures)
        }
        if (targets.isEmpty()) return@mapNotNull null
        val username = login.username?.takeUnless { it.isBlank() }
        AutofillIndexItem(
            accountId = cipher.accountId,
            cipherId = cipher.id,
            name = cipher.name,
            usernameHint = username?.takeIf { it.length > 2 }?.let { it.take(2) + "…" },
            hasUsername = username != null,
            hasPassword = !login.password.isNullOrEmpty(),
            hasOtp = login.totp != null,
            favorite = cipher.favorite,
            targets = targets,
        )
    }

    private fun DSecret.indexableLogin() = login?.takeIf {
        type == DSecret.Type.Login && !deleted && !archived &&
            (!it.username.isNullOrBlank() || !it.password.isNullOrEmpty() || it.totp != null)
    }

    private fun DSecret.Uri.indexedSignatures(): String? {
        val pins = signatures.mapNotNull { it.certFingerprintSha256.normalizeSha256FingerprintOrNull() }
            .distinct().sorted()
        // A malformed pin must never become an unpinned link.
        return pins.joinToString(",").takeIf { signatures.isEmpty() || pins.isNotEmpty() }
    }

    private suspend fun targetHash(
        uri: DSecret.Uri,
        defaultMode: MatchType,
    ): ByteString? {
        val mode = uri.match ?: defaultMode
        if (mode == MatchType.Never || mode == MatchType.RegularExpression) return null
        val saved = uri.uri.trim()
        val app = parseAndroidAppPackageNameOrNull(saved)
        return if (app != null) hash("app", app) else websiteHash(saved, mode)
    }

    private suspend fun websiteHash(
        saved: String,
        mode: MatchType,
    ): ByteString? {
        val host = parseHttpUrlHostOrNull(ensureUrlScheme(saved))?.lowercase()
        if (host.isNullOrBlank()) return null
        return when (mode) {
            MatchType.Domain -> hash("domain", tldService.getDomainName(host).bind())

            MatchType.Host -> hash("host", host)

            // Android supplies only the origin. Never broaden a path, prefix
            // or regular expression into a match on the whole host.
            MatchType.Exact, MatchType.StartsWith -> {
                val origin = saved.removeSuffix("/")
                val authority = origin.substringAfter("://", "")
                if (authority.isEmpty() || authority.any { it in "/?#@" }) null else hash("origin", origin)
            }

            MatchType.RegularExpression, MatchType.Never -> null
        }
    }

    suspend fun query(
        target: AutofillTarget,
        certificates: suspend (LinkInfoPlatform.Android) -> LinkInfoAndroid.SigningCertificates?,
    ): AutofillIndexQuery? {
        val resolved = ResolvedAutofillTarget(target)
        if (!resolved.loginRequested || !resolved.canSuggest) return null
        val website = resolved.website
        return if (website != null) {
            websiteQuery(website)
        } else {
            resolved.application?.let { app ->
                AutofillIndexQuery(
                    targets = listOf(hash("app", app.packageName)),
                    application = AndroidMatchTarget(app, appName = null, signingCertificates = certificates(app)),
                )
            }
        }
    }

    private suspend fun websiteQuery(website: LinkInfoPlatform.Web): AutofillIndexQuery? {
        val host = website.url.host.lowercase()
        if (host.isBlank() || website.url.protocol.name !in setOf("https", "http")) return null
        return AutofillIndexQuery(
            targets = listOf(
                hash("origin", website.url.toString().removeSuffix("/")),
                hash("host", host),
                hash("domain", tldService.getDomainName(host).bind()),
            ),
        )
    }

    private fun hash(
        kind: String,
        value: String,
    ): ByteString = sha256("$kind:$value".encodeToByteArray()).toByteString()
}

internal class AutofillIndexQuery(
    val targets: List<ByteString>,
    private val application: AndroidMatchTarget? = null,
) {
    private fun matchesSignatures(target: AutofillIndexItem.Target): Boolean =
        application == null || target.signatures.isEmpty() ||
            application.matchesSignatures(target.signatures.split(',').map { DSecret.Uri.Signature(it) })

    // The target list is ordered from most specific to least specific. Within
    // each group, prefer fuller forms and then favorites. Equal scores retain
    // the database's deterministic name, account and cipher order.
    fun suggestions(
        items: List<AutofillIndexItem>,
        hints: List<AutofillHint>,
    ): List<AutofillIndexItem> {
        val fields = hints.distinct()
        return items.asSequence()
            .mapNotNull { item ->
                val coverage = fields.count(item::supports)
                if (coverage == 0) return@mapNotNull null
                val priority = targets.indexOfFirst { hash ->
                    item.targets.any { it.hash == hash && matchesSignatures(it) }
                }
                if (priority < 0) return@mapNotNull null
                Candidate(item, priority, coverage)
            }
            .sortedWith(
                compareBy<Candidate> { it.priority }
                    .thenByDescending { it.coverage }
                    .thenByDescending { it.item.favorite },
            )
            .map { it.item }
            .distinctBy { it.accountId to it.cipherId }
            .take(SUGGESTIONS_MAX_COUNT)
            .toList()
    }

    private class Candidate(
        val item: AutofillIndexItem,
        val priority: Int,
        val coverage: Int,
    )
}

/** The authentication intent carries only the public selection and empty fields. */
@Parcelize
internal data class AutofillIndexSelection(
    val accountId: String,
    val cipherId: String,
    val cipherName: String,
    val usernameHint: String?,
    val structure: AutofillStructure2,
) : Parcelable {
    fun findIn(ciphers: List<DSecret>): DSecret? = ciphers.firstOrNull {
        it.accountId == accountId && it.id == cipherId && it.name == cipherName
    }
}

internal fun AutofillIndexItem.select(structure: AutofillStructure2) = AutofillIndexSelection(
    accountId = accountId,
    cipherId = cipherId,
    cipherName = name,
    usernameHint = usernameHint,
    structure = structure.copy(
        items = structure.items.filter { supports(it.hint) }.map { it.copy(value = null) },
    ),
)

private fun AutofillIndexItem.supports(hint: AutofillHint): Boolean = when (hint) {
    AutofillHint.USERNAME, AutofillHint.EMAIL_ADDRESS, AutofillHint.PHONE_NUMBER -> hasUsername
    AutofillHint.PASSWORD -> hasPassword
    AutofillHint.APP_OTP -> hasOtp
    else -> false
}
