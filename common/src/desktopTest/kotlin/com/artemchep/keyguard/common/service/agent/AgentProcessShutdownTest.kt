package com.artemchep.keyguard.common.service.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AgentProcessShutdownTest {
    @Test
    fun `normal EOF gives the helper time to exit before IPC closes`() {
        val process = ShutdownProcess(exitAt = ShutdownProcess.EOF)
        val server = Job()

        stopAgentProcess(process, CoroutineScope(server)) {
            assertFalse(process.isAlive)
            assertTrue(server.isActive)
        }

        assertTrue(server.isCancelled)
        assertEquals(listOf("close", "wait"), process.actions)
    }

    @Test
    fun `interrupting any wait preserves its deadline and restores interruption after cleanup`() {
        for (phase in ShutdownProcess.EOF..ShutdownProcess.FORCE) {
            val process = ShutdownProcess(exitAt = ShutdownProcess.FORCE, interruptAt = phase)
            val server = Job()
            var closed = false
            try {
                stopAgentProcess(process, CoroutineScope(server)) {
                    assertFalse(Thread.currentThread().isInterrupted)
                    assertFalse(process.isAlive)
                    closed = true
                }

                assertTrue(Thread.interrupted())
                assertTrue(closed)
                assertTrue(server.isCancelled)
                assertEquals(listOf("close", "wait", "destroy", "wait", "force", "wait"), process.actions)
                assertTrue(process.retryNanos in 1L until process.interruptedWaitNanos)
            } finally {
                Thread.interrupted()
            }
        }
    }

    @Test
    fun `endpoint failure still cancels server jobs and preserves the startup failure`() = runTest {
        val server = Job()
        val scope = CoroutineScope(coroutineContext + server)
        val serving = scope.launch { awaitCancellation() }
        val startup = IOException("startup")
        val close = IOException("close")
        val failure = assertFailsWith<IOException> {
            withAgentStartupCleanup(stop = {
                stopAgentProcess(null, scope) { throw close }
            }) {
                throw startup
            }
        }

        assertSame(startup, failure)
        assertSame(close, failure.suppressedExceptions.single())
        assertTrue(serving.isCancelled)
        server.join()
    }

    @Test
    fun `fatal errors and cancellation escape ordinary startup failures`() {
        for (cleanup in listOf(LinkageError("fatal"), CancellationException("cancelled"))) {
            val startup = IOException("startup")
            val failure = assertFailsWith<Throwable> {
                withAgentStartupCleanup(stop = { throw cleanup }) { throw startup }
            }
            assertSame(cleanup, failure)
            assertSame(startup, failure.suppressedExceptions.single())
        }
    }

    @Test
    fun `an interrupted startup restores the flag after stop`() {
        try {
            var stopped = false
            assertFailsWith<InterruptedException> {
                withAgentStartupCleanup(stop = { stopped = true }) { throw InterruptedException() }
            }
            assertTrue(stopped)
            assertTrue(Thread.interrupted())
        } finally {
            Thread.interrupted()
        }
    }
}

/** A ready agent that can refuse either shutdown signal without using real time. */
internal class ShutdownProcess(
    var exitAt: Int?,
    private var interruptAt: Int? = null,
) : Process() {
    val actions = mutableListOf<String>()
    var interruptedWaitNanos = 0L
    var retryNanos = 0L
    private var phase = EOF
    private val exit = CompletableFuture<Process>()
    private val stdin = object : ByteArrayOutputStream() {
        override fun close() {
            actions += "close"
            phase = EOF
        }
    }

    override fun getOutputStream() = stdin

    override fun getInputStream(): InputStream =
        ByteArrayInputStream("$AGENT_STARTUP_READY_RECORD\n".encodeToByteArray())

    override fun getErrorStream(): InputStream = InputStream.nullInputStream()

    override fun pid() = 123L

    override fun onExit(): CompletableFuture<Process> = exit

    override fun isAlive() = !exit.isDone

    override fun exitValue() = if (isAlive) throw IllegalThreadStateException() else 0

    override fun waitFor(): Int = error("Unexpected unbounded wait")

    override fun waitFor(
        timeout: Long,
        unit: TimeUnit,
    ): Boolean {
        if (phase == interruptAt) {
            interruptAt = null
            interruptedWaitNanos = unit.toNanos(timeout)
            throw InterruptedException()
        }
        if (interruptedWaitNanos != 0L && retryNanos == 0L) retryNanos = unit.toNanos(timeout)
        actions += "wait"
        if (phase == exitAt) exit.complete(this)
        return !isAlive
    }

    override fun destroy() {
        actions += "destroy"
        phase = DESTROY
    }

    override fun destroyForcibly(): Process {
        actions += "force"
        phase = FORCE
        return this
    }

    companion object {
        const val EOF = 0
        const val DESTROY = 1
        const val FORCE = 2
    }
}
