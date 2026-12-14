package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserRequestException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class BrowserCodeConfirmationTest {
    @Test
    fun `confirmation accepts only the current nonce once`() = runTest {
        val confirmation = BrowserCodeConfirmation("current")
        assertFalse(confirmation.confirm("other"))
        assertTrue(confirmation.confirm("current"))
        assertFalse(confirmation.confirm("current"))
        confirmation.await()
    }

    @Test
    fun `a wrong nonce cannot complete the one minute wait`() = runTest {
        val confirmation = BrowserCodeConfirmation("current")
        assertFalse(confirmation.confirm("other"))
        val failure = assertFailsWith<BrowserRequestException> { confirmation.await() }
        assertEquals(BrowserError.APPROVAL_TIMEOUT, failure.code)
    }
}
