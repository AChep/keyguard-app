package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/**
 * A peer is met, by which the rooms are picked (`give.rooms`), once the two sessions agreed on
 * a transport version: a build this one cannot speak with is not met, so it
 * does not keep its place among the rooms by trying.
 */
class NativeMetTest {
    @Test
    fun `a session with no transport version in common does not record the peer as met`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val before = a.lastMet(b)
        a.now = a.now + 1.hours
        b.transports = listOf(2uL)
        b.restart()
        assertEquals(NativeSessionEnd.Closed(CloseWhy.NoTransport), sessionOf(a, b).ends[a.name])
        assertEquals(before, a.lastMet(b), "A peer it cannot speak with was recorded as met.")
        // One it speaks with is.
        b.transports = listOf(1uL)
        b.restart()
        sessionOf(a, b)
        assertTrue(a.lastMet(b).toLong() >= a.now.toEpochMilliseconds() - 1.hours.inWholeMilliseconds / 2)
        assertTrue(a.lastMet(b).toLong() > before.toLong(), "A peer it speaks with was not recorded as met.")
    }

    @Test
    fun `a peer that reads no format this build writes ends at Hello as one with no transport, and is not met`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val before = a.lastMet(b)
        a.now = a.now + 1.hours
        b.formats = listOf(2uL)
        b.restart()
        val ends = sessionOf(a, b).ends
        assertEquals(NativeSessionEnd.Closed(CloseWhy.NoTransport), ends[a.name])
        assertEquals(NativeSessionEnd.Closed(CloseWhy.NoTransport), ends[b.name])
        assertEquals(before, a.lastMet(b), "A peer nothing can pass to was recorded as met.")
        assertFalse(a.sessions.isSpent(a.accountId, b.device))
    }

    private fun SyncDevice.lastMet(peer: SyncDevice): String {
        val hex = peer.device.toByteArray().toHexString()
        return rows("SELECT lastMet FROM nativePeer WHERE accountId = ? AND deviceId = x'$hex'", 1).single()
    }
}
