package com.artemchep.keyguard.common.service.agent

import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.test.TestCryptoGenerator
import com.artemchep.keyguard.test.withTempDirectory
import com.artemchep.keyguard.util.agentipc.AgentIpcException
import com.artemchep.keyguard.util.agentipc.AgentIpcExpectedPeer
import com.artemchep.keyguard.util.agentipc.AgentIpcFailureKind
import com.artemchep.keyguard.util.agentipc.AgentIpcListener
import com.artemchep.keyguard.util.agentipc.AgentIpcLocation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * A helper outlives a failed IPC transport unless its manager stops it: it
 * would keep its public socket with no one to serve it, and its supervisor
 * would keep waiting for it to exit.
 */
class AgentManagerTransportFailureTest {
    @Test
    fun `a surviving helper is retained for stop and never returned without IPC`() = runBlocking {
        val process = ShutdownProcess(exitAt = null)
        var starts = 0
        val manager = TransportAgentManager(
            logRepository = AgentIpcTestLog(),
            spawn = {
                starts++
                process
            },
        ) { awaitCancellation() }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val helper = Path.of("test-agent")
        try {
            assertSame(process, manager.start(scope, binaryPath = helper))
            assertSame(process, manager.start(scope, binaryPath = helper))
            assertFailsWith<IllegalStateException> { manager.stop() }
            withTimeout(5_000L) { manager.serverLifetime.join() }
            assertFailsWith<IllegalStateException> { manager.start(scope, binaryPath = helper) }
            assertEquals(1, starts)
            assertTrue(process.isAlive)
            process.exitAt = ShutdownProcess.FORCE
            manager.stop()
            assertFalse(process.isAlive)
            manager.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a helper is not reused while its failed transport is being reported`() = runBlocking {
        val process = ShutdownProcess(exitAt = null)
        val failure = CompletableDeferred<Unit>()
        val reporting = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val log = object : LogRepository by AgentIpcTestLog() {
            override fun post(
                tag: String,
                message: String,
                level: LogLevel,
            ) {
                if (message.startsWith("IPC server failed")) {
                    reporting.complete(Unit)
                    check(release.await(10, TimeUnit.SECONDS))
                }
            }
        }
        val manager = TransportAgentManager(log, spawn = { process }) {
            failure.await()
            throw AgentIpcException(AgentIpcFailureKind.INTERNAL)
        }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val helper = Path.of("test-agent")
        try {
            manager.start(scope, binaryPath = helper)
            failure.complete(Unit)
            withTimeout(5_000L) { reporting.await() }
            assertTrue(process.isAlive)
            assertFailsWith<IllegalStateException> { manager.start(scope, binaryPath = helper) }
            assertContains(process.actions, "force")
        } finally {
            release.countDown()
            scope.coroutineContext.job.cancelAndJoin()
            process.exitAt = ShutdownProcess.FORCE
            manager.stop()
        }
    }

    @Test
    fun `interrupted stop reaps a helper ignoring EOF and removes its endpoint`() = runBlocking {
        assumeFalse(isWindowsHost)
        withFakeHelper(ignoreEof = true) { helper ->
            val log = object : LogRepository by AgentIpcTestLog() {
                override fun post(
                    tag: String,
                    message: String,
                    level: LogLevel,
                ) {
                    if (message.startsWith("Stopping ")) Thread.currentThread().interrupt()
                }
            }
            val manager = TransportAgentManager(log, bindListener = true) { awaitCancellation() }
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val process = manager.start(scope, binaryPath = helper)
            try {
                val endpoint = Path.of(checkNotNull(manager.listener).endpoint)
                assertTrue(endpoint.exists())
                manager.stop()

                assertFalse(process.isAlive)
                assertFalse(endpoint.exists())
                withTimeout(5_000L) { manager.serverLifetime.join() }
                assertTrue(manager.serverLifetime.isCancelled)
                manager.stop()
            } finally {
                if (process.isAlive) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
                manager.listener?.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun `a helper whose transport fails is stopped`() = runBlocking {
        withFakeHelper { helper ->
            val log = AgentIpcTestLog()
            val failure = CompletableDeferred<Unit>()
            val manager = TransportAgentManager(log) { expectedPeer ->
                assertNotNull(expectedPeer().currentPid(), "The helper must be published first")
                failure.await()
                throw AgentIpcException(AgentIpcFailureKind.INTERNAL, diagnostic = "accept: listener lost")
            }
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            try {
                val process = manager.start(scope, binaryPath = helper)
                assertTrue(process.isAlive)

                failure.complete(Unit)
                val exited = runInterruptible(Dispatchers.IO) { process.waitFor(5, TimeUnit.SECONDS) }
                assertTrue(exited, "The helper must exit once its transport fails")
                assertContains(log.errors, "IPC server failed: internal")
            } finally {
                manager.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun `the supervisor restarts a helper whose transport failed`() = runBlocking {
        withFakeHelper { helper ->
            val failure = CompletableDeferred<Unit>()
            val runs = AtomicInteger()
            val manager = TransportAgentManager(AgentIpcTestLog()) { expectedPeer ->
                expectedPeer()
                if (runs.incrementAndGet() > 1) awaitCancellation()
                failure.await()
                throw AgentIpcException(AgentIpcFailureKind.INTERNAL)
            }
            val started = Channel<Process>(Channel.UNLIMITED)
            val supervisor = launch(Dispatchers.IO) {
                superviseAgent(
                    enabled = flowOf(true),
                    available = true,
                    status = {},
                    policy = AgentRestartPolicy(initialDelay = 10.milliseconds),
                    start = { scope ->
                        manager.start(scope, binaryPath = helper).also { started.send(it) }
                    },
                    // As the desktop app waits for its helpers.
                    join = { process ->
                        val exitCode = runInterruptible(Dispatchers.IO) { process.waitFor() }
                        "Test agent process exited unexpectedly: $exitCode"
                    },
                    stop = { manager.stop() },
                )
            }
            try {
                val first = withTimeout(10_000L) { started.receive() }
                failure.complete(Unit)
                val second = withTimeout(10_000L) { started.receive() }
                assertFalse(first.isAlive, "The failed helper must have exited")
                assertNotEquals(first.pid(), second.pid())
                assertTrue(second.isAlive)
            } finally {
                supervisor.cancelAndJoin()
            }
        }
    }

    /**
     * Runs [block] with a fake helper: it reads the token, reports that it is
     * ready, then reads its input to the end, as the real helpers do.
     */
    private inline fun <T> withFakeHelper(
        ignoreEof: Boolean = false,
        block: (Path) -> T,
    ): T = withTempDirectory("keyguard-fake-agent") { dir ->
        val helper = if (isWindowsHost) {
            // A batch file runs in cmd.exe, which `findstr` keeps waiting for the input to end.
            dir.resolve("fake-agent.cmd").apply {
                writeText(
                    """
                    |@echo off
                    |set /p TOKEN=
                    |echo $AGENT_STARTUP_READY_RECORD
                    |findstr "^" >nul
                    |
                    """.trimMargin().replace("\n", "\r\n"),
                )
            }
        } else {
            dir.resolve("fake-agent.sh").apply {
                writeText(
                    """
                    |#!/bin/sh
                    |IFS= read -r token
                    |echo "$AGENT_STARTUP_READY_RECORD"
                    |${if (ignoreEof) "exec sleep 30" else "while IFS= read -r line; do :; done"}
                    |
                    """.trimMargin(),
                )
                setPosixFilePermissions(PosixFilePermissions.fromString("rwx------"))
            }
        }
        block(helper)
    }

    /** An agent manager that optionally binds a real endpoint and serves with [serve]. */
    private class TransportAgentManager(
        logRepository: LogRepository,
        private val bindListener: Boolean = false,
        private val spawn: (() -> Process)? = null,
        private val serve: suspend (expectedPeer: suspend () -> AgentIpcExpectedPeer) -> Unit,
    ) : AgentManager(
        logRepository = logRepository,
        cryptoGenerator = SeedCryptoGenerator,
        config = Config(
            tag = "TestAgent",
            displayName = "Test agent",
            binaryBaseName = "keyguard-test-agent",
            ipcSocketPrefix = "keyguard-test-ipc",
            agentSocketArg = "--test-socket",
            agentSocketLogLabel = "Test socket",
            startupReadyTimeoutMs = 5_000L,
        ),
    ) {
        var listener: AgentIpcListener? = null
        lateinit var serverLifetime: Job

        override fun spawnProcess(command: List<String>): Process = spawn?.invoke() ?: super.spawnProcess(command)

        override fun createIpcServer(
            authToken: ByteArray,
            sessionId: String,
            scope: CoroutineScope,
        ): IpcServerRunner = object : IpcServerRunner {
            override fun bind(location: AgentIpcLocation): String {
                serverLifetime = scope.coroutineContext.job
                if (bindListener) listener = AgentIpcListener.bind(location)
                return listener?.endpoint ?: "keyguard-test-ipc"
            }

            override suspend fun serve(expectedPeer: suspend () -> AgentIpcExpectedPeer) {
                this@TransportAgentManager.serve(expectedPeer)
            }

            override fun close() {
                listener?.close()
            }
        }
    }

    private object SeedCryptoGenerator : TestCryptoGenerator() {
        override fun seed(length: Int): ByteArray = ByteArray(length) { it.toByte() }
    }
}
