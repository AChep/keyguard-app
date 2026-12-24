package com.artemchep.keyguard.common.service.imports.impl.pass

private const val PASS_KEY_MAX_LENGTH = 64

/** The characters a key may hold besides letters and digits. */
private const val PASS_KEY_SYMBOLS = " -_."

/**
 * A `key: value` line. The [key] is in lower case, so keys match whatever
 * their case; the [value] is trimmed.
 */
internal class PassKeyValue(
    val key: String,
    val value: String,
)

/**
 * Splits the text of an entry on `\n`, removing one trailing `\r` from each
 * line. A newline at the end of the text does not start another line.
 */
internal fun passEntryLines(
    text: String,
): List<String> = text
    .removeSuffix("\n")
    .split('\n')
    .map { it.removeSuffix("\r") }

/**
 * Reads a `key: value` line. The key starts the line and is 1 to 64 letters,
 * digits, spaces, `-`, `_` or `.`; the space after the colon is optional. A
 * colon followed by `//` belongs to a URI, so neither `https://…` nor
 * `otpauth://…` is a key.
 */
internal fun passKeyValueOrNull(
    line: String,
): PassKeyValue? {
    val colon = passKeyEndOrNull(line)
        ?.takeIf { !line.startsWith("//", startIndex = it + 1) }
        ?: return null
    return PassKeyValue(
        key = line.substring(0, colon).trimEnd().lowercase(),
        value = line.substring(colon + 1).trim(),
    )
}

/**
 * The index of the colon that ends a non-empty key at the start of the
 * [line], or `null`. Only the key is scanned, so a long line costs no more
 * than a short one.
 */
private fun passKeyEndOrNull(
    line: String,
): Int? {
    val limit = minOf(line.length, PASS_KEY_MAX_LENGTH + 1)
    return (0 until limit)
        .firstOrNull { !line[it].isPassKeyChar() }
        ?.takeIf { it > 0 && line[it] == ':' && !line.startsWith(' ') }
}

private fun Char.isPassKeyChar() = isLetterOrDigit() || this in PASS_KEY_SYMBOLS

/**
 * The lines of an entry, and which of them a member has taken. Each line
 * goes into one member at most; the lines left over are the notes.
 */
internal class PassEntryLines(
    val lines: List<String>,
    /** The first body line: `0` when line 1 holds a value rather than the password. */
    private val start: Int,
) {
    val pairs: List<PassKeyValue?> = lines.map(::passKeyValueOrNull)

    private val consumed = BooleanArray(lines.size)

    /** The body lines no member has taken yet, in order. */
    fun free(): List<Int> = (start until lines.size)
        .filter { !consumed[it] }

    fun consume(index: Int) {
        consumed[index] = true
    }

    /**
     * The first free line under one of the [keys] whose value is not empty
     * and passes [accept]. Later lines under the same keys stay in the notes.
     */
    fun find(
        keys: Set<String>,
        accept: (String) -> Boolean = { true },
    ): Int? = free().firstOrNull { index ->
        val pair = pairs[index]
        pair != null && pair.key in keys && pair.value.isNotEmpty() && accept(pair.value)
    }

    /** Takes the value of the line [find] returns. */
    fun take(
        keys: Set<String>,
    ): String? = find(keys)?.let { index ->
        consume(index)
        pairs[index]?.value
    }

    /**
     * The free lines without blank ones at either end, or `null` if none are
     * left. The `key: value` line at [valueIndex] stands for its value alone.
     */
    fun notes(
        valueIndex: Int?,
    ): String? = free()
        .map { index ->
            if (index == valueIndex) pairs[index]?.value.orEmpty() else lines[index]
        }
        .dropWhile { it.isBlank() }
        .dropLastWhile { it.isBlank() }
        .takeIf { it.isNotEmpty() }
        ?.joinToString("\n")
}
