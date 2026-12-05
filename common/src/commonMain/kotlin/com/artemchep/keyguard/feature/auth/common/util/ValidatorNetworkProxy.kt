package com.artemchep.keyguard.feature.auth.common.util

import com.artemchep.keyguard.common.model.NetworkProxyConfig

enum class NetworkProxyField {
    HOST,
    PORT,
    USERNAME,
    PASSWORD,
}

enum class NetworkProxyError {
    MUST_NOT_BE_BLANK,
    INVALID_HOST,
    INVALID_PORT,

    /** HTTP Basic credentials can not hold a colon in the username. */
    USERNAME_HAS_COLON,
    PASSWORD_WITHOUT_USERNAME,

    /** SOCKS5 credentials are [NETWORK_PROXY_SOCKS5_CREDENTIAL_MAX_LENGTH] characters at most. */
    TOO_LONG,

    /**
     * SOCKS5 credentials hold only Latin-1 characters: the JDK sends each
     * character as one ISO-8859-1 byte, and replaces any other with `?`.
     */
    NOT_LATIN1,
}

/** A Latin-1 character is one byte, so this is the 255-byte limit of SOCKS5. */
const val NETWORK_PROXY_SOCKS5_CREDENTIAL_MAX_LENGTH = 255

private const val LATIN1_MAX_CHAR = '\u00FF'

private const val IPV4_PART_COUNT = 4
private const val IPV4_PART_MAX = 255

private const val NETWORK_PROXY_PORT_MAX = 65535

/** The host as stored: trimmed, an IPv6 address without the brackets. */
fun normalizeNetworkProxyHost(host: String): String = host
    .trim()
    .removeSurrounding("[", "]")

/** The port of the proxy, or `null` if [port] is not a number from 1 to 65535. */
fun parseNetworkProxyPort(port: String): Int? = port
    .trim()
    .toIntOrNull()
    ?.takeIf { it in 1..NETWORK_PROXY_PORT_MAX }

/**
 * Checks the fields of a proxy. Returns the error of each invalid field;
 * empty if the proxy is valid, or the [mode] does not use a proxy server.
 */
fun validateNetworkProxy(
    mode: NetworkProxyConfig.Mode,
    host: String,
    port: String,
    username: String,
    password: String,
): Map<NetworkProxyField, NetworkProxyError> {
    if (!mode.isManual) {
        return emptyMap()
    }

    return buildMap {
        validateHost(host)?.let { put(NetworkProxyField.HOST, it) }
        validatePort(port)?.let { put(NetworkProxyField.PORT, it) }
        validateUsername(mode, username)?.let { put(NetworkProxyField.USERNAME, it) }
        validatePassword(mode, username, password)?.let { put(NetworkProxyField.PASSWORD, it) }
    }
}

private fun validateHost(host: String): NetworkProxyError? {
    val normalizedHost = normalizeNetworkProxyHost(host)
    return when {
        normalizedHost.isEmpty() -> NetworkProxyError.MUST_NOT_BE_BLANK
        !isValidNetworkProxyHost(normalizedHost) -> NetworkProxyError.INVALID_HOST
        else -> null
    }
}

private fun validatePort(port: String): NetworkProxyError? = when {
    port.isBlank() -> NetworkProxyError.MUST_NOT_BE_BLANK
    parseNetworkProxyPort(port) == null -> NetworkProxyError.INVALID_PORT
    else -> null
}

private fun validateUsername(
    mode: NetworkProxyConfig.Mode,
    username: String,
): NetworkProxyError? = when {
    mode == NetworkProxyConfig.Mode.HTTP && ':' in username -> NetworkProxyError.USERNAME_HAS_COLON
    mode == NetworkProxyConfig.Mode.SOCKS5 -> validateSocks5Credential(username)
    else -> null
}

private fun validatePassword(
    mode: NetworkProxyConfig.Mode,
    username: String,
    password: String,
): NetworkProxyError? = when {
    password.isNotEmpty() && username.isEmpty() -> NetworkProxyError.PASSWORD_WITHOUT_USERNAME
    mode == NetworkProxyConfig.Mode.SOCKS5 -> validateSocks5Credential(password)
    else -> null
}

private fun validateSocks5Credential(value: String): NetworkProxyError? = when {
    value.any { it > LATIN1_MAX_CHAR } -> NetworkProxyError.NOT_LATIN1
    value.length > NETWORK_PROXY_SOCKS5_CREDENTIAL_MAX_LENGTH -> NetworkProxyError.TOO_LONG
    else -> null
}

/** `true` if [host] is a host name, an IPv4 address or an IPv6 address without the brackets. */
private fun isValidNetworkProxyHost(host: String): Boolean =
    when {
        ':' in host -> isIpv6Address(host)
        // A browser reads a host that ends in a number as an IPv4
        // address, and WebView rejects one out of range, such
        // as `192.168.0.257`.
        endsInNumber(host) -> isIpv4Address(host.removeSuffix("."))
        else -> isValidHost(host)
    }

/** `true` if the last label of [host] is a decimal or `0x` hex number. */
private fun endsInNumber(host: String): Boolean {
    val label = host.removeSuffix(".").substringAfterLast('.')
    val digits = label.removePrefix("0x").removePrefix("0X")
    val isHex = digits.length != label.length
    return label.isNotEmpty() && digits.all { it in '0'..'9' || isHex && it.lowercaseChar() in 'a'..'f' }
}

/**
 * `true` if [host] is four decimal numbers from 0 to 255. A leading zero is
 * not allowed: a browser reads it as an octal number.
 */
private fun isIpv4Address(host: String): Boolean {
    val parts = host.split('.')
    return parts.size == IPV4_PART_COUNT && parts.all { part ->
        part.isNotEmpty() &&
            part.all { it in '0'..'9' } &&
            (part.length == 1 || part[0] != '0') &&
            (part.toIntOrNull() ?: Int.MAX_VALUE) <= IPV4_PART_MAX
    }
}
