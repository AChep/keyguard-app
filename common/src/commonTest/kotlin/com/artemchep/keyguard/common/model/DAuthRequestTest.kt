package com.artemchep.keyguard.common.model

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class DAuthRequestTest {
    private val creationDate = Instant.parse("2026-12-01T10:00:00Z")

    private val request = DAuthRequest(
        id = "request-1",
        accountId = AccountId("account-a"),
        deviceType = "Linux",
        ipAddress = null,
        creationDate = creationDate,
        responseDate = null,
        fingerprint = "a-b-c-d-e",
    )

    @Test
    fun `request accepts an answer until its lifetime ends`() {
        val lastMoment = creationDate + DAuthRequest.LIFETIME - 1.milliseconds

        assertFalse(request.isExpired(lastMoment))
    }

    @Test
    fun `request expires once its lifetime ends`() {
        val end = creationDate + DAuthRequest.LIFETIME

        assertTrue(request.isExpired(end))
    }
}
