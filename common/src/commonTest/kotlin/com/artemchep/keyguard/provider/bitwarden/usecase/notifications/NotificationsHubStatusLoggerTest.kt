package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.api.NotificationsHubClosedException
import com.artemchep.keyguard.test.LogEntry
import com.artemchep.keyguard.test.RecordingLogRepository
import com.artemchep.keyguard.util.signalr.HubConnectionHttpException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class NotificationsHubStatusLoggerTest {
    private val logRepository = RecordingLogRepository()

    private val recorded = mutableListOf<Throwable>()

    private val logger = NotificationsHubStatusLogger(
        logRepository = logRepository,
        tag = TAG,
        recordException = { recorded += it },
    )

    @Test
    fun `a failure that repeats is logged once`() {
        repeat(10) {
            logger.log(waiting(rejected(HttpStatusCode.Forbidden)))
        }

        assertEquals(
            listOf(
                LogEntry(
                    tag = TAG,
                    message = "Hub unavailable (Rejected, HTTP 403), retrying in 5m: HubConnectionHttpException",
                    level = LogLevel.WARNING,
                ),
            ),
            logRepository.entries,
        )
    }

    @Test
    fun `a failure with another code is logged again`() {
        logger.log(waiting(rejected(HttpStatusCode.Forbidden)))
        logger.log(waiting(rejected(HttpStatusCode.NotFound)))
        logger.log(waiting(rejected(HttpStatusCode.NotFound)))

        assertEquals(
            listOf(
                "Hub unavailable (Rejected, HTTP 403), retrying in 5m: HubConnectionHttpException",
                "Hub unavailable (Rejected, HTTP 404), retrying in 5m: HubConnectionHttpException",
            ),
            logRepository.messages,
        )
    }

    @Test
    fun `a failure of another kind with the same code is logged again`() {
        logger.log(waiting(NotificationsHubFailure.Unauthorized))
        logger.log(
            waiting(
                NotificationsHubFailure.Rejected(
                    code = HttpStatusCode.Unauthorized.value,
                    cause = IOException(),
                ),
            ),
        )

        assertEquals(
            listOf(
                "Hub unavailable (Unauthorized, HTTP 401), retrying in 5m",
                "Hub unavailable (Rejected, HTTP 401), retrying in 5m: IOException",
            ),
            logRepository.messages,
        )
    }

    @Test
    fun `a connection after a logged failure is logged and resets the deduplication`() {
        logger.log(waiting(rejected(HttpStatusCode.Forbidden)))
        logger.log(NotificationsHubStatus.Connected)
        logger.log(waiting(rejected(HttpStatusCode.Forbidden)))

        assertEquals(
            listOf(
                LogLevel.WARNING to "Hub unavailable (Rejected, HTTP 403), retrying in 5m: HubConnectionHttpException",
                LogLevel.INFO to "Hub reconnected",
                LogLevel.WARNING to "Hub unavailable (Rejected, HTTP 403), retrying in 5m: HubConnectionHttpException",
            ),
            logRepository.entries.map { it.level to it.message },
        )
    }

    @Test
    fun `a connection without a logged failure is not logged`() {
        logger.log(NotificationsHubStatus.Connected)
        logger.log(NotificationsHubStatus.Connected)

        assertTrue(logRepository.entries.isEmpty())
    }

    @Test
    fun `connecting is never logged`() {
        logger.log(NotificationsHubStatus.Connecting)
        logger.log(waiting(rejected(HttpStatusCode.Forbidden)))
        repeat(5) {
            logger.log(NotificationsHubStatus.Connecting)
        }

        assertEquals(1, logRepository.entries.size)
    }

    @Test
    fun `the levels follow the failure kind`() {
        logger.log(waiting(transient(IOException())))
        logger.log(waiting(NotificationsHubFailure.Unauthorized))
        logger.log(waiting(rejected(HttpStatusCode.Forbidden)))
        logger.log(NotificationsHubStatus.Connected)

        assertEquals(
            listOf(LogLevel.INFO, LogLevel.WARNING, LogLevel.WARNING, LogLevel.INFO),
            logRepository.entries.map { it.level },
        )
    }

    @Test
    fun `the message carries the types and the code but not the exception messages`() {
        val url = "https://vault.example.com/notifications/hub?id=user@example.com"
        val cause = IllegalStateException(
            "Expected HTTP 101 response but was '403 Forbidden' from $url",
            IOException("Failed to connect to $url"),
        )
        logger.log(
            waiting(
                failure = NotificationsHubFailure.Rejected(
                    code = HttpStatusCode.Forbidden.value,
                    cause = cause,
                ),
            ),
        )
        logger.log(
            waiting(
                failure = NotificationsHubFailure.Rejected(
                    code = BitwardenService.Error.CODE_UNKNOWN,
                    cause = NotificationsHubClosedException(
                        error = "Bye $url",
                        allowReconnect = false,
                    ),
                ),
            ),
        )

        assertEquals(
            listOf(
                "Hub unavailable (Rejected, HTTP 403), retrying in 5m: IllegalStateException <- IOException",
                "Hub unavailable (Rejected), retrying in 5m: NotificationsHubClosedException",
            ),
            logRepository.messages,
        )
        assertFalse(logRepository.messages.any { "example.com" in it })
    }

    @Test
    fun `codes that are not http statuses are left out`() {
        logger.log(
            waiting(
                failure = NotificationsHubFailure.Transient(
                    code = BitwardenService.Error.CODE_UNKNOWN_HOST,
                    cause = IOException(),
                ),
                delay = 1.seconds,
            ),
        )
        logger.log(
            waiting(
                failure = NotificationsHubFailure.Transient(
                    code = BitwardenService.Error.CODE_UNKNOWN,
                    cause = null,
                ),
                delay = 2.seconds,
            ),
        )

        assertEquals(
            listOf(
                "Hub unavailable (Transient), retrying in 1s: IOException",
                "Hub unavailable (Transient), retrying in 2s",
            ),
            logRepository.messages,
        )
    }

    @Test
    fun `the delay is rounded to seconds`() {
        logger.log(waiting(rejected(HttpStatusCode.Forbidden), delay = 1_200.milliseconds))
        logger.log(waiting(rejected(HttpStatusCode.NotFound), delay = 4.minutes + 36_600.milliseconds))

        assertEquals(
            listOf(
                "Hub unavailable (Rejected, HTTP 403), retrying in 1s: HubConnectionHttpException",
                "Hub unavailable (Rejected, HTTP 404), retrying in 4m 37s: HubConnectionHttpException",
            ),
            logRepository.messages,
        )
    }

    @Test
    fun `an unexpected failure is recorded once per exception class`() {
        val first = IllegalStateException("first")
        repeat(3) {
            logger.log(waiting(transient(first)))
        }
        val second = IllegalArgumentException("second")
        logger.log(waiting(transient(second)))
        logger.log(NotificationsHubStatus.Connected)
        logger.log(waiting(transient(IllegalStateException("third"))))
        logger.log(waiting(transient(IllegalArgumentException("fourth"))))

        assertEquals(listOf<Throwable>(first, second), recorded)
    }

    @Test
    fun `expected failures are never recorded`() {
        val failures = listOf(
            transient(null),
            transient(CancellationException("Engine closed")),
            NotificationsHubFailure.Transient(
                code = BitwardenService.Error.CODE_UNKNOWN_HOST,
                cause = IOException(),
            ),
            NotificationsHubFailure.Transient(
                code = HttpStatusCode.BadGateway.value,
                cause = IOException(),
            ),
            NotificationsHubFailure.Unauthorized,
            rejected(HttpStatusCode.Forbidden),
            NotificationsHubFailure.Rejected(
                code = BitwardenService.Error.CODE_UNKNOWN,
                cause = IllegalStateException(),
            ),
        )
        failures.forEach { failure ->
            logger.log(waiting(failure))
        }

        assertTrue(recorded.isEmpty(), "Recorded: $recorded")
    }

    @Test
    fun `network and server events are never recorded`() {
        val failures = listOf(
            transient(
                NotificationsHubClosedException(
                    error = null,
                    allowReconnect = true,
                ),
            ),
            transient(IOException("Connection reset")),
            transient(IllegalStateException("Failed", IOException("Connection reset"))),
            transient(
                IllegalStateException(
                    "Failed",
                    NotificationsHubClosedException(
                        error = "Server restarts",
                        allowReconnect = true,
                    ),
                ),
            ),
        )
        failures.forEach { failure ->
            logger.log(waiting(failure))
        }

        assertTrue(recorded.isEmpty(), "Recorded: $recorded")
    }

    @Test
    fun `an unknown exception without an io cause is still recorded once`() {
        val first = IllegalStateException("Failed", IllegalArgumentException("Bad frame"))
        logger.log(waiting(transient(IOException("Connection reset"))))
        logger.log(waiting(transient(first)))
        logger.log(waiting(transient(IllegalStateException("Failed again"))))

        assertEquals(listOf<Throwable>(first), recorded)
    }

    private companion object {
        const val TAG = "Notifications"

        fun waiting(
            failure: NotificationsHubFailure,
            delay: Duration = 5.minutes,
        ) = NotificationsHubStatus.Waiting(
            delay = delay,
            failure = failure,
        )

        fun rejected(status: HttpStatusCode) = NotificationsHubFailure.Rejected(
            code = status.value,
            cause = HubConnectionHttpException(status, status.description),
        )

        fun transient(cause: Throwable?) = NotificationsHubFailure.Transient(
            code = BitwardenService.Error.CODE_UNKNOWN,
            cause = cause,
        )
    }
}
