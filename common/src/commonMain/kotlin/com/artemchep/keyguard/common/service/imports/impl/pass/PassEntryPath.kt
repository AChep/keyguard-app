package com.artemchep.keyguard.common.service.imports.impl.pass

import com.artemchep.keyguard.common.util.ensureUrlScheme

/**
 * Fills in the username and the website of a login when its text has none:
 * from its passkeys first, which name the account they sign in to, then
 * from its path, for stores laid out as browserpass, Android Password Store
 * and gopass suggest: `example.com/alice` or `websites/example.com/alice`.
 * Any other kind of entry is returned as is.
 *
 * - The username is the user name of the first passkey that has one, else
 *   the file name, when its folder is a domain and the file name is not and
 *   names no passkey file.
 * - The websites are those of the passkeys' relying parties, else the
 *   deepest segment that is a domain, file name first.
 *
 * @param isDomain whether a host is a registrable domain.
 */
internal fun ParsedPassEntry.withFallbackValues(
    isDomain: (String) -> Boolean,
): ParsedPassEntry {
    if (kind != ParsedPassEntry.Kind.Login) {
        return this
    }
    val path = folders + title
    return copy(
        username = username
            ?: passkeys.firstNotNullOfOrNull { it.userName }
            ?: usernameFromPathOrNull(path, isDomain).takeUnless { isPasskeyFile },
        uris = uris
            .ifEmpty { passkeys.map { ensureUrlScheme(it.rpId) }.distinct() }
            .ifEmpty { listOfNotNull(uriFromPathOrNull(path, isDomain)) },
    )
}

private fun usernameFromPathOrNull(
    path: List<String>,
    isDomain: (String) -> Boolean,
): String? {
    val parent = path.getOrNull(path.lastIndex - 1)
        ?: return null
    return path.last()
        .takeIf { parent.isDomainSegment(isDomain) && !it.isDomainSegment(isDomain) }
}

private fun uriFromPathOrNull(
    path: List<String>,
    isDomain: (String) -> Boolean,
): String? = path
    .asReversed()
    .firstOrNull { it.isDomainSegment(isDomain) }
    ?.let(::ensureUrlScheme)

/**
 * Whether a path segment names a website: a host name, with an optional
 * `:port`, that [isDomain] accepts. A segment with `@` names an account,
 * such as `alice@example.com`.
 */
private fun String.isDomainSegment(
    isDomain: (String) -> Boolean,
): Boolean {
    val port = substringAfterLast(':', missingDelimiterValue = "")
    val host = if (port.isNotEmpty() && port.all { it in '0'..'9' }) {
        substringBeforeLast(':')
    } else {
        this
    }
    return '@' !in this && isHostName(host) && isDomain(host)
}

/** Dot-separated labels of letters, digits and `-`; at least two of them. */
private fun isHostName(
    host: String,
): Boolean {
    val labels = host.split('.')
    return labels.size >= 2 && labels.all { label ->
        label.isNotEmpty() && label.all { it.isLetterOrDigit() || it == '-' }
    }
}
