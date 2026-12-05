package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.common.exception.isIoException
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.causeTypeChain
import com.artemchep.keyguard.common.util.causeChain
import com.artemchep.keyguard.common.util.isHttpStatusCode
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.platform.recordException
import com.artemchep.keyguard.provider.bitwarden.api.NotificationsHubClosedException
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToLong
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * Turns the [NotificationsHubStatus] updates of one supervisor into
 * diagnostics that stay quiet while the hub keeps failing the same way:
 *
 * - a failure is logged when its kind or code differs from the last
 *   logged failure;
 * - a connection is logged only when it follows a logged failure, and
 *   ends the deduplication, so the next failure is logged again;
 * - [NotificationsHubStatus.Connecting] is never logged;
 * - an unexpected failure, a [NotificationsHubFailure.Transient] one with
 *   an unknown code and a cause, is passed to [recordException] once per
 *   exception class. A cause whose chain holds an I/O exception or a
 *   [NotificationsHubClosedException] is an expected network or server
 *   event and is never recorded.
 *
 * A log line carries the failure kind, the HTTP status code, the delay
 * before the next attempt and the exception types, never the exception
 * messages: exported logs must not carry names or URLs.
 *
 * Not thread-safe, use one instance per supervisor.
 */
internal class NotificationsHubStatusLogger(
    private val logRepository: LogRepository,
    private val tag: String,
    private val recordException: (Throwable) -> Unit = ::recordException,
) {
    /** What the deduplication of failures compares. */
    private data class FailureKey(
        val kind: KClass<out NotificationsHubFailure>,
        val code: Int,
    )

    private var lastLoggedFailure: FailureKey? = null

    private val recordedExceptionTypes = mutableSetOf<KClass<out Throwable>>()

    fun log(status: NotificationsHubStatus) {
        when (status) {
            is NotificationsHubStatus.Connecting -> Unit
            is NotificationsHubStatus.Connected -> logConnected()
            is NotificationsHubStatus.Waiting -> {
                logFailure(status)
                recordUnexpected(status.failure)
            }
        }
    }

    private fun logConnected() {
        if (lastLoggedFailure == null) {
            // The first connection, or a connection after
            // failures that were not logged.
            return
        }
        lastLoggedFailure = null
        logRepository.post(
            tag = tag,
            message = "Hub reconnected",
            level = LogLevel.INFO,
        )
    }

    private fun logFailure(status: NotificationsHubStatus.Waiting) {
        val failure = status.failure
        val key = FailureKey(
            kind = failure::class,
            code = failure.code,
        )
        if (key == lastLoggedFailure) {
            return
        }
        lastLoggedFailure = key

        val level = when (failure) {
            is NotificationsHubFailure.Transient -> LogLevel.INFO
            is NotificationsHubFailure.Unauthorized,
            is NotificationsHubFailure.Rejected,
                -> LogLevel.WARNING
        }
        logRepository.post(
            tag = tag,
            message = formatFailure(
                failure = failure,
                delay = status.delay,
            ),
            level = level,
        )
    }

    private fun recordUnexpected(failure: NotificationsHubFailure) {
        val cause = failure.unexpectedCauseOrNull()
            ?: return
        if (recordedExceptionTypes.add(cause::class)) {
            recordException(cause)
        }
    }
}

/**
 * Returns the cause of a [NotificationsHubFailure.Transient] failure with
 * an unknown code, or `null` when there is none or it is an expected
 * event: a cancellation, or a chain that holds an I/O exception or a
 * [NotificationsHubClosedException].
 */
private fun NotificationsHubFailure.unexpectedCauseOrNull(): Throwable? {
    val cause = cause
        ?.takeIf { this is NotificationsHubFailure.Transient && code == BitwardenService.Error.CODE_UNKNOWN }
        ?: return null
    val expected = cause is CancellationException ||
            cause.causeChain().any {
                it is NotificationsHubClosedException || it.isIoException()
            }
    return cause.takeUnless { expected }
}

private fun formatFailure(
    failure: NotificationsHubFailure,
    delay: Duration,
): String = buildString {
    append("Hub unavailable (")
    append(failure.kindName)
    if (failure.code.isHttpStatusCode()) {
        append(", HTTP ")
        append(failure.code)
    }
    append("), retrying in ")
    append(delay.roundToSeconds())
    failure.cause?.let { cause ->
        append(": ")
        append(cause.causeTypeChain())
    }
}

// Not the class names: minification may rename them.
private val NotificationsHubFailure.kindName: String
    get() = when (this) {
        is NotificationsHubFailure.Transient -> "Transient"
        is NotificationsHubFailure.Unauthorized -> "Unauthorized"
        is NotificationsHubFailure.Rejected -> "Rejected"
    }

private fun Duration.roundToSeconds(): Duration =
    toDouble(DurationUnit.SECONDS).roundToLong().seconds
