package com.artemchep.keyguard.provider.keyguard.applink

import com.artemchep.keyguard.common.service.watchtower.WatchtowerSyncToken
import com.artemchep.keyguard.common.util.hexToByteArray
import com.artemchep.keyguard.common.util.toHex
import com.artemchep.keyguard.feature.p2psync.crypto.P2pEncoding
import kotlin.uuid.Uuid

/**
 * How a device writes the tokens it shares as read, see [WatchtowerSyncToken], into the
 * entries of [WatchtowerReadSyncCategory]: the tokens split into shards by the top bits of
 * their first hex digit, and each shard has its own entry, whose body packs its tokens into
 * one text, see [pack].
 */
internal object WatchtowerReadShards {
    private const val ENTRY_DOMAIN = "keyguard/watchtower/read/v1/entry"

    /** The most shards of one device: tokens split by the top bits of their first hex digit. */
    const val MAX_SHARD_BITS = 3

    /** How many tokens a shard holds before a device splits its tokens into more shards. */
    const val SHARD_TOKENS = 10_000

    private const val HEX_DIGIT_BITS = 4
    private const val UUID_BYTES = 16
    private const val UUID_VERSION_BYTE = 6
    private const val UUID_VARIANT_BYTE = 8
    private const val LOW_NIBBLE = 0x0f
    private const val VERSION_8 = 0x80
    private const val VARIANT_BITS = 0x3f
    private const val VARIANT_RFC = 0x80

    private const val SIZE_BYTES = WatchtowerSyncToken.SIZE_BYTES

    /** Returns the [tokens] as one base64url text: their bytes, sorted, without repeats. */
    fun pack(tokens: Collection<String>): String {
        val sorted = tokens.distinct().sorted()
        val bytes = ByteArray(sorted.size * SIZE_BYTES)
        sorted.forEachIndexed { index, token ->
            token.hexToByteArray().copyInto(bytes, destinationOffset = index * SIZE_BYTES)
        }
        return P2pEncoding.base64Url(bytes)
    }

    /**
     * Returns the tokens of the [text] that [pack] wrote, or `null` if it is not such a
     * text: not canonical base64url, a length that is no whole number of tokens, or tokens
     * that are not strictly sorted.
     */
    fun unpackOrNull(text: String): List<String>? {
        val bytes = P2pEncoding.canonicalBase64UrlOrNull(text)
            ?.takeIf { it.size % SIZE_BYTES == 0 }
            ?: return null
        val tokens = List(bytes.size / SIZE_BYTES) { index ->
            bytes.copyOfRange(index * SIZE_BYTES, (index + 1) * SIZE_BYTES).toHex()
        }
        return tokens.takeIf { list -> list.zipWithNext().all { (a, b) -> a < b } }
    }

    /**
     * Returns how many top bits of the first hex digit split [count] tokens into shards of
     * at most about [SHARD_TOKENS] each: 0 for one shard, at most [MAX_SHARD_BITS].
     */
    fun shardBitsOf(count: Long): Int {
        var bits = 0
        while (bits < MAX_SHARD_BITS && count > SHARD_TOKENS.toLong() shl bits) bits++
        return bits
    }

    /** Returns the index of the shard of [bits] bits that holds the [token]. */
    fun indexOf(
        bits: Int,
        token: String,
    ): Int = token.first().digitToInt(radix = 16) shr (HEX_DIGIT_BITS - bits)

    /** Returns the lowest token of the shard [index] of [bits] bits. */
    fun lowerOf(
        bits: Int,
        index: Int,
    ): String = hexDigit(index shl (HEX_DIGIT_BITS - bits)).toString()

    /** Returns the text every token of the shard [index] of [bits] bits sorts before. */
    fun upperOf(
        bits: Int,
        index: Int,
    ): String {
        val last = ((index + 1) shl (HEX_DIGIT_BITS - bits)) - 1
        return (hexDigit(last) + 1).toString()
    }

    /**
     * Returns the id of the entry that holds the shard [index] of the tokens the device
     * [deviceId] read: a UUID of the SHA-256 of both, so every device knows the ids of the
     * others.
     */
    fun entryIdOf(
        deviceId: String,
        index: Int,
        sha256: (ByteArray) -> ByteArray,
    ): String {
        val input = "$ENTRY_DOMAIN\u0000$deviceId\u0000$index".encodeToByteArray()
        val bytes = sha256(input).copyOf(UUID_BYTES)
        // A version 8 UUID: custom bits, RFC 9562.
        bytes[UUID_VERSION_BYTE] = (bytes[UUID_VERSION_BYTE].toInt() and LOW_NIBBLE or VERSION_8).toByte()
        bytes[UUID_VARIANT_BYTE] = (bytes[UUID_VARIANT_BYTE].toInt() and VARIANT_BITS or VARIANT_RFC).toByte()
        return Uuid.fromByteArray(bytes).toString()
    }

    private fun hexDigit(value: Int): Char = "0123456789abcdef"[value]
}
