package com.artemchep.keyguard.common.service.imports.impl.pass

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CborCodec
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CborValue

/**
 * The most a CBOR passkey may take. The largest, an RSA passkey of Android
 * Password Store, takes under 2 KiB.
 */
private const val PASS_CBOR_MAX_BYTES = 16_384

/** The padded base64 of [PASS_CBOR_MAX_BYTES] bytes. */
internal const val PASS_CBOR_MAX_BASE64_CHARS = (PASS_CBOR_MAX_BYTES + 2) / 3 * 4

/**
 * The map the [bytes] hold, or `null` if they are over [PASS_CBOR_MAX_BYTES]
 * or anything but exactly one CBOR map. The reader takes definite lengths
 * only, caps how deep items nest, checks every length against the bytes left
 * and every text as UTF-8.
 */
internal fun passCborMapOrNull(
    bytes: ByteArray,
): CborValue.Map? = bytes
    .takeIf { it.size <= PASS_CBOR_MAX_BYTES }
    ?.let { runCatchingNonFatal { CborCodec.decode(it) }.getOrNull() }
    ?.let { it as? CborValue.Map }

/** The integer, or `null` if it is not one or does not fit in a [Long]. */
internal fun CborValue?.longOrNull(): Long? = (this as? CborValue.Integer)
    ?.takeIf { it.value <= Long.MAX_VALUE.toULong() }
    ?.let { if (it.negative) -1 - it.value.toLong() else it.value.toLong() }

internal fun CborValue?.textOrNull(): String? = (this as? CborValue.Text)?.value

internal fun CborValue?.booleanOrNull(): Boolean? = when (this) {
    CborValue.True -> true
    CborValue.False -> false
    else -> null
}

/** Whether a member is missing or `null`. */
internal fun CborValue?.isNullOrAbsent(): Boolean = this == null || this == CborValue.Null

/**
 * The bytes of a byte string or of an array of integers from 0 to 255; the
 * apps write either. `null` for anything else. A byte string is returned
 * itself, not a copy, so that clearing a secret clears the item.
 */
internal fun CborValue?.bytesOrNull(): ByteArray? = when (this) {
    is CborValue.Bytes -> value
    is CborValue.Array -> items
        .mapNotNull { item -> item.longOrNull()?.takeIf { it in 0..UByte.MAX_VALUE.toLong() } }
        .takeIf { it.size == items.size }
        ?.let { values -> ByteArray(values.size) { values[it].toByte() } }

    else -> null
}
