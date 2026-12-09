package com.artemchep.keyguard.common.service.imports.impl.pass

/** Line 1 of a gopass entry in its legacy MIME format. */
private const val GOPASS_MIME_HEADER = "GOPASS-SECRET-1.0"
private const val GOPASS_MIME_PASSWORD_KEY = "password"

/** Whether the entry is in the legacy MIME format of gopass. */
internal fun isGopassMime(
    lines: List<String>,
): Boolean = lines.first().trim() == GOPASS_MIME_HEADER

/** The index of the line that ends the headers of a gopass MIME entry: the first blank one. */
private fun mimeHeaderEnd(
    lines: List<String>,
): Int = lines
    .indexOfFirst { it.isBlank() }
    .takeIf { it >= 0 }
    ?: lines.size

/**
 * Joins each folded header of a gopass MIME entry into one line. As in any
 * MIME header, a header goes on in the lines below it that start with a
 * space or a tab, and gopass reads them as one value with a space between
 * the parts. The body is left as it is.
 */
internal fun unfoldMimeHeaders(
    lines: List<String>,
): List<String> {
    val headerEnd = mimeHeaderEnd(lines)
    val unfolded = mutableListOf<String>()
    lines.forEachIndexed { index, line ->
        val header = unfolded.lastOrNull()
            ?.takeIf { index in 2 until headerEnd && passKeyValueOrNull(it) != null }
        if (header != null && (line.startsWith(' ') || line.startsWith('\t'))) {
            unfolded[unfolded.lastIndex] = header.trimEnd() + " " + line.trim()
        } else {
            unfolded += line
        }
    }
    return unfolded
}

/** The `Password` header of a gopass MIME entry. */
internal fun PassEntryLines.takeMimePassword(): String? {
    val headerEnd = mimeHeaderEnd(lines)
    val index = find(setOf(GOPASS_MIME_PASSWORD_KEY))
        ?.takeIf { it < headerEnd }
        ?: return null
    consume(index)
    return pairs[index]?.value
}
