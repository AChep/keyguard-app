package com.artemchep.keyguard.buildplugins.apple

import org.gradle.api.GradleException
import org.gradle.api.logging.Logging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CodesignTest {
    // Copied from a failed release build, so a typo in the matched text fails the tests.
    private val timestampFailure = CodesignResult(
        exitCode = 1,
        output = "/Users/runner/work/keyguard-app/keyguard-app/desktopCli/build/bundled-app-resources/" +
            "macos-x64/keyguard: The timestamp service is not available.\n",
    )

    private val sleeps = mutableListOf<Long>()
    private var attempts = 0

    /** Runs the retry loop on [results] in order, repeating the last one. */
    private fun retry(vararg results: CodesignResult) = retryOnTimestampFailure(
        logger = Logging.getLogger(CodesignTest::class.java),
        sleep = { sleeps += it },
        attempt = { results.getOrElse(attempts++) { results.last() } },
    )

    @Test
    fun `retries timestamp failures until codesign succeeds`() {
        retry(timestampFailure, timestampFailure, CodesignResult(0, ""))

        assertEquals(3, attempts)
        assertEquals(listOf(15_000L, 30_000L), sleeps)
    }

    @Test
    fun `fails at once on other codesign errors`() {
        val error = assertThrows(GradleException::class.java) {
            retry(CodesignResult(1, "error: The specified item could not be found in the keychain."))
        }

        assertEquals(1, attempts)
        assertTrue(sleeps.isEmpty())
        assertTrue(error.message!!.contains("could not be found in the keychain"))
    }

    @Test
    fun `gives up after the last retry`() {
        val error = assertThrows(GradleException::class.java) {
            retry(timestampFailure)
        }

        assertEquals(4, attempts)
        assertEquals(listOf(15_000L, 30_000L, 60_000L), sleeps)
        assertTrue(error.message!!.contains("The timestamp service is not available."))
    }
}
