package com.artemchep.keyguard.provider.keyguard.session

import com.artemchep.keyguard.feature.p2psync.session.CloseReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The running sessions of a manager as they close for good, see [KeyguardRunningSessions]. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyguardRunningSessionsTest {
    @Test
    fun `closing ends the running sessions and waits until they are gone`() = runTest {
        KeyguardSessionTestGroup(size = 2).use { group ->
            val running = KeyguardRunningSessions()
            val (session, _) = session(group)
            val end = async { running.register(session) { session.run(group.emptyEnvelope(), emptyFlow()) } }
            runCurrent()
            assertEquals(setOf(session), running.sessions)

            running.closeAll()
            assertTrue(running.closing.value)
            assertEquals(emptySet(), running.sessions)
            assertEquals(CloseReason.LOCAL_CLOSED, end.await())
        }
    }

    @Test
    fun `a session that registers once the sessions closed is closed before it runs`() = runTest {
        KeyguardSessionTestGroup(size = 2).use { group ->
            val running = KeyguardRunningSessions()
            // None runs: nothing to wait for.
            running.closeAll()
            val (session, stream) = session(group)

            val reason = running.register(session) {
                assertEquals(setOf(session), running.sessions)
                session.run(group.emptyEnvelope(), emptyFlow())
            }
            assertEquals(CloseReason.LOCAL_CLOSED, reason)
            assertTrue(stream.isClosed)
            assertEquals(emptySet(), running.sessions)
        }
    }

    @Test
    fun `waiting for the sessions with a peer to end leaves out one that starts later`() = runTest {
        KeyguardSessionTestGroup(size = 2).use { group ->
            val running = KeyguardRunningSessions()
            val envelope = group.emptyEnvelope()
            val (first, _) = session(group)
            val (later, _) = session(group)
            launch { running.register(first) { first.run(envelope, emptyFlow()) } }
            runCurrent()
            val ended = async { running.awaitEnded(first.peerId) }
            runCurrent()
            launch { running.register(later) { later.run(envelope, emptyFlow()) } }
            runCurrent()
            assertFalse(ended.isCompleted)

            first.close()
            ended.await()
            assertEquals(setOf(later), running.sessions)
            later.close()
        }
    }

    /** A session of the first device with the second, over a stream nobody answers on. */
    private fun TestScope.session(group: KeyguardSessionTestGroup): Pair<KeyguardPeerSession, SilentStream> {
        val (self, peer) = group.devices
        val (stream, _) = SilentStream.pair()
        return group.peerSession(self, peer, stream, clock = { testScheduler.currentTime }) to stream
    }
}
