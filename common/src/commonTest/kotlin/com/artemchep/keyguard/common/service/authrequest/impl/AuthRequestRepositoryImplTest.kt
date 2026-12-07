package com.artemchep.keyguard.common.service.authrequest.impl

import arrow.core.Either
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.service.authrequest.AuthRequestRemoteDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class AuthRequestRepositoryImplTest {
    private val accountId = AccountId("account-a")

    private val request = DAuthRequest(
        id = "request-1",
        accountId = accountId,
        requestDeviceIdentifier = "device-1",
        deviceType = "Linux",
        ipAddress = null,
        // The repository drops the expired requests by the wall clock.
        creationDate = Clock.System.now() - 1.minutes,
        responseDate = null,
        approved = false,
        publicKey = "key-1",
        fingerprint = "a-b-c-d-e",
    )

    private val remoteDataSource = FakeAuthRequestRemoteDataSource()

    private val repository = AuthRequestRepositoryImpl(remoteDataSource)

    @Test
    fun `refresh keeps only the pending requests`() = runTest {
        val answered = request.copy(
            id = "request-2",
            requestDeviceIdentifier = "device-2",
            responseDate = Clock.System.now(),
        )
        remoteDataSource.requests = listOf(request, answered)

        val requests = repository.refresh(accountId)

        assertEquals(listOf(request), requests)
        assertEquals(Either.Right(listOf(request)), repository.state.value[accountId])
    }

    @Test
    fun `a failed refresh keeps the error in the state and throws it`() = runTest {
        val error = IllegalStateException("offline")
        remoteDataSource.error = error

        val e = assertFailsWith<IllegalStateException> {
            repository.refresh(accountId)
        }

        assertSame(error, e)
        assertEquals(Either.Left(error), repository.state.value[accountId])
    }

    @Test
    fun `observe loads the requests at once`() = runTest {
        remoteDataSource.requests = listOf(request)

        val result = repository.observe(accountId).first()

        assertEquals(Either.Right(listOf(request)), result)
        assertEquals(1, remoteDataSource.calls)
    }

    @Test
    fun `observe emits a refresh made elsewhere`() = runTest {
        remoteDataSource.requests = listOf(request)
        val results = mutableListOf<Either<Throwable, List<DAuthRequest>>>()
        backgroundScope.launch {
            repository.observe(accountId).collect { results += it }
        }
        runCurrent()

        remoteDataSource.requests = emptyList()
        repository.refresh(accountId)
        runCurrent()

        val expected = listOf<Either<Throwable, List<DAuthRequest>>>(
            Either.Right(listOf(request)),
            Either.Right(emptyList()),
        )
        assertEquals(expected, results)
    }

    @Test
    fun `observe loads the requests again every few minutes`() = runTest {
        backgroundScope.launch {
            repository.observe(accountId).collect()
        }
        runCurrent()
        assertEquals(1, remoteDataSource.calls)

        advanceTimeBy(5.minutes)
        runCurrent()

        assertEquals(2, remoteDataSource.calls)
    }
}

private class FakeAuthRequestRemoteDataSource : AuthRequestRemoteDataSource {
    var requests: List<DAuthRequest> = emptyList()

    var error: Throwable? = null

    var calls = 0

    override suspend fun list(
        accountId: AccountId,
    ): List<DAuthRequest> {
        calls += 1
        error?.let { throw it }
        return requests
    }
}
