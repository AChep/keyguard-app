@file:Suppress("ReturnCount") // A reader stops at the first character that makes it no pointer.

package com.artemchep.keyguard.feature.nativeaccount.body

/**
 * A path of an item's body as RFC 6901 writes a JSON pointer: `/`
 * before each segment, with `~` written `~0` and `/` written `~1` inside a segment. The empty
 * pointer names the whole body and has no segment.
 */
object JsonPointer {
    private const val SEPARATOR = '/'
    private const val ESCAPE = '~'
    private const val ESCAPED_TILDE = '0'
    private const val ESCAPED_SLASH = '1'

    /**
     * The segments of [pointer], with the two escapes undone, or null where it is not a
     * pointer: text that is not empty and does not start with `/`, or a `~` that is not
     * followed by `0` or `1`. An empty segment is read as one; whether a path with one is
     * known is [BodyLayout.classify]'s to say.
     */
    fun parse(pointer: String): List<String>? {
        if (pointer.isEmpty()) return emptyList()
        if (pointer.first() != SEPARATOR) return null
        val segments = pointer.substring(1).split(SEPARATOR)
        return segments.map { unescape(it) ?: return null }
    }

    /** The pointer of [segments], each escaped. */
    fun write(segments: List<String>): String = segments.joinToString(separator = "") { SEPARATOR + escape(it) }

    /** [segment] with `~` as `~0` and `/` as `~1`, in that order, as the RFC has it. */
    fun escape(segment: String): String = segment
        .replace("$ESCAPE", "$ESCAPE$ESCAPED_TILDE")
        .replace("$SEPARATOR", "$ESCAPE$ESCAPED_SLASH")

    /** [segment] with `~1` read as `/` and `~0` as `~`, or null for a `~` that is neither. */
    private fun unescape(segment: String): String? {
        if (ESCAPE !in segment) return segment
        val out = StringBuilder(segment.length)
        var at = 0
        while (at < segment.length) {
            val char = segment[at]
            if (char != ESCAPE) {
                out.append(char)
                at += 1
                continue
            }
            when (segment.getOrNull(at + 1)) {
                ESCAPED_TILDE -> out.append(ESCAPE)
                ESCAPED_SLASH -> out.append(SEPARATOR)
                else -> return null
            }
            at += 2
        }
        return out.toString()
    }
}
