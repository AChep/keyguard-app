package com.artemchep.keyguard.feature.nativeaccount.codec

/**
 * What reading an object gives: the object, read; [Waits], an object a
 * later build may read; or [Malformed], refused and not kept. Reading never throws.
 */
sealed interface Read<out T> {
    /** The object, read. */
    class Ok<out T>(val value: T) : Read<T>

    /**
     * Its `v` is above what this build reads, or a map in it holds an even key this build
     * does not know: it is not taken, and waits.
     */
    data object Waits : Read<Nothing>

    /**
     * It breaks the encoding or its layout. [reason] is for the log: it names the object and
     * the field, never a value.
     */
    data class Malformed(val reason: String) : Read<Nothing>
}

/** [next] of the value read; a [Read.Waits] or a [Read.Malformed] as it is. */
internal inline fun <T, R> Read<T>.then(next: (T) -> Read<R>): Read<R> = when (this) {
    is Read.Ok -> next(value)
    Read.Waits -> Read.Waits
    is Read.Malformed -> this
}

/**
 * Bytes that are no secret, compared by content: a public key, a signature, a commitment, a
 * ciphertext. It keeps a copy of the bytes it is made of, and nothing writes into it.
 */
class PublicBytes private constructor(
    bytes: ByteArray,
    copy: Boolean,
) {
    /** Bytes made of a copy of [bytes]. */
    constructor(bytes: ByteArray) : this(bytes, copy = true)

    private val bytes = if (copy) bytes.copyOf() else bytes

    /**
     * [hashCode], worked out the first time it is asked for: a `deviceAdd` of 10 KiB rides on
     * every row of its device, and sets of rows hash it. Zero until then; [hashIsZero] tells a
     * hash that is zero. A race works it out twice, to the same value.
     */
    private var hash = 0
    private var hashIsZero = false

    val size: Int get() = bytes.size

    /** A copy of the bytes. */
    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is PublicBytes && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int {
        var value = hash
        if (value == 0 && !hashIsZero) {
            value = bytes.contentHashCode()
            if (value == 0) hashIsZero = true else hash = value
        }
        return value
    }

    /** The bytes in lowercase hexadecimal. */
    override fun toString(): String = bytes.toHexString()

    internal companion object {
        /**
         * Bytes made of [bytes] itself, not a copy: an array the codec has just made of public
         * bytes, which nothing else holds or writes into ([CborBytes.fresh]).
         */
        fun owning(bytes: ByteArray): PublicBytes = PublicBytes(bytes, copy = false)
    }
}
