package com.artemchep.keyguard.common.service.imports.impl.pass

private const val GOPASS_BINARY_SUFFIX = ".b64"
private const val GOPASS_BINARY_ENCODING_KEY = "content-transfer-encoding"
private const val GOPASS_BINARY_ENCODING = "base64"

/**
 * gopass keeps a file as base64 text: under a `Content-Transfer-Encoding:
 * base64` header, or in an entry named `….b64` whose line 1 is empty. The
 * header is one of the `key: value` lines right below an empty line 1 or
 * the MIME header line; further down, the same line is part of a note.
 */
internal fun isGopassBinary(
    title: String,
    lines: List<String>,
): Boolean {
    val isFirstBlank = lines.first().isBlank()
    val isB64 = isFirstBlank && title.endsWith(GOPASS_BINARY_SUFFIX, ignoreCase = true)
    val hasHeaders = isFirstBlank || isGopassMime(lines)
    return isB64 || hasHeaders && lines
        .asSequence()
        .drop(1)
        .map(::passKeyValueOrNull)
        .takeWhile { it != null }
        .any { pair ->
            pair?.key == GOPASS_BINARY_ENCODING_KEY &&
                pair.value.equals(GOPASS_BINARY_ENCODING, ignoreCase = true)
        }
}
