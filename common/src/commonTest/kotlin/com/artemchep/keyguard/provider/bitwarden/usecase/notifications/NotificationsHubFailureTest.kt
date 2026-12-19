package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.util.CodeException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.api.NotificationsHubClosedException
import com.artemchep.keyguard.util.signalr.HubConnectionHttpException
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class NotificationsHubFailureTest {
    @Test
    fun `hub 401 is unauthorized`() {
        val e = HubConnectionHttpException(HttpStatusCode.Unauthorized, "Unauthorized")

        assertSame(NotificationsHubFailure.Unauthorized, classifyNotificationsHubFailure(e))
    }

    @Test
    fun `wrapped 401 is unauthorized`() {
        val e = IllegalStateException(CodeException(401))

        assertSame(NotificationsHubFailure.Unauthorized, classifyNotificationsHubFailure(e))
    }

    @Test
    fun `answers other than an upgrade are rejected`() {
        listOf(403, 404, 400, 200).forEach { code ->
            listOf(
                CodeException(code),
                HubConnectionHttpException(HttpStatusCode.fromValue(code), "HTTP $code"),
                HttpException(HttpStatusCode.fromValue(code), "HTTP $code", null),
            ).forEach { e ->
                assertEquals(
                    NotificationsHubFailure.Rejected(code = code, cause = e),
                    classifyNotificationsHubFailure(e),
                    message = "${e::class.simpleName} $code",
                )
            }
        }
    }

    @Test
    fun `retryable statuses are transient`() {
        listOf(408, 429, 500, 503).forEach { code ->
            listOf(
                CodeException(code),
                HubConnectionHttpException(HttpStatusCode.fromValue(code), "HTTP $code"),
            ).forEach { e ->
                assertEquals(
                    NotificationsHubFailure.Transient(code = code, cause = e),
                    classifyNotificationsHubFailure(e),
                    message = "${e::class.simpleName} $code",
                )
            }
        }
    }

    @Test
    fun `internal error codes are transient`() {
        listOf(
            BitwardenService.Error.CODE_UNKNOWN_HOST,
            BitwardenService.Error.CODE_PROTOCOL_EXCEPTION,
            BitwardenService.Error.CODE_DECODING_FAILED,
        ).forEach { code ->
            val e = CodeException(code)

            assertEquals(
                NotificationsHubFailure.Transient(code = code, cause = e),
                classifyNotificationsHubFailure(e),
            )
        }
    }

    @Test
    fun `unknown exception is transient`() {
        val e = IllegalStateException("Boom")

        assertEquals(
            NotificationsHubFailure.Transient(
                code = BitwardenService.Error.CODE_UNKNOWN,
                cause = e,
            ),
            classifyNotificationsHubFailure(e),
        )
    }

    @Test
    fun `close that allows reconnect is transient`() {
        val e = NotificationsHubClosedException(
            error = "Restarting",
            allowReconnect = true,
        )

        assertEquals(
            NotificationsHubFailure.Transient(
                code = BitwardenService.Error.CODE_UNKNOWN,
                cause = e,
            ),
            classifyNotificationsHubFailure(e),
        )
    }

    @Test
    fun `close that forbids reconnect is rejected`() {
        val e = NotificationsHubClosedException(
            error = null,
            allowReconnect = false,
        )

        assertEquals(
            NotificationsHubFailure.Rejected(
                code = BitwardenService.Error.CODE_UNKNOWN,
                cause = e,
            ),
            classifyNotificationsHubFailure(e),
        )
    }
}
