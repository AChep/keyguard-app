package com.artemchep.keyguard.common.util

import io.ktor.http.Url

internal fun parseHttpUrlHostOrNull(
    url: String,
    removeWww: Boolean = false,
    simpleOnly: Boolean = false,
): String? {
    val start = httpHostStart(url)
    if (start < 0) return null

    val host = simpleHttpHost(url, start, removeWww)
    return if (host != null || simpleOnly) host else parseHost(url, removeWww)
}

internal fun hasHttpScheme(url: String): Boolean = httpHostStart(url) >= 0

private fun httpHostStart(url: String): Int = when {
    url.startsWith("http://", ignoreCase = true) -> "http://".length
    url.startsWith("https://", ignoreCase = true) -> "https://".length
    else -> -1
}

private fun simpleHttpHost(url: String, start: Int, removeWww: Boolean): String? {
    var end = start
    while (end < url.length) {
        when (url[end]) {
            '/', '?', '#' -> break
            in 'a'..'z', in '0'..'9', '.', '-' -> end++
            else -> return null
        }
    }
    val skipWww = removeWww && end - start > "www.".length && url.startsWith("www.", start)
    return if (start == end) null else url.substring(if (skipWww) start + "www.".length else start, end)
}

private fun parseHost(url: String, removeWww: Boolean): String? {
    val host = kotlin.runCatching {
        Url(url).host
    }.getOrNull() ?: return null
    return if (removeWww) host.removePrefix("www.") else host
}
