package com.artemchep.keyguard.common.service.gpgagent

import kotlinx.coroutines.CancellationException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GpgconfRunnerProcessTest {
    @Test
    fun `interrupted wait reaps a sleeping helper and restores the interrupt flag`() {
        withChild("sleep") { command, process ->
            Thread.currentThread().interrupt()
            assertFailsWith<InterruptedException> { GpgconfRunner().awaitResult(command, process) }
            assertFalse(process.isAlive)
            assertTrue(Thread.interrupted())
        }
    }

    @Test
    fun `noisy helper is stopped without waiting for EOF`() {
        withChild("overflow") { command, process ->
            val failure = assertFailsWith<IllegalStateException> { GpgconfRunner().awaitResult(command, process) }

            assertContains(failure.message.orEmpty(), "output exceeds")
            assertFalse(process.isAlive)
        }
    }

    @Test
    fun `normal exit preserves merged output and the exit code`() {
        withChild("complete") { command, process ->
            val result = GpgconfRunner().awaitResult(command, process)

            assertEquals(7, result.exitCode)
            assertTrue(result.output.endsWith("x".repeat(8192) + "diagnostic"))
        }
    }

    private fun withChild(
        mode: String,
        block: (List<String>, Process) -> Unit,
    ) {
        val classpath = listOf(GpgconfTestChild::class.java, Unit::class.java)
            .joinToString(File.pathSeparator) { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val command = listOf(java.toString(), "-cp", classpath, GpgconfTestChild::class.java.name, mode)
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        try {
            block(command, process)
        } finally {
            Thread.interrupted()
            if (process.isAlive) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
        }
    }
}

class GpgconfRunnerTest {
    @Test
    fun `failure closing stdin releases the pipe and reaps the helper`() {
        val failure = IOException("stdin")
        val cleanup = IOException("close")
        val process = GpgconfProcess(stdinFailure = failure, closeFailure = cleanup)

        val thrown = assertFailsWith<IOException> { GpgconfRunner().awaitResult(listOf("gpgconf"), process) }

        assertSame(failure, thrown)
        assertSame(cleanup, thrown.suppressedExceptions.single())
        assertTrue(process.closed)
        assertTrue(process.reaped)
    }

    @Test
    fun `fatal errors and cancellation during cleanup escape ordinary discovery failures`() {
        for (cleanup in listOf(LinkageError("native"), CancellationException("cancelled"))) {
            val failure = IOException("stdin")
            val process = GpgconfProcess(stdinFailure = failure, closeFailure = cleanup)

            val thrown = assertFails { GpgconfRunner().awaitResult(listOf("gpgconf"), process) }

            assertSame(cleanup, thrown)
            assertSame(failure, thrown.suppressedExceptions.single())
            assertTrue(process.reaped)
        }
    }

    @Test
    fun `output one byte over the limit fails without reading the rest`() {
        val process = GpgconfProcess(ByteArray(128 * 1024))

        val failure = assertFailsWith<IllegalStateException> {
            GpgconfRunner().awaitResult(listOf("gpgconf", "--list-dirs"), process)
        }

        assertContains(failure.message.orEmpty(), "gpgconf --list-dirs")
        assertEquals(64 * 1024 + 1, process.bytesRead)
        assertTrue(process.closed)
        assertTrue(process.reaped)
    }

    @Test
    fun `a finished command returns its exit code and exactly the allowed bytes`() {
        val text = "é".repeat(32 * 1024)
        val process = GpgconfProcess(text.encodeToByteArray(), exitCode = 7)

        val result = GpgconfRunner().awaitResult(listOf("gpgconf"), process)

        assertEquals(7, result.exitCode)
        assertEquals(text, result.output)
        assertTrue(process.closed)
        assertFalse(process.destroyed)
    }

    @Test
    fun `timeout retains partial diagnostics and reaps the child despite another interrupt`() {
        val process = GpgconfProcess("socket warning".encodeToByteArray(), interruptDuringCleanup = true)
        try {
            val failure = assertFailsWith<IllegalStateException> {
                GpgconfRunner().awaitResult(listOf("gpgconf", "--list-dirs"), process, timeoutSeconds = 0)
            }

            assertContains(failure.message.orEmpty(), "Timed out running gpgconf --list-dirs")
            assertContains(failure.message.orEmpty(), "socket warning")
            assertTrue(process.closed)
            assertTrue(process.reaped)
            assertTrue(Thread.interrupted())
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `a failed final diagnostic read preserves the timeout`() {
        val cause = IOException("pipe closed")
        val process = GpgconfProcess(byteArrayOf(1), readFailure = cause)

        val failure = assertFailsWith<IllegalStateException> {
            GpgconfRunner().awaitResult(listOf("gpgconf", "--list-dirs"), process, timeoutSeconds = 0)
        }

        assertContains(failure.message.orEmpty(), "Timed out running gpgconf --list-dirs")
        assertSame(cause, failure.cause)
        assertTrue(process.reaped)
    }

    @Test
    fun `timeout diagnostics exclude the extra byte used to detect overflow`() {
        val limit = "x".repeat(64 * 1024)
        val process = GpgconfProcess((limit + "!").encodeToByteArray())

        val failure = assertFailsWith<IllegalStateException> {
            GpgconfRunner().awaitResult(listOf("gpgconf"), process, timeoutSeconds = 0)
        }

        assertTrue(failure.message.orEmpty().endsWith(limit))
        assertTrue(process.reaped)
    }

    @Test
    fun `the runner holds the pipe monitor from child exit through close`() {
        val process = GpgconfProcess("result".encodeToByteArray(), exitCode = 0)

        val result = GpgconfRunner().awaitResult(listOf("gpgconf"), process)

        assertEquals("result", result.output)
        assertTrue(process.ownsPipeAtExit)
        assertTrue(process.ownsPipeAtClose)
    }

    @Test
    fun `read failures propagate unchanged after cleanup`() {
        val failures = listOf(
            IOException("read") to 15L,
            CancellationException("cancelled") to 0L,
            LinkageError("native") to 0L,
        )
        for ((cause, timeout) in failures) {
            val process = GpgconfProcess(byteArrayOf(1), readFailure = cause)

            val thrown = assertFails {
                GpgconfRunner().awaitResult(listOf("gpgconf"), process, timeoutSeconds = timeout)
            }

            assertSame(cause, thrown)
            assertTrue(process.closed)
            assertTrue(process.reaped)
        }
    }

    @Test
    fun `socket parser skips warnings with invalid path characters`() {
        val socket = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().resolve("S.gpg-agent")

        assertEquals(socket, parseGpgconfAgentSocket("invalid\u0000path\n$socket\n"))
    }

    @Test
    fun `version parser accepts one valid record among warnings`() {
        for (version in listOf("2.2.40", "2.5.24", "2.5.24-beta1", "2.4.8+vendor.1")) {
            assertEquals(version, parseGpgVersion("gpg: WARNING: unsafe permissions\ncfg:version:$version\r\n"))
        }
        for (output in listOf(
            "",
            "gpg (GnuPG) 2.5.24",
            "cfg:version:2..24",
            "cfg:version:2.5.24 other",
            "cfg:version:2.5.24\u0000",
            "cfg:version:2.5.24\ncfg:version:2.5.25",
            "cfg:version:2.5.24-" + "a".repeat(128),
        )) {
            assertFails(output) { parseGpgVersion(output) }
        }
    }
}

internal object GpgconfTestChild {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.single() == "complete") {
            System.out.print("x".repeat(8192))
            System.out.flush()
            System.err.print("diagnostic")
            System.err.flush()
            kotlin.system.exitProcess(7)
        }
        if (args.single() == "overflow") {
            System.err.write(ByteArray(128 * 1024))
            System.err.flush()
        }
        Thread.sleep(30_000)
    }
}

private class GpgconfProcess(
    private val output: ByteArray = byteArrayOf(),
    private val exitCode: Int? = null,
    private val stdinFailure: Throwable? = null,
    private val readFailure: Throwable? = null,
    private val closeFailure: Throwable? = null,
    private var interruptDuringCleanup: Boolean = false,
) : Process() {
    var closed = false
    var reaped = false
    var destroyed = false
    var ownsPipeAtExit = false
    var ownsPipeAtClose = false
    private val stdout = object : ByteArrayInputStream(output) {
        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            check(available() > 0) { "The pipe may remain open after the child exits" }
            readFailure?.let { throw it }
            return super.read(buffer, offset, length)
        }

        override fun close() {
            ownsPipeAtClose = Thread.holdsLock(this)
            closed = true
            closeFailure?.let { throw it }
        }
    }
    val bytesRead: Int get() = output.size - stdout.available()

    override fun getInputStream(): InputStream = stdout

    override fun getErrorStream(): InputStream = InputStream.nullInputStream()

    override fun getOutputStream() = object : ByteArrayOutputStream() {
        override fun close() {
            stdinFailure?.let { throw it }
        }
    }

    override fun waitFor(): Int = error("Unexpected unbounded wait")

    override fun waitFor(
        timeout: Long,
        unit: TimeUnit,
    ): Boolean {
        if (destroyed && interruptDuringCleanup) {
            interruptDuringCleanup = false
            throw InterruptedException()
        }
        reaped = destroyed || exitCode != null
        // The Unix JVM reaper drains the pipe under this monitor after signalling exit.
        if (reaped) ownsPipeAtExit = Thread.holdsLock(stdout)
        return reaped
    }

    override fun exitValue(): Int = checkNotNull(exitCode)

    override fun isAlive() = !reaped

    override fun destroy() {
        destroyed = true
    }
}
