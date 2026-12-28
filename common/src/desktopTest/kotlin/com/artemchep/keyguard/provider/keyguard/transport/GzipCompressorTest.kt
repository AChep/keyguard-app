package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.feature.p2psync.transport.Decompressed
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertIs

class GzipCompressorTest {
    @Test
    fun `round trip`() {
        listOf(
            ByteArray(0),
            "{\"entries\":[]}".encodeToByteArray(),
            ByteArray(200_000) { (it % 7).toByte() },
            Random(3).nextBytes(100_000),
        ).forEach { input ->
            val compressed = GzipCompressor.compress(input)
            val decompressed = assertIs<Decompressed.Bytes>(GzipCompressor.decompress(compressed, maxSize = input.size))
            assertContentEquals(input, decompressed.bytes)
            // Plain gzip, readable by any implementation.
            assertContentEquals(input, GZIPInputStream(ByteArrayInputStream(compressed)).readBytes())
        }
    }
}
