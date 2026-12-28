package com.artemchep.keyguard.util.s3

import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Where the limit of a listing is, at its real size. A native debug build takes seconds to decode the 8 MiB, so
 * only the desktop JVM runs this. `S3ResponseLimitTest` checks on every platform, with a lower limit, that the
 * client stops reading there.
 */
class S3ListingLimitTest {
    @Test
    fun `a listing takes 8 Mi characters and not one more`() = runTest {
        withS3Client(handler = { respond(listing(length = 8 * 1024 * 1024)) }) { client ->
            assertEquals(emptyList(), client.listObjects().objects)
        }
        withS3Client(handler = { respond(listing(length = 8 * 1024 * 1024 + 1)) }) { client ->
            val failure = assertFailsWith<S3Exception.Protocol> { client.listObjects() }
            val messages = generateSequence<Throwable>(failure) { it.cause }.map { it.message }.toList()
            assertContains(messages, "Listing response is too large.")
        }
    }

    /** A listing without objects, padded to [length] characters. */
    private fun listing(length: Int): String =
        LISTING_START + " ".repeat(length - LISTING_START.length - LISTING_END.length) + LISTING_END

    private companion object {
        const val LISTING_START = "<ListBucketResult><IsTruncated>false</IsTruncated>"
        const val LISTING_END = "</ListBucketResult>"
    }
}
