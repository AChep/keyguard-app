package com.artemchep.keyguard.common.service.agent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import java.io.IOException
import java.util.concurrent.TimeUnit

private val AGENT_STOP_WAIT_NANOS = TimeUnit.SECONDS.toNanos(3)

/** Release even a partially started agent without losing the startup diagnostic. */
@Suppress("TooGenericExceptionCaught") // Every failed start needs cleanup, including cancellation.
inline fun <T> withAgentStartupCleanup(stop: () -> Unit, start: () -> T): T =
    try {
        start()
    } catch (failure: Throwable) {
        val cleanup = runCatching(stop).exceptionOrNull()
        if (failure is InterruptedException || cleanup is InterruptedException) Thread.currentThread().interrupt()
        throw if (cleanup == null) failure else combineAgentFailures(failure, cleanup)
    }

/**
 * Give the helper a chance to remove its public socket on stdin EOF while IPC
 * still works. Close the private endpoint before cancelling its server and drains.
 * The caller keeps the process for a later stop if it survives forced termination.
 * A surviving helper can still hold its output pipes open, delaying completion
 * of the cancelled drain jobs until the helper exits.
 */
fun stopAgentProcess(
    process: Process?,
    scope: CoroutineScope?,
    closeIpc: () -> Unit,
) {
    val shutdown = AgentShutdown()
    try {
        if (process != null) shutdown.terminate(process)
    } finally {
        shutdown.attempt(closeIpc)
        shutdown.attempt { scope?.cancel() }
        if (shutdown.interrupted) Thread.currentThread().interrupt()
    }
    shutdown.failure?.let { throw it }
}

private class AgentShutdown {
    var interrupted = Thread.interrupted()
        private set
    var failure: Throwable? = null
        private set

    fun terminate(process: Process) {
        attempt {
            try {
                process.outputStream.close()
            } catch (_: IOException) {
                // A helper that already closed its end needs no EOF signal.
            }
        }
        if (awaitExit(process)) return
        attempt { process.destroy() }
        if (awaitExit(process)) return
        attempt { process.destroyForcibly() }
        if (!awaitExit(process)) {
            attempt { check(!process.isAlive) { "Agent process did not terminate" } }
        }
    }

    private fun awaitExit(process: Process): Boolean {
        val deadline = System.nanoTime() + AGENT_STOP_WAIT_NANOS
        var exited = false
        attempt {
            var remaining = AGENT_STOP_WAIT_NANOS
            while (remaining > 0L) {
                try {
                    exited = process.waitFor(remaining, TimeUnit.NANOSECONDS)
                    break
                } catch (_: InterruptedException) {
                    // Keep the original deadline even if this thread is interrupted repeatedly.
                    interrupted = true
                    remaining = deadline - System.nanoTime()
                }
            }
        }
        return exited
    }

    // A failed escalation or endpoint close must not skip the remaining cleanup.
    @Suppress("TooGenericExceptionCaught")
    fun attempt(block: () -> Unit) {
        try {
            block()
        } catch (e: InterruptedException) {
            interrupted = true
        } catch (e: Throwable) {
            failure = combineAgentFailures(failure, e)
        }
    }
}
