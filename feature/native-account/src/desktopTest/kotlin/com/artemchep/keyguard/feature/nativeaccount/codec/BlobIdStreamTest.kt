package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.nativecrypto.NATIVE_CRYPTO_STREAM_CHUNK_BYTES
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** A blob's id worked out as its bytes go by is its id worked out of the whole. */
class BlobIdStreamTest {
    private val primitives = Primitives(NativeCryptoAdapter)
    private val blobs = Blobs(primitives)

    @Test
    fun `the id of a blob handed in parts is the id of the whole blob`() {
        listOf(0, 1, 16, 65_551, 65_552, 65_553, 200_000).forEach { size ->
            val blob = ByteArray(size) { (it * 31 + size).toByte() }
            listOf(1, 7, 65_552, size.coerceAtLeast(1)).forEach { part ->
                val stream = blobs.idStream(nativeSha256())
                var offset = 0
                while (offset < blob.size) {
                    val length = minOf(part, blob.size - offset)
                    stream.update(blob, offset, length)
                    offset += length
                }
                assertEquals(primitives.blobId(blob), stream.finish(), "A blob of $size bytes in parts of $part.")
            }
        }
    }

    @Test
    fun `the id under another prefix is another id`() {
        val blob = ByteArray(100) { it.toByte() }
        val other = Primitives(NativeCryptoAdapter, TEST_PREFIX)
        val stream = Blobs(other).idStream(nativeSha256()).apply { update(blob) }
        assertEquals(other.blobId(blob), stream.finish())
        assertNotEquals(primitives.blobId(blob), other.blobId(blob))
    }

    private fun nativeSha256(): Sha256Stream {
        val session = NativeCrypto.primitives.createSha256()
        return object : Sha256Stream {
            override fun update(
                data: ByteArray,
                offset: Int,
                length: Int,
            ) {
                // The native library takes at most one chunk of a stream in one call.
                var done = 0
                while (done < length) {
                    val chunk = minOf(NATIVE_CRYPTO_STREAM_CHUNK_BYTES, length - done)
                    session.update(data, offset + done, chunk)
                    done += chunk
                }
            }

            override fun finish(): ByteArray = session.use { it.finish() }
        }
    }
}
