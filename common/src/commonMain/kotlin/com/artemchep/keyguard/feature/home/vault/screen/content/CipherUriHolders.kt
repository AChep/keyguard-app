package com.artemchep.keyguard.feature.home.vault.screen.content

import arrow.core.Either
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DGlobalUrlOverride
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.model.LinkInfoLaunch
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.service.extract.LinkInfoRegistry
import com.artemchep.keyguard.common.service.placeholder.Placeholder
import com.artemchep.keyguard.common.service.placeholder.PlaceholderScope
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.common.service.placeholder.placeholderFormat
import com.artemchep.keyguard.common.service.sshagent.bookmarks.parseSshBookmark
import kotlin.time.Instant

/**
 * The websites of [cipher] with what Keyguard knows of them: the apps and
 * sites they open, and the URL overrides that apply to them.
 */
internal fun cipherUriHoldersIo(
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    placeholderFactories: List<Placeholder.Factory>,
    now: Instant,
    cipher: DSecret,
    urlOverrides: List<DGlobalUrlOverride>,
) = ioEffect {
    val extractors = LinkInfoRegistry(linkInfoExtractors)

    // Processes a single URI
    suspend fun processUri(
        uri: DSecret.Uri,
    ) = when (uri.match) {
        // Regular expressions may use the {} control
        // symbols already. Since we do not want to break
        // existing data we ignore the placeholders and overrides.
        DSecret.Uri.MatchType.RegularExpression -> {
            val extra = extractors.process(uri)
            Holder(
                uri = uri,
                info = extra,
            )
        }

        else -> {
            val newUriPlaceholders = placeholderFactories
                .create(
                    scope = PlaceholderScope(
                        now = now,
                        cipher = cipher,
                    ),
                )
            val newUriString = kotlin.runCatching {
                uri.uri.placeholderFormat(newUriPlaceholders)
            }.getOrElse { uri.uri }
            val newUri = uri.copy(uri = newUriString)

            // Process URL overrides
            val urlOverridePlaceholders by lazy {
                placeholderFactories
                    .create(
                        scope = PlaceholderScope(
                            now = now,
                            cipher = cipher,
                            url = newUriString,
                        ),
                    )
            }
            val urlOverrideList = urlOverrides
                .filter { override ->
                    override.enabled &&
                            override.regex.matches(newUriString)
                }
                .map { override ->
                    val contentOrException = Either.catch {
                        val command = override.command
                            .placeholderFormat(
                                placeholders = urlOverridePlaceholders,
                            )
                        val extra = extractors.process(
                            DSecret.Uri(
                                uri = command,
                                match = DSecret.Uri.MatchType.Exact,
                            ),
                        )
                        Holder.Override.Content(
                            uri = command,
                            info = extra,
                        )
                    }
                    Holder.Override(
                        override = override,
                        contentOrException = contentOrException,
                    )
                }

            val extra = extractors.process(newUri)
            Holder(
                uri = newUri,
                info = extra,
                overrides = urlOverrideList,
            )
        }
    }

    cipher
        .uris
        .map { uri ->
            processUri(uri)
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
