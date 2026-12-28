package com.artemchep.keyguard.feature.auth.keyguard

import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStep
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Instant

/** A step that shows a pairing code holds its secret: its text leaves the code out. */
class PairingCodeTextTest {
    private val code = "KGPAIR-the-secret-of-the-code"
    private val expiresAt = Instant.fromEpochSeconds(1_800_000_000)

    @Test
    fun `the step of a pairing that shows a code leaves the code out of its text`() {
        val step = EnrollmentStep.ShowCode(code, expiresAt)
        assertFalse(code in step.toString(), step.toString())
        assertFalse(code in "$step")
        // Nothing else of it changes.
        assertEquals(EnrollmentStep.ShowCode(code, expiresAt), step)
        assertEquals(code, step.copy().code)
    }

    @Test
    fun `the step of the screens that shows a code leaves the code out of its text`() {
        val onCopy = {}
        val step = PairingStep.ShowCode(code = code, expiresAt = expiresAt, onCopy = onCopy)
        assertFalse(code in step.toString(), step.toString())
        assertEquals(PairingStep.ShowCode(code = code, expiresAt = expiresAt, onCopy = onCopy), step)
    }
}
