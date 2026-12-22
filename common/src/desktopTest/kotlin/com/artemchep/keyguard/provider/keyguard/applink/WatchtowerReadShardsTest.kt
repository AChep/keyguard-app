package com.artemchep.keyguard.provider.keyguard.applink

import com.artemchep.keyguard.common.util.toHex
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class WatchtowerReadShardsTest {
    private val sha256: (ByteArray) -> ByteArray = { bytes ->
        MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    // The entry ids travel between builds: a change breaks them all.
    @Test
    fun `an entry id never changes`() {
        assertEquals(
            "d2c770d8-14ed-8f1d-af4e-8632cf3c47ac",
            WatchtowerReadShards.entryIdOf("3f2b8c1e-9d4a-4e7b-8c6d-5a1f2e3d4c5b", 0, sha256),
        )
    }

    @Test
    fun `tokens pack sorted, without repeats, and unpack back`() {
        val packed = WatchtowerReadShards.pack(listOf("0123456789abcdef", "00000000000000ff", "0123456789abcdef"))
        assertEquals("AAAAAAAAAP8BI0VniavN7w", packed)
        assertEquals(listOf("00000000000000ff", "0123456789abcdef"), WatchtowerReadShards.unpackOrNull(packed))
        assertEquals("", WatchtowerReadShards.pack(emptyList()))
        assertEquals(emptyList(), WatchtowerReadShards.unpackOrNull(""))
    }

    @Test
    fun `a text pack did not write does not unpack`() {
        // Unsorted.
        assertNull(WatchtowerReadShards.unpackOrNull("ASNFZ4mrze8AAAAAAAAA_w"))
        // A repeat.
        assertNull(WatchtowerReadShards.unpackOrNull("ASNFZ4mrze8BI0VniavN7w"))
        // Not a whole number of tokens.
        assertNull(WatchtowerReadShards.unpackOrNull("AAAAAAAAAP8B"))
        // Padded, or not base64url.
        assertNull(WatchtowerReadShards.unpackOrNull("AAAAAAAAAP8BI0VniavN7w=="))
        assertNull(WatchtowerReadShards.unpackOrNull("AAAAAAAAAP8BI0VniavN7w+"))
    }

    @Test
    fun `the shards split the tokens by their first hex digit`() {
        assertEquals(0, WatchtowerReadShards.shardBitsOf(0))
        assertEquals(0, WatchtowerReadShards.shardBitsOf(WatchtowerReadShards.SHARD_TOKENS.toLong()))
        assertEquals(1, WatchtowerReadShards.shardBitsOf(WatchtowerReadShards.SHARD_TOKENS + 1L))
        assertEquals(WatchtowerReadShards.MAX_SHARD_BITS, WatchtowerReadShards.shardBitsOf(Long.MAX_VALUE))

        val tokens = (0 until 512).map { sha256("item-$it".encodeToByteArray()).copyOf(8).toHex() }
        for (bits in 0..WatchtowerReadShards.MAX_SHARD_BITS) {
            val shards = (0 until (1 shl bits)).map { index ->
                val lower = WatchtowerReadShards.lowerOf(bits, index)
                val upper = WatchtowerReadShards.upperOf(bits, index)
                tokens.filter { it >= lower && it < upper }
                    .onEach { assertEquals(index, WatchtowerReadShards.indexOf(bits, it)) }
            }
            // Every token falls into exactly one shard.
            assertEquals(tokens.sorted(), shards.flatten().sorted(), "bits=$bits")
        }
        assertEquals("0", WatchtowerReadShards.lowerOf(0, 0))
        assertEquals("g", WatchtowerReadShards.upperOf(0, 0))
        assertEquals("8", WatchtowerReadShards.lowerOf(1, 1))
        assertEquals("e", WatchtowerReadShards.lowerOf(3, 7))
        assertEquals("g", WatchtowerReadShards.upperOf(3, 7))
    }

    @Test
    fun `every shard of every device has its own entry id`() {
        val ids = listOf("device-a", "device-b").flatMap { device ->
            (0 until 8).map { index -> WatchtowerReadShards.entryIdOf(device, index, sha256) }
        }
        assertEquals(16, ids.toSet().size)
        ids.forEach { id -> Uuid.parseHexDash(id) }
    }
}
