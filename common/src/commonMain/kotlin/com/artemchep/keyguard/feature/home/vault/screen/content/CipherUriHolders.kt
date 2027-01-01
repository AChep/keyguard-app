package com.artemchep.keyguard.feature.home.vault.screen.content

import arrow.core.Either
import arrow.core.getOrElse
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DGlobalUrlOverride
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.model.LinkInfoLaunch
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.service.extract.LinkInfoRegistry
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeServiceInfo
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataServiceInfo
import com.artemchep.keyguard.common.service.placeholder.PlaceholderScope
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.common.service.sshagent.bookmarks.parseSshBookmark
import kotlin.time.Instant

/**
 * The websites of [cipher] with what Keyguard knows of them: the apps and
 * sites they open, and the URL overrides that apply to them.
 */
internal fun cipherUriHoldersIo(
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    services: CipherContentServices,
    now: Instant,
    cipher: DSecret,
    urlOverrides: List<DGlobalUrlOverride>,
    usage: DetailPlaceholderUsage,
) = ioEffect {
    val extractors = LinkInfoRegistry(linkInfoExtractors)
    val placeholderFactories = services.placeholderFactories
    val uriPlaceholders by lazy { placeholderFactories.create(PlaceholderScope(now, cipher)) }

    // These lookups may load their data sets. Resolve them once alongside the URI,
    // outside the finite row builder so neither can hold up unrelated fields.
    suspend fun linkInfo(uri: DSecret.Uri): List<LinkInfo> {
        val info = extractors.process(uri)
        val web = info.filterIsInstance<LinkInfoPlatform.Web>().firstOrNull() ?: return info
        val url = web.url.toString()
        return info + WebsiteActions(
            deleteMe = services.getJustDeleteMeByUrl(url).attempt().bind().getOrNull(),
            getMyData = services.getJustGetMyDataByUrl(url).attempt().bind().getOrNull(),
        )
    }

    suspend fun resolveOverrides(url: String): List<Holder.Override> {
        if (urlOverrides.isEmpty()) return emptyList()
        val placeholders by lazy { placeholderFactories.create(PlaceholderScope(now, cipher, url)) }
        return urlOverrides.mapNotNull { override ->
            if (!override.enabled || !override.regex.matches(url)) return@mapNotNull null
            val result = Either.catch {
                val command = usage.format(override.command, placeholders) ?: return@mapNotNull null
                val target = DSecret.Uri(uri = command, match = DSecret.Uri.MatchType.Exact)
                Holder.Override.Content(uri = command, info = linkInfo(target))
            }
            Holder.Override(override = override, contentOrException = result)
        }
    }

    cipher.uris.mapNotNull { uri ->
        // Braces in regular expressions belong to the pattern. Skip placeholders and overrides.
        if (uri.match == DSecret.Uri.MatchType.RegularExpression) {
            return@mapNotNull Holder(uri = uri, info = linkInfo(uri))
        }

        val resolved = if ('{' in uri.uri) {
            // A broken expression falls back to this URI alone. A withheld one stays absent.
            val formatted = Either.catch { usage.format(uri.uri, uriPlaceholders) }
                .getOrElse { uri.uri } ?: return@mapNotNull null
            uri.copy(uri = formatted)
        } else {
            uri
        }
        Holder(
            uri = resolved,
            info = linkInfo(resolved),
            overrides = resolveOverrides(resolved.uri),
        )
    }
}

// Android tells if no app opens the URL; other
// platforms leave it to the system.
internal fun sshBookmarkConnectableUrlsIo(
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    cipher: DSecret,
) = ioEffect {
    val extractors = LinkInfoRegistry(linkInfoExtractors)
    cipher.sshKey?.bookmarks.orEmpty()
        .map { it.url.trim() }
        .filter { url ->
            parseSshBookmark(url) != null && extractors
                .process(DSecret.Uri(uri = url))
                .none { it is LinkInfoLaunch.Deny }
        }
        .toSet()
}

internal class WebsiteActions(
    val deleteMe: JustDeleteMeServiceInfo?,
    val getMyData: JustGetMyDataServiceInfo?,
) : LinkInfo

internal class Holder(
    val uri: DSecret.Uri,
    val info: List<LinkInfo>,
    val overrides: List<Override> = emptyList(),
) {
    data class Override(
        val override: DGlobalUrlOverride,
        val contentOrException: Either<Throwable, Content>,
    ) {
        data class Content(
            val uri: String,
            val info: List<LinkInfo>,
        )
    }
}
