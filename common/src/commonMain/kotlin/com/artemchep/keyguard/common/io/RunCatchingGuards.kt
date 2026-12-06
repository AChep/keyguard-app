package com.artemchep.keyguard.common.io

import arrow.core.throwIfFatal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * [runCatching] minus the two throwables that must never be swallowed: a
 * [CancellationException], because swallowing it keeps work running after its
 * scope died, and an [Error], because the process is no longer in a state this
 * code can reason about. Prefer it over a bare [runCatching] anywhere a failure
 * is meant to degrade into a value.
 */
inline fun <R> runCatchingNonFatal(block: () -> R): Result<R> =
    runCatching(block).onFailure(Throwable::throwIfFatalOrCancellation)

/**
 * [runCatching] for suspending work that may end with a [CancellationException] of
 * its own, such as a network library ending a broken connection: that one becomes
 * a failure like any other. The cancellation of the caller, and a fatal error,
 * still propagate; a fatal error does even if the caller was cancelled too.
 */
suspend inline fun <R> runCatchingUnlessCancelled(block: () -> R): Result<R> =
    runCatching(block).onFailure { e ->
        if (e !is CancellationException) e.throwIfFatal()
        currentCoroutineContext().ensureActive()
    }

/**
 * Runs [close], also if the caller is cancelled, and ignores a failure of it: a resource that
 * fails to close must not hide how what used it ended. A fatal error still propagates.
 */
suspend fun closeQuietly(close: suspend () -> Unit) {
    withContext(NonCancellable) {
        runCatchingUnlessCancelled { close() }
    }
}

/**
 * [runCatchingNonFatal] with exactly two deliberate exceptions: a
 * [StackOverflowError] and an [OutOfMemoryError] become failures instead of
 * propagating.
 *
 * **Only for a boundary that parses a whole document supplied by another
 * application**, where attacker-controlled nesting or an oversized payload
 * provokes either one on otherwise well-formed input and the half-built result
 * is discarded whole. Anywhere else both mean the process is broken, so call
 * sites are allow-listed by the `ForbiddenImport` entry in
 * `config/detekt/detekt.yml`.
 */
inline fun <R> runCatchingUntrustedInput(block: () -> R): Result<R> =
    runCatching(block).onFailure { e ->
        if (e.isHostileInputError()) {
            return@onFailure
        }
        e.throwIfFatalOrCancellation()
    }

/**
 * The two [Error]s that [runCatchingUntrustedInput] — and nothing else —
 * treats as a property of the input rather than of the process.
 *
 * `expect` because `StackOverflowError` has no common-stdlib name: on the JVM it
 * is `java.lang.StackOverflowError`, while Kotlin/Native traps a blown stack in
 * the OS rather than raising anything catchable, so only the heap half of the
 * pair is representable there.
 */
@PublishedApi
internal expect fun Throwable.isHostileInputError(): Boolean
