package com.artemchep.keyguard.common.service.imports.impl.pass

private const val BYTE_ORDER_MARK = "﻿"

/** The line that starts the YAML document of a gopass entry, right after the password. */
private const val GOPASS_YAML_MARKER = "---"

private val PASSWORD_KEYS = setOf("password", "pass", "passwd", "secret")
private val USERNAME_KEYS = setOf("login", "username", "user")
private val EMAIL_KEYS = setOf("email", "e-mail", "mail")
private val URI_KEYS = setOf("url", "uri", "website", "site", "link")
private val NOTE_KEYS = setOf("comments", "comment", "notes", "note")

/** The keys that make line 1 a value rather than the password. */
private val VALUE_LINE_KEYS = USERNAME_KEYS + EMAIL_KEYS + PASS_OTP_KEYS

private val WEB_URI_PREFIXES = listOf("http://", "https://")

/**
 * Decodes a decrypted entry as strict UTF-8, dropping a leading byte-order
 * mark. Returns `null` for invalid UTF-8 or a NUL byte: the entry holds a
 * binary file rather than text.
 */
internal fun decodePassEntryTextOrNull(
    bytes: ByteArray,
): String? {
    if (0.toByte() in bytes) {
        return null
    }
    return try {
        bytes
            .decodeToString(throwOnInvalidSequence = true)
            .removePrefix(BYTE_ORDER_MARK)
    } catch (_: CharacterCodingException) {
        null
    }
}

/**
 * Reads one decrypted pass or gopass entry. Line 1 is the password; values
 * found in the other lines go into the item, and the lines left over are
 * the notes, verbatim and in order. Returns `null` for a file gopass keeps
 * as base64.
 *
 * Android Password Store keeps a passkey in line 1 instead, see
 * [apsPasskeyOrNull]; the entry is then a passkey file.
 *
 * The kind follows from the text alone. [withFallbackValues] then fills in
 * the username and the website of a login from its passkeys and its path.
 *
 * @param path the folders and the file name without `.gpg`, below the
 *   root of the store.
 */
internal fun parsePassEntry(
    path: List<String>,
    text: String,
): ParsedPassEntry? {
    val title = path.lastOrNull().orEmpty()
    val lines = passEntryLines(text)
        .let { lines -> if (isGopassMime(lines)) unfoldMimeHeaders(lines) else lines }
    return ParsedPassEntry(
        title = title,
        folders = path.dropLast(1),
    )
        .takeUnless { isGopassBinary(title, lines) }
        ?.readLines(lines)
}

/**
 * Reads a decrypted entry that is a passkey in CBOR and nothing else, as
 * Passless and the Passkey Edition of Android Password Store keep one, or
 * returns `null` for any other entry. A passkey Keyguard cannot use is
 * counted.
 */
internal fun parsePassPasskeyFileOrNull(
    path: List<String>,
    bytes: ByteArray,
): ParsedPassEntry? = cborPasskeyOrNull(bytes)?.let { cbor ->
    ParsedPassEntry(
        title = cbor.title(path.lastOrNull().orEmpty()),
        folders = path.dropLast(1),
        passkeys = listOfNotNull(cbor.passkey),
        invalidPasskeyCount = if (cbor.passkey != null) 0 else 1,
        isPasskeyFile = true,
    )
}

private fun ParsedPassEntry.readLines(
    lines: List<String>,
): ParsedPassEntry {
    val first = lines.first()
    val isMime = isGopassMime(lines)
    val isFirstValue = !isMime && isValueLine(first)
    val apsPasskey = if (isMime || isFirstValue) null else apsPasskeyOrNull(first)
    val body = PassEntryLines(
        lines = lines,
        start = if (isFirstValue) 0 else 1,
    )
    val passkeys = listOfNotNull(apsPasskey).map { it.passkey } + body.takeGopassPasskeys()
    val password = when {
        isMime -> body.takeMimePassword()
        isFirstValue || apsPasskey != null -> null
        else -> {
            body.takeYamlMarker()
            first.takeIf { it.isNotEmpty() }
        }
    }.let(body::takePassword)
    val username = body.take(USERNAME_KEYS)
        ?: body.take(EMAIL_KEYS)
    val uris = body.takeUris()
    val otp = body.takeOtp()
    // The first `comments:` or `notes:` line stands in the notes for its value alone.
    val notes = body.notes(valueIndex = body.find(NOTE_KEYS))
    return copy(
        title = apsPasskey?.title(title) ?: title,
        isPasskeyFile = apsPasskey != null,
        password = password,
        username = username,
        uris = uris,
        totp = otp.totp,
        invalidOtpCount = otp.invalidCount,
        // A passkey written twice is imported once.
        passkeys = passkeys
            .filterNotNull()
            .distinctBy { it.identity },
        invalidPasskeyCount = passkeys.count { it == null },
        notes = notes,
    )
}

/**
 * Line 1 holds a value rather than the password when it is an otpauth URI, as
 * pass-otp writes it, or a username or one-time password key.
 */
private fun isValueLine(
    line: String,
): Boolean = isOtpAuthLine(line) ||
    passKeyValueOrNull(line)?.let { it.key in VALUE_LINE_KEYS } == true

private fun PassEntryLines.takeYamlMarker() {
    if (lines.getOrNull(1)?.trim() == GOPASS_YAML_MARKER) {
        consume(1)
    }
}

/**
 * Without a password, the first password key holds it. With one, the first
 * password key that repeats it is dropped; one with another value stays in
 * the notes.
 */
private fun PassEntryLines.takePassword(
    password: String?,
): String? {
    if (password == null) {
        return take(PASSWORD_KEYS)
    }
    find(PASSWORD_KEYS) { it == password }
        ?.let(::consume)
    return password
}

/**
 * Every value of a website key, and every line that is a single web
 * address, in order.
 */
private fun PassEntryLines.takeUris(): List<String> = free().mapNotNull { index ->
    val pair = pairs[index]
    val uri = if (pair != null) {
        pair.value.takeIf { pair.key in URI_KEYS && it.isNotEmpty() }
    } else {
        lines[index].trim().takeIf(::isWebUriToken)
    }
    uri?.also { consume(index) }
}

private fun isWebUriToken(
    token: String,
): Boolean = token.none { it.isWhitespace() } &&
    WEB_URI_PREFIXES.any { prefix ->
        token.length > prefix.length && token.startsWith(prefix, ignoreCase = true)
    }
