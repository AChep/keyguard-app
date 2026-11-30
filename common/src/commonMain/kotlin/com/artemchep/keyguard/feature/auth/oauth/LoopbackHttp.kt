package com.artemchep.keyguard.feature.auth.oauth

import io.ktor.http.HttpStatusCode
import io.ktor.http.parseQueryString

/** The longest request header that a loopback server reads. */
internal const val LOOPBACK_MAX_HEADER_SIZE = 8192

/** How long a loopback server waits for a whole request header. */
internal const val LOOPBACK_READ_TIMEOUT_MS = 2000

/** How often a waiting loopback server checks whether its attempt has ended. */
internal const val LOOPBACK_ACCEPT_TIMEOUT_MS = 250

/** The address that a loopback server of a page listens on. */
internal const val LOOPBACK_IPV4 = "127.0.0.1"

/** The request line and the Host header of a request to a loopback server. */
internal class LoopbackHttpRequest(
    val method: String,
    /** The request target, such as `/path?query`. */
    val target: String,
    val host: String?,
) {
    val path: String get() = target.substringBefore('?')

    /** The decoded query; a repeated name keeps its first value. */
    val query: Map<String, String>
        get() = parseQueryString(target.substringAfter('?', missingDelimiterValue = ""))
            .entries()
            .associate { (name, values) -> name to values.first() }

    /**
     * Whether the request names the server of [origin], `http://host:port`.
     * A request for another host may be a DNS rebinding attack.
     */
    fun isFor(origin: String): Boolean = host == origin.removePrefix("http://")
}

internal class LoopbackHttpResponse(
    val status: Int,
    val contentType: String = "text/plain; charset=utf-8",
    val body: ByteArray = ByteArray(0),
    /** A redirect target, with a 3xx [status]. */
    val location: String? = null,
) {
    fun encode(): ByteArray {
        val header = buildString {
            append("HTTP/1.1 $status ${reasonPhrase(status)}\r\n")
            append("Content-Type: $contentType\r\n")
            append("Cache-Control: no-store\r\n")
            location?.let { append("Location: $it\r\n") }
            append("Connection: close\r\n")
            append("Content-Length: ${body.size}\r\n\r\n")
        }
        return header.encodeToByteArray() + body
    }
}

/** A response, and the result of the attempt if the request completes it. */
internal class LoopbackExchange<out T : Any>(
    val response: LoopbackHttpResponse,
    val result: T? = null,
)

/** Answers the requests to a loopback server, until one completes the attempt. */
internal fun interface LoopbackHandler<T : Any> {
    /**
     * [request] is null for a malformed or incomplete request. [origin] is
     * `http://host:port` of the server.
     */
    fun handle(request: LoopbackHttpRequest?, origin: String): LoopbackExchange<T>
}

/** The method, the target and the version. */
private const val REQUEST_LINE_PARTS = 3

/** Reads a request header that ends with an empty line, or returns null. */
internal fun parseLoopbackRequest(header: String): LoopbackHttpRequest? {
    val lines = header
        .takeIf { it.endsWith("\r\n\r\n") }
        ?.split("\r\n")
        ?: return null
    val requestLine = lines.first().split(' ')
    val method = requestLine.getOrNull(0)
    val target = requestLine.getOrNull(1)
    val host = lines
        .firstOrNull { it.startsWith("Host:", ignoreCase = true) }
        ?.substringAfter(':')
        ?.trim()
    val valid = requestLine.size == REQUEST_LINE_PARTS &&
        !method.isNullOrEmpty() &&
        target != null &&
        target.startsWith('/')
    return if (valid) LoopbackHttpRequest(method = method, target = target, host = host) else null
}

/** Reads a request header from bytes, one character per byte. */
internal fun ByteArray.toLoopbackHeader(size: Int = this.size): String =
    CharArray(size) { this[it].toUByte().toInt().toChar() }.concatToString()

private fun reasonPhrase(status: Int): String = HttpStatusCode.fromValue(status).description
