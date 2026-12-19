package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The OkHttp engine reports a failed WebSocket upgrade with any status but 401
 * as a [ProtocolException] that carries the status only in its message.
 */
class NotificationsHubFailureJvmTest {
    @Test
    fun `okhttp upgrade failures are classified by the status in the message`() {
        val cases = listOf<Pair<String, (Throwable) -> NotificationsHubFailure>>(
            "403 Forbidden" to { e -> NotificationsHubFailure.Rejected(code = 403, cause = e) },
            "200 OK" to { e -> NotificationsHubFailure.Rejected(code = 200, cause = e) },
            "401 Unauthorized" to { NotificationsHubFailure.Unauthorized },
            "502 Bad Gateway" to { e -> NotificationsHubFailure.Transient(code = 502, cause = e) },
        )
        cases.forEach { (status, expected) ->
            val e = ProtocolException("Expected HTTP 101 response but was '$status'")

            assertEquals(expected(e), classifyNotificationsHubFailure(e), message = status)
        }
    }

    @Test
    fun `protocol exception without a status is transient`() {
        val e = ProtocolException("Unexpected frame")

        assertEquals(
            NotificationsHubFailure.Transient(
                code = BitwardenService.Error.CODE_PROTOCOL_EXCEPTION,
                cause = e,
            ),
            classifyNotificationsHubFailure(e),
        )
    }

    @Test
    fun `network failures are transient`() {
        listOf(
            UnknownHostException("example.com"),
            SocketTimeoutException("timeout"),
        ).forEach { e ->
            assertEquals(
                NotificationsHubFailure.Transient(
                    code = BitwardenService.Error.CODE_UNKNOWN_HOST,
                    cause = e,
                ),
                classifyNotificationsHubFailure(e),
            )
        }
    }
}
