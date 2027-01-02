package com.artemchep.keyguard.provider.nativeaccount.people

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.auth.nativeaccount.awaitingFirstContact
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The presence of the devices of a native account: a session that runs reads as connected, and
 * a device met shows when; what else a session records of a device changes nothing.
 */
class NativeDevicePresenceTest {
    @Test
    fun firstContactRequiresARecordedMeetingAndSurvivesRestart() = runBlocking {
        val local = firstDevice("A")
        val peer = pairDevice(local, "B")
        val token = local.token.copy(installedBeforePeer = true)
        assertFalse(local.token.awaitingFirstContact(emptyMap()))
        assertTrue(token.awaitingFirstContact(emptyMap()))
        assertTrue(token.awaitingFirstContact(mapOf(peer.device to NativePeerPresence(true, null))))
        local.locked { NativePeers(it, local.accountId).recordMet(peer.device, local.now) }
        local.restart()
        val presence = local.collectPresence(this)
        try {
            assertFalse(token.awaitingFirstContact(presence.awaitLast { it.isNotEmpty() }))
        } finally {
            presence.job.cancelAndJoin()
        }
    }

    @Test
    fun `a device recorded as met shows when, and one never met does not show`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val seen = a.collectPresence(this)
        try {
            assertEquals(emptyMap(), seen.awaitLast { true })

            val met = a.now + 1.hours
            a.locked { NativePeers(it, a.accountId).recordMet(b.device, met) }
            assertEquals(
                mapOf(b.device to NativePeerPresence(connected = false, lastMet = met.toMillis())),
                seen.awaitLast { it.isNotEmpty() },
            )
        } finally {
            seen.job.cancelAndJoin()
        }
    }

    @Test
    fun `a running session reads as connected, and once it ends the device was last met when it ended`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val seen = a.collectPresence(this)
        try {
            val counter = AtomicLong()
            val running = link(a, b, counter)
            seen.awaitLast { it[b.device]?.connected == true }
            awaitQuiet(counter, running)
            // The session runs on for an hour before it ends.
            a.now += 1.hours
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }

            // The table keeps when the session opened; the device was met until it ended.
            val opened = assertNotNull(a.locked { NativePeers(it, a.accountId).lastMet(b.device) })
            val presence = assertNotNull(seen.awaitLast { it[b.device]?.connected == false }[b.device])
            val lastMet = assertNotNull(presence.lastMet)
            val openedAt = Instant.fromEpochMilliseconds(opened)
            assertTrue(lastMet >= openedAt + 1.hours, "Last met $lastMet, opened $openedAt.")
            val detail = NativeDevicePresence(a.manager, a.sessions).contact(a.accountId, a.device, b.device).first()
            assertEquals(lastMet, detail.lastMet)
            // No emission after the session said it was gone before it said when it ended.
            val ended = seen.emissions.value.mapNotNull { it[b.device] }
                .dropWhile { !it.connected }
                .filter { !it.connected }
            assertTrue(ended.all { it.lastMet == lastMet }, "Seen gone with another time: $ended.")
        } finally {
            seen.job.cancelAndJoin()
        }
    }

    @Test
    fun `recording what a device was told changes no presence`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val seen = a.collectPresence(this)
        try {
            seen.awaitLast { true }
            val readsBefore = seen.reads.value
            a.locked { database ->
                NativePeers(database, a.accountId).recordTold(
                    b.device,
                    PublicBytes(ByteArray(32)),
                    a.now.toEpochMilliseconds(),
                )
            }
            // The table was read again after the change.
            withTimeout(10.seconds) { seen.reads.first { it > readsBefore } }

            val met = a.now + 1.hours
            a.locked { NativePeers(it, a.accountId).recordMet(b.device, met) }
            seen.awaitLast { it.isNotEmpty() }
            assertEquals(
                listOf(
                    emptyMap(),
                    mapOf(b.device to NativePeerPresence(connected = false, lastMet = met.toMillis())),
                ),
                seen.emissions.value,
                "The presence was emitted again for a change that is not one.",
            )
        } finally {
            seen.job.cancelAndJoin()
        }
    }

    /** What a collector of the presence saw, each emission, and how many times it read the table. */
    private class Seen(
        val job: Job,
        val reads: StateFlow<Int>,
        val emissions: StateFlow<List<Map<Id, NativePeerPresence>>>,
    ) {
        /** Waits for an emission that [predicate] accepts, and returns it. */
        suspend fun awaitLast(predicate: (Map<Id, NativePeerPresence>) -> Boolean): Map<Id, NativePeerPresence> =
            withTimeout(10.seconds) {
                emissions.first { list -> list.lastOrNull()?.let(predicate) == true }.last()
            }
    }

    /** Collects the presence of [this] device's account in [scope], with a lock that counts its reads. */
    private fun SyncDevice.collectPresence(scope: CoroutineScope): Seen {
        val reads = MutableStateFlow(0)
        val db = object : VaultDatabaseManager by manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ) = ioEffect {
                manager.mutate(tag, block).bind().also { reads.update { it + 1 } }
            }
        }
        val presence = NativeDevicePresence(db, sessions)
        val emissions = MutableStateFlow<List<Map<Id, NativePeerPresence>>>(emptyList())
        val job = scope.launch(Dispatchers.Default) {
            presence.presence(accountId).collect { value -> emissions.update { it + listOf(value) } }
        }
        return Seen(job, reads, emissions)
    }

    /** This time, as the table keeps it: in milliseconds. */
    private fun Instant.toMillis() = Instant.fromEpochMilliseconds(toEpochMilliseconds())
}
