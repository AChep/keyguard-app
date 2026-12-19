package com.artemchep.keyguard.common.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class DAuthRequestTest {
    private val creationDate = Instant.parse("2026-12-01T10:00:00Z")

    private val request = DAuthRequest(
        id = "request-1",
        accountId = AccountId("account-a"),
        requestDeviceIdentifier = "device-1",
        deviceType = "Linux",
        ipAddress = null,
        creationDate = creationDate,
        responseDate = null,
        approved = false,
        publicKey = "key-1",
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

    @Test
    fun `shown request stays pending while the server lists it with the same key`() {
        val status = request.status(
            pending = listOf(request),
            now = creationDate,
        )

        assertEquals(DAuthRequest.Status.PENDING, status)
    }

    @Test
    fun `shown request changes once the server lists another key`() {
        val latest = request.copy(
            publicKey = "key-2",
            fingerprint = "f-g-h-i-j",
        )

        val status = request.status(
            pending = listOf(latest),
            now = creationDate,
        )

        assertEquals(DAuthRequest.Status.CHANGED, status)
    }

    @Test
    fun `another key wins over the expiry`() {
        val latest = request.copy(publicKey = "key-2")

        val status = request.status(
            pending = listOf(latest),
            now = creationDate + DAuthRequest.LIFETIME,
        )

        assertEquals(DAuthRequest.Status.CHANGED, status)
    }

    @Test
    fun `shown request expires with its lifetime`() {
        val status = request.status(
            pending = listOf(request),
            now = creationDate + DAuthRequest.LIFETIME,
        )

        assertEquals(DAuthRequest.Status.EXPIRED, status)
    }

    @Test
    fun `shown request expires with its lifetime once the server drops it`() {
        val status = request.status(
            pending = emptyList(),
            now = creationDate + DAuthRequest.LIFETIME,
        )

        assertEquals(DAuthRequest.Status.EXPIRED, status)
    }

    @Test
    fun `shown request is superseded once its device asks again`() {
        val newer = request.copy(
            id = "request-2",
            creationDate = creationDate + 1.minutes,
            publicKey = "key-2",
        )

        val status = request.status(
            pending = listOf(newer),
            now = creationDate + 1.minutes,
        )

        assertEquals(DAuthRequest.Status.SUPERSEDED, status)
    }

    @Test
    fun `shown request is closed once the server no longer lists it`() {
        val status = request.status(
            pending = emptyList(),
            now = creationDate + 1.minutes,
        )

        assertEquals(DAuthRequest.Status.CLOSED, status)
    }

    @Test
    fun `a newer request of another device does not supersede the shown one`() {
        val other = request.copy(
            id = "request-2",
            requestDeviceIdentifier = "device-2",
            creationDate = creationDate + 1.minutes,
        )

        val status = request.status(
            pending = listOf(other),
            now = creationDate + 1.minutes,
        )

        assertEquals(DAuthRequest.Status.CLOSED, status)
    }

    @Test
    fun `a request without a device identifier is never superseded`() {
        val shown = request.copy(requestDeviceIdentifier = null)
        val newer = shown.copy(
            id = "request-2",
            creationDate = creationDate + 1.minutes,
        )

        val status = shown.status(
            pending = listOf(newer),
            now = creationDate + 1.minutes,
        )

        assertEquals(DAuthRequest.Status.CLOSED, status)
    }

    @Test
    fun `pending requests keep only the newest request of each device`() {
        val older = request.copy(id = "request-older")
        val newer = request.copy(
            id = "request-newer",
            creationDate = creationDate + 1.minutes,
        )
        val other = request.copy(
            id = "request-other",
            requestDeviceIdentifier = "device-2",
            creationDate = creationDate + 2.minutes,
        )

        val pending = listOf(older, newer, other)
            .filterPending(now = creationDate + 3.minutes)

        assertEquals(listOf("request-other", "request-newer"), pending.map { it.id })
    }

    @Test
    fun `pending requests drop a device whose newest request is answered`() {
        val older = request.copy(id = "request-older")
        val newer = request.copy(
            id = "request-newer",
            creationDate = creationDate + 1.minutes,
            responseDate = creationDate + 2.minutes,
        )

        val pending = listOf(older, newer)
            .filterPending(now = creationDate + 3.minutes)

        assertEquals(emptyList(), pending)
    }

    @Test
    fun `pending requests drop the approved ones`() {
        val approved = request.copy(approved = true)

        val pending = listOf(approved)
            .filterPending(now = creationDate + 1.minutes)

        assertEquals(emptyList(), pending)
    }

    @Test
    fun `pending requests drop the expired ones`() {
        val pending = listOf(request)
            .filterPending(now = creationDate + DAuthRequest.LIFETIME)

        assertEquals(emptyList(), pending)
    }

    @Test
    fun `pending requests keep each request without a device identifier`() {
        val first = request.copy(
            id = "request-1",
            requestDeviceIdentifier = null,
        )
        val second = request.copy(
            id = "request-2",
            requestDeviceIdentifier = null,
            creationDate = creationDate + 1.minutes,
        )

        val pending = listOf(first, second)
            .filterPending(now = creationDate + 2.minutes)

        assertEquals(listOf("request-2", "request-1"), pending.map { it.id })
    }
}
