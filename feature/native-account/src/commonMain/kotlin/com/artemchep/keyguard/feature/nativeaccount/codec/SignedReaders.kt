package com.artemchep.keyguard.feature.nativeaccount.codec

/**
 * Dispatch on the common prefix before decoding any version-specific fields. A malformed
 * prefix still receives the v1 structural diagnostics. A reader never tries a different
 * layout after a parse or verification failure.
 */
internal class SignedReaders<T>(
    private val name: String,
    private val v1: (ByteArray) -> Read<T>,
    private val later: Map<ULong, (ByteArray) -> Read<T>> = emptyMap(),
) {
    fun read(bytes: ByteArray): Read<T> {
        if (bytes.size > OBJECT_LIMIT) return Read.Malformed("$name: larger than $OBJECT_LIMIT bytes")
        val version = formatOf(bytes) ?: 0uL
        return if (version <= FORMAT_VERSION) v1(bytes) else later[version]?.invoke(bytes) ?: Read.Waits
    }
}

/**
 * The format of a signed object, a statement, a header or a recovery box, as [bytes] start: `v`
 * as the heads give it, if the object starts as every format starts it:
 * `[ bytes { 1: v, … }, … ]`; null where it does not.
 */
fun formatOf(bytes: ByteArray): ULong? = if (bytes.size > OBJECT_LIMIT) null else signedVersion(bytes)

/** `v` read in place: the heads of the body are read where they are, and nothing is copied. */
private fun signedVersion(bytes: ByteArray): ULong? {
    val outer = CborReader(bytes)
    val inner = outer.head()
        ?.takeIf { it.major == MAJOR_ARRAY && it.argument > 0uL }
        ?.let { outer.head() }
        ?.takeIf { it.major == MAJOR_BYTES }
        ?.let { outer.nested(it.argument) }
        ?: return null
    return inner.head()
        ?.takeIf { it.major == MAJOR_MAP && it.argument > 0uL }
        ?.let { inner.head() }
        ?.takeIf { it.major == MAJOR_UINT && it.argument == KEY_V.toULong() }
        ?.let { inner.head() }
        ?.takeIf { it.major == MAJOR_UINT }
        ?.argument
}
