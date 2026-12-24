package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.AuthRequestNotApprovableException
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class AuthRequestApprovalKeyTest {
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

    /** The public keys the user key was encrypted to. */
    private val encryptedTo = mutableListOf<String>()

    private val encryptUserKey: suspend (String) -> String = { publicKey ->
        encryptedTo += publicKey
        "encrypted-to-$publicKey"
    }

    @Test
    fun `approval encrypts to the shown key while the server lists the same key`() = runTest {
        val key = approvalKey(
            request = request,
            pending = listOf(request),
            now = creationDate,
            encryptUserKey = encryptUserKey,
        )

        assertEquals("encrypted-to-key-1", key)
        assertEquals(listOf("key-1"), encryptedTo)
    }

    @Test
    fun `approval refuses another key and encrypts nothing`() = runTest {
        val latest = request.copy(
            publicKey = "key-2",
            fingerprint = "f-g-h-i-j",
        )

        val e = assertFailsWith<AuthRequestNotApprovableException> {
            approvalKey(
                request = request,
                pending = listOf(latest),
                now = creationDate,
                encryptUserKey = encryptUserKey,
            )
        }

        assertEquals(DAuthRequest.Status.CHANGED, e.status)
        assertEquals(emptyList(), encryptedTo)
    }

    @Test
    fun `approval refuses an expired request and encrypts nothing`() = runTest {
        val e = assertFailsWith<AuthRequestNotApprovableException> {
            approvalKey(
                request = request,
                pending = listOf(request),
                now = creationDate + DAuthRequest.LIFETIME,
                encryptUserKey = encryptUserKey,
            )
        }

        assertEquals(DAuthRequest.Status.EXPIRED, e.status)
        assertEquals(emptyList(), encryptedTo)
    }

    @Test
    fun `approval refuses a superseded request and encrypts nothing`() = runTest {
        val newer = request.copy(
            id = "request-2",
            creationDate = creationDate + 1.minutes,
            publicKey = "key-2",
        )

        val e = assertFailsWith<AuthRequestNotApprovableException> {
            approvalKey(
                request = request,
                pending = listOf(newer),
                now = creationDate + 1.minutes,
                encryptUserKey = encryptUserKey,
            )
        }

        assertEquals(DAuthRequest.Status.SUPERSEDED, e.status)
        assertEquals(emptyList(), encryptedTo)
    }

    @Test
    fun `approval refuses a request the server no longer lists and encrypts nothing`() = runTest {
        val e = assertFailsWith<AuthRequestNotApprovableException> {
            approvalKey(
                request = request,
                pending = emptyList(),
                now = creationDate,
                encryptUserKey = encryptUserKey,
            )
        }

        assertEquals(DAuthRequest.Status.CLOSED, e.status)
        assertEquals(emptyList(), encryptedTo)
    }
}
