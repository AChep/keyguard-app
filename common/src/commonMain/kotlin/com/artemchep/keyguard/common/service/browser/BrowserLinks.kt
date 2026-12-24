package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.util.ensureUrlScheme
import com.artemchep.keyguard.common.util.parseHttpUrlHostOrNull
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserLink
import com.artemchep.keyguard.feature.browserextension.protocol.ListLinksResponse

private const val MAX_LINKS = 50

/** Apply the offset to destinations, skipping logins that only have app URIs or patterns. */
internal fun List<DSecret>.linkPage(
    query: String?,
    offset: Int,
    includeIcons: Boolean?,
): ListLinksResponse {
    val needle = query?.lowercase()
    val links = asSequence()
        .filter { if (needle == null) it.favorite else it.holds(needle) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        .map { it to it.destinations() }
        .filter { (_, destinations) -> destinations.isNotEmpty() }
        .drop(offset)
        .take(MAX_LINKS + 1)
        .toList()
    return ListLinksResponse(
        items = links.take(MAX_LINKS).map { (item, destinations) ->
            BrowserLink(item.name, destinations, item.browserIcon(includeIcons))
        },
        truncated = links.size > MAX_LINKS,
    )
}

private fun DSecret.destinations(): List<String> =
    uris.asSequence()
        .filter { it.match != DSecret.Uri.MatchType.RegularExpression }
        .map { it.uri.trim() }
        .filter { it.length <= BrowserVaultOperations.MAX_ITEM_URI_LENGTH }
        .filter { uri ->
            val url = BrowserPage.parse(uri)?.url
            url != null && url.user == null && url.password == null
        }
        .distinct()
        .take(BrowserVaultOperations.MAX_ITEM_URIS)
        .toList()

/** Whether the name, the username or a URI host of the login holds [needle], in lowercase. */
internal fun DSecret.holds(needle: String): Boolean =
    needle in name.lowercase() ||
        login?.username?.lowercase()?.contains(needle) == true ||
        uris.any { uri -> uri.host()?.contains(needle) == true }

/** The host of a web URI, also of one saved without a scheme; `null` for an app or a regular expression. */
private fun DSecret.Uri.host(): String? = uri
    .takeIf { match != DSecret.Uri.MatchType.RegularExpression }
    ?.let { parseHttpUrlHostOrNull(ensureUrlScheme(it.trim())) }
    ?.lowercase()
