@file:OptIn(ExperimentalForeignApi::class)

package com.artemchep.keyguard.util.agentipc

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTask
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.waitUntilExit
import platform.Foundation.writeToFile
import platform.posix.memcpy
import platform.posix.mkdir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** macOS specifics: `NSTask` peers. */
class AgentIpcMacosTest {
    @Test
    fun aTaskPeerIsItsIdOnlyWhileItRuns() {
        val task = NSTask()
        task.setExecutableURL(NSURL.fileURLWithPath("/bin/sleep"))
        task.setArguments(listOf("30"))
        assertTrue(task.launchAndReturnError(null))
        try {
            val peer = task.asAgentIpcExpectedPeer()
            assertEquals(task.processIdentifier.toLong(), peer.currentPid())
            task.terminate()
            task.waitUntilExit()
            assertNull(peer.currentPid())
        } finally {
            if (task.isRunning()) task.terminate()
        }
    }

    @Test
    fun aChildTaskIsServedAndThisProcessIsRejected() = inTemporaryDirectory { root ->
        runBlocking {
            writeBytes("$root/request", "ping".encodeToByteArray())
            val events = Channel<AgentIpcEvent>(Channel.UNLIMITED)
            val host = AgentIpcHost(AgentIpcListener.bind(agentIpcTestLocation()), 8) { events.trySend(it) }
            val child = CompletableDeferred<NSTask>()
            val releaseChild = CompletableDeferred<Unit>()
            val serving = launch {
                host.serve({ child.await().asAgentIpcExpectedPeer() }) { connection ->
                    assertEquals("ping", connection.readExactly(4).decodeToString())
                    connection.write("pong".encodeToByteArray())
                    // Netcat exits on socket EOF. Keep it alive for the foreign-PID check.
                    withTimeout(5_000) { releaseChild.await() }
                }
            }
            // `exec` keeps the shell's process ID, so the client is the task itself.
            val task = NSTask()
            task.setExecutableURL(NSURL.fileURLWithPath("/bin/sh"))
            task.setArguments(
                listOf(
                    "-c",
                    """exec /usr/bin/nc -U "$1" < "$2" > "$3"""",
                    "sh",
                    host.endpoint,
                    "$root/request",
                    "$root/reply",
                ),
            )
            try {
                assertTrue(task.launchAndReturnError(null))
                child.complete(task)
                withTimeout(5_000) {
                    while (readBytes("$root/reply").size < 4) delay(20)
                }
                assertEquals("pong", readBytes("$root/reply").decodeToString())

                // This process is not the child, which still runs.
                assertTrue(task.isRunning())
                connectAgentIpcTestClient(host.endpoint).use { client ->
                    assertEquals(0, client.readToEnd().size)
                }
                assertEquals(AgentIpcEvent.Listening, withTimeout(5_000) { events.receive() })
                assertEquals(
                    AgentIpcEvent.Rejected(AgentIpcEvent.Reason.PEER_NOT_EXPECTED),
                    withTimeout(5_000) { events.receive() },
                )
            } finally {
                releaseChild.complete(Unit)
                if (task.isRunning()) task.terminate()
                host.stop()
                withTimeout(5_000) { serving.join() }
            }
        }
    }

    private fun inTemporaryDirectory(block: (String) -> Unit) {
        val path = "/private/tmp/kg-${NSUUID().UUIDString.take(8)}"
        assertEquals(0, mkdir(path, 0x1c0u))
        try {
            block(path)
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(path, null)
        }
    }

    private fun writeBytes(path: String, bytes: ByteArray) {
        val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
        assertTrue(data.writeToFile(path, true))
    }

    private fun readBytes(path: String): ByteArray {
        val data = NSFileManager.defaultManager.contentsAtPath(path) ?: return ByteArray(0)
        val bytes = ByteArray(data.length.toInt())
        if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        return bytes
    }
}
