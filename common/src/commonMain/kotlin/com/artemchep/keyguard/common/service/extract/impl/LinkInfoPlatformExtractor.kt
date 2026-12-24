package com.artemchep.keyguard.common.service.extract.impl

import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.util.PROTOCOL_ANDROID_APP
import com.artemchep.keyguard.common.util.PROTOCOL_IOS_APP
import com.artemchep.keyguard.feature.auth.common.util.HTTP_URL_SCHEMES
import com.artemchep.keyguard.feature.auth.common.util.REGEX_IPV4
import com.artemchep.keyguard.feature.auth.common.util.isValidHost
import com.artemchep.keyguard.feature.auth.common.util.urlSchemeOf
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.encodedPath
import kotlin.reflect.KClass

class LinkInfoPlatformExtractor : LinkInfoExtractor<DSecret.Uri, LinkInfoPlatform> {
    companion object {
        private const val HTTP_SCHEME_PREFIX = "http://"
        private const val HTTPS_SCHEME_PREFIX = "https://"
    }

    override val from: KClass<DSecret.Uri> get() = DSecret.Uri::class

    override val to: KClass<LinkInfoPlatform> get() = LinkInfoPlatform::class

    override fun extractInfo(uri: DSecret.Uri): IO<LinkInfoPlatform> = ioEffect {
        val url = uri.uri
        when {
            url.startsWith(PROTOCOL_ANDROID_APP, ignoreCase = true) ->
                createAndroidPlatform(uri)

            url.startsWith(PROTOCOL_IOS_APP, ignoreCase = true) ->
                createIOSPlatform(uri)

            url.startsWith(CMD_SCHEME_PREFIX, ignoreCase = true) ->
                LinkInfoPlatform.Other

            url.startsWith(HTTP_SCHEME_PREFIX, ignoreCase = true) ||
                    url.startsWith(HTTPS_SCHEME_PREFIX, ignoreCase = true) ->
                createWebPlatform(url)

            else -> {
                val result = classifyInput(uri)
                when (result) {
                    ClassifyInputResult.HOST_PORT -> createWebPlatform(HTTPS_SCHEME_PREFIX + url.trim())
                    ClassifyInputResult.URL -> createWebPlatform(url)
                    ClassifyInputResult.SEARCH -> LinkInfoPlatform.Other
                }
            }
        }
    }

    private fun createAndroidPlatform(uri: DSecret.Uri): LinkInfoPlatform {
        val packageName = uri.uri
            .substring(PROTOCOL_ANDROID_APP.length)
        return LinkInfoPlatform.Android(
            packageName = packageName,
        )
    }

    private fun createIOSPlatform(uri: DSecret.Uri): LinkInfoPlatform {
        val packageName = uri.uri
            .substring(PROTOCOL_IOS_APP.length)
        return LinkInfoPlatform.IOS(
            bundleId = packageName,
        )
    }

    private fun createWebPlatform(rawUrl: String): LinkInfoPlatform = Either.catch {
        val url = normalizeWebUrl(rawUrl)
        if (!hasValidHttpPort(url)) return@catch LinkInfoPlatform.Other
        val parsedUri = Url(url)
        // A mailto URI has no front page. Rebuilding it with URLBuilder can truncate the recipient.
        val frontPageUrl = if (parsedUri.protocol.name == "mailto") {
            parsedUri
        } else {
            URLBuilder(parsedUri).apply {
                parameters.clear()
                trailingQuery = false
                fragment = ""
                encodedPath = ""
            }.build()
        }
        LinkInfoPlatform.Web(
            url = parsedUri,
            frontPageUrl = frontPageUrl,
        )
    }.getOrNull() ?: LinkInfoPlatform.Other

    override fun handles(uri: DSecret.Uri): Boolean = true
}

private fun normalizeWebUrl(
    rawUrl: String,
): String {
    val url = rawUrl.trim()
    if (url.isEmpty()) {
        return url
    }

    return if (url.hasExplicitScheme()) {
        url
    } else {
        "https://$url"
    }
}

private fun String.hasExplicitScheme(): Boolean =
    EXPLICIT_SCHEME_REGEX.matches(this)

private const val MAX_PORT = 65535

private val HOST_PORT_REGEX =
    """^([\p{L}\p{M}\p{N}_.+-]+|\[[a-fA-F0-9:.]+\]):(?!//)([^/?#]*)(?:[/?#].*)?$""".toRegex()

private val IPV4_SHAPE_REGEX = """[0-9]+(?:\.[0-9]+){3}\.?""".toRegex()

private val EXPLICIT_SCHEME_REGEX =
    "^[a-zA-Z][a-zA-Z0-9+.-]*:.*".toRegex()

