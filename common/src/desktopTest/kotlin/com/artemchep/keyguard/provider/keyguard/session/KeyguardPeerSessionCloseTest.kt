package com.artemchep.keyguard.provider.keyguard.session

import com.artemchep.keyguard.feature.p2psync.session.CloseReason
import com.artemchep.keyguard.feature.p2psync.session.FrameCodec
import com.artemchep.keyguard.feature.p2psync.session.FrameType
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A session that is closed before it runs, as the sessions of a device close for good. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyguardPeerSessionCloseTest {
    @Test
    fun `a session closed before it runs says nothing and closes its stream`() = runTest {
        KeyguardSessionTestGroup(size = 2).use { group ->
            val (self, peer) = group.devices
            val (stream, _) = SilentStream.pair()
            val recording = RecordingStream(stream)
            val session = group.peerSession(self, peer, recording, clock = { testScheduler.currentTime })

            session.close()
            // What the session starts runs at once, so a part of it that ran would show. Not in
            // withContext: what starts in it would only queue.
            val reason = async(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.UNDISPATCHED) {
                session.run(group.emptyEnvelope(), emptyFlow())
            }.await()

            assertEquals(CloseReason.LOCAL_CLOSED, reason)
            // Not even a HELLO: the peer would take it for a session that started.
            assertEquals(emptyList(), recording.frames)
            // Nor a read: nothing of the session runs.
            assertEquals(0, recording.reads)
            assertTrue(stream.isClosed)
        }
    }

    /** A stream that records the type of each frame written on it, and counts its reads. */
    private class RecordingStream(private val inner: ByteStream) : ByteStream by inner {
        val frames = mutableListOf<FrameType?>()

        var reads = 0
            private set

        override suspend fun read(): ByteArray? {
            reads += 1
            return inner.read()
        }

        override suspend fun write(bytes: ByteArray) {
            frames += FrameCodec.decode(bytes).type
            inner.write(bytes)
        }
    }
}