private val URL_SCHEME_REGEX =
    "^(?:[a-z][a-z0-9+.-]*://|mailto:|file:/|tel:[^/?#]).*".toRegex(RegexOption.IGNORE_CASE)

private enum class ClassifyInputResult {
    HOST_PORT,
    URL,
    SEARCH
}

private fun isValidPort(port: String): Boolean =
    port.all { it in '0'..'9' } && port.toIntOrNull() in 1..MAX_PORT

// Ktor normalizes a zero or empty port away. Check the original authority first.
private fun hasValidHttpPort(url: String): Boolean {
    if (urlSchemeOf(url) !in HTTP_URL_SCHEMES) return true
    val hostAndPort = url.substringAfter("://")
        .takeWhile { it !in "/?#" }
        .substringAfterLast('@')
    val separator = hostAndPort.indexOf(':', startIndex = hostAndPort.lastIndexOf(']') + 1)
    return separator < 0 || isValidPort(hostAndPort.substring(separator + 1))
}

// A bare host such as nas:5001 also looks like a URI scheme. Reject
// malformed ports on recognizable hosts before the path fallback.
private fun classifyHostPort(input: String): ClassifyInputResult? {
    val (host, port) = HOST_PORT_REGEX.matchEntire(input)?.destructured ?: return null
    return when (host.lowercase()) {
        // Leave calling URIs to the OS and don't treat malformed web or file schemes as hosts.
        "sms", "sip", "sips", "callto", "facetime", "facetime-audio", "http", "https", "file" ->
            ClassifyInputResult.SEARCH

        else -> when {
            '+' in host || !isValidHost(host) -> ClassifyInputResult.SEARCH
            IPV4_SHAPE_REGEX.matches(host) && !REGEX_IPV4.matches(host) -> ClassifyInputResult.SEARCH
            isValidPort(port) -> ClassifyInputResult.HOST_PORT
            else -> ClassifyInputResult.SEARCH
        }
    }
}

private fun classifyInput(
    rawInput: DSecret.Uri,
): ClassifyInputResult {
    when (rawInput.match) {
        null,
        DSecret.Uri.MatchType.Domain,
        DSecret.Uri.MatchType.Host,
        DSecret.Uri.MatchType.StartsWith,
        DSecret.Uri.MatchType.Exact,
        DSecret.Uri.MatchType.Never -> {
            // Do nothing
        }
        DSecret.Uri.MatchType.RegularExpression -> {
            return ClassifyInputResult.SEARCH
        }
    }

    return classifyInput(rawInput = rawInput.uri)
}

private fun classifyInput(
    rawInput: String,
): ClassifyInputResult {
    val input = rawInput.trim()

    // 1. Empty Input
    if (input.isEmpty()) {
        return ClassifyInputResult.SEARCH
    }

    // 2. Forced Query
    if (input.startsWith("?")) {
        return ClassifyInputResult.SEARCH
    }

    // 3. Explicit Scheme (e.g., http://, chrome://, mailto:)
    if (URL_SCHEME_REGEX.matches(input)) {
        return ClassifyInputResult.URL
    }

    // 4. Whitespace Check
    // Statically, if an input lacks a scheme and contains spaces,
    // it is overwhelmingly likely to be a search query.
    if (input.contains(" ")) {
        return ClassifyInputResult.SEARCH
    }

    // 5. IPv4 Address
    if (REGEX_IPV4.matches(input)) {
        return ClassifyInputResult.URL
    }

    // 6. Explicit port numbers, including bracketed IPv6 addresses.
    classifyHostPort(input)?.let { return it }

    // 7. Bracketed addresses without ports must also pass validation.
    if (input.startsWith('[')) {
        val host = input.takeWhile { it !in "/?#" }
        return if (isValidHost(host)) ClassifyInputResult.URL else ClassifyInputResult.SEARCH
    }

    // 8. Localhost Special Case
    // Browsers statically recognize localhost as a navigation target
    if (input == "localhost" || input.startsWith("localhost/")) {
        return ClassifyInputResult.URL
    }

    // 9. Top-Level Domains (TLD) Check
    val domainRegex = "^[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*\\.[a-zA-Z]{2,}(?:/.*)?$".toRegex()
    if (domainRegex.matches(input)) {
        return ClassifyInputResult.URL
    }

    // 10. Trailing Slash / Path Indication
    // E.g., "devserver/" forces a navigation target rather than a search
    if (input.contains("/") && !input.startsWith("/")) {
        return ClassifyInputResult.URL
    }

    // 11. Fallback: Single words or ambiguous text
    return ClassifyInputResult.SEARCH
}
