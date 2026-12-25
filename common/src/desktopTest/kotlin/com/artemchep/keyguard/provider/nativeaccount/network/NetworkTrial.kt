@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.provider.nativeaccount.history.encryptedHistoryDriver
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.share.RecordingStream
import com.artemchep.keyguard.provider.nativeaccount.share.Wire
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.READER_MARK_FRAMES
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.assertSynced
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** Results from one physical connection. Settlement requires drained transports and both drivers. */
internal data class Window(
    val seed: Int,
    val profile: String,
    val durationMs: Long,
    val settled: Boolean,
    val stop: String,
    val firstVisibleMs: Long?,
    val firstCommitMs: Long?,
    val firstRecoveredMs: Long?,
    val upload: Long,
    val download: Long,
    val returnedRows: Int,
    val peakQueued: Int,
    val peakWriter: Long,
    val peakReader: Long,
    val ends: List<NativeSessionEnd>,
    val trace: List<Delivery>,
) {
    val delivered get() = trace.sumOf { it.size.toLong() }
    val readUp get() = trace.sumOf { if (it.fromA) it.size.toLong() else 0L }
    val readDown get() = delivered - readUp

    override fun toString() = "profile=$profile seed=$seed ms=$durationMs stop=$stop " +
        "up=$upload down=$download returned=$returnedRows ends=$ends frames=${trace.size} last=${trace.takeLast(4)}"
}

internal fun networkTest(block: suspend NetworkTrial.() -> Unit) = runTest(timeout = 5.minutes) {
    NetworkTrial(testScheduler).use { it.block() }
}

/** Test-only devices on real SQLite databases. No background threads advance while the clock jumps. */
internal class NetworkTrial(private val scheduler: TestCoroutineScheduler) : AutoCloseable {
    private val devices = mutableListOf<SyncDevice>()

    fun device(device: SyncDevice = firstDevice()): SyncDevice = device.apply {
        devices += this
        manager.mutationContext = EmptyCoroutineContext
        blobsOn = false
        fetchTimeSource = scheduler.timeSource
        tickMillis = NativeSessions.TICK_MILLIS
        random = Random(devices.size)
        restart()
    }

    fun pair(
        a: SyncDevice,
        name: String = "B",
    ): SyncDevice = device(pairDevice(a, name))

    fun reopen(
        receiver: SyncDevice,
        file: File,
    ): SyncDevice {
        check(devices.remove(receiver))
        receiver.driver.close()
        return device(receiver.reopened(encryptedHistoryDriver(file)))
    }

    fun offline(ms: Long) {
        scheduler.advanceTimeBy(ms)
        devices.forEach { it.now += ms.milliseconds }
    }

    /**
     * Run exactly one connection, never an implicit follow-up. A frame cut counts deliveries in both
     * directions. Keep a delayed reply in flight even when the sender has locally settled.
     */
    @Suppress("LongParameterList")
    suspend fun exchange(
        a: SyncDevice,
        b: SyncDevice,
        profile: NetworkProfile = NetworkProfile.healthy,
        windowMs: Long = 60_000,
        seed: Int = 42,
        cutAfter: Int? = null,
        uploadStall: Stall? = null,
        downloadStall: Stall? = null,
        record: Wire? = null,
        recovered: (() -> Boolean)? = null,
        visible: (() -> Boolean)? = null,
    ): Window = coroutineScope {
        val start = scheduler.currentTime
        val wire = SimulatedNetwork(profile, seed, { scheduler.currentTime }, cutAfter, uploadStall, downloadStall)
        val ends = mutableListOf<NativeSessionEnd>()
        var first: Long? = null
        var committed: Long? = null
        var repaired: Long? = null
        val before = b.store().headerCount()
        var returned = 0
        val previous = a.onBundleRead
        val reverseArrival = a.onArrival
        val arrival = b.onArrival
        a.onBundleRead = { peer, bundle ->
            returned += bundle.rows.size
            previous(peer, bundle)
        }
        a.onArrival = {
            if (repaired == null && recovered?.invoke() == true) repaired = scheduler.currentTime - start
            reverseArrival()
        }
        b.onArrival = {
            if (committed == null && b.store().headerCount() > before) committed = scheduler.currentTime - start
            if (first == null && visible?.invoke() == true) first = scheduler.currentTime - start
            arrival()
        }
        a.givenMessages.clear()
        b.givenMessages.clear()
        val up = record?.let { RecordingStream(wire.a, a, b, it) } ?: wire.a
        val down = record?.let { RecordingStream(wire.b, b, a, it) } ?: wire.b
        val jobs = listOf(
            launch { ends += a.sessions.run(a.accountId, b.device, up) },
            launch { ends += b.sessions.run(b.accountId, a.device, down) },
        )
        val connection = Connection(a, b, wire, scheduler)
        try {
            val done = connection.runUntil(start + windowMs)
            val elapsed = scheduler.currentTime - start
            val stop = connection.stopReason(done, cutAfter, ends)
            wire.cut()
            scheduler.runCurrent()
            assertTrue(jobs.all { it.isCompleted }, "Driver leaked: $profile seed=$seed frames=${wire.trace.size}")
            connection.assertReleased()
            devices.forEach { it.now += elapsed.milliseconds }
            Window(
                seed, profile.name, elapsed, done, stop, first, committed, repaired,
                wire.uploadBytes, wire.downloadBytes, returned,
                wire.peakQueued, connection.peakWriter, connection.peakReader, ends, wire.trace,
            )
        } finally {
            a.onBundleRead = previous
            a.onArrival = reverseArrival
            b.onArrival = arrival
            wire.cut()
            jobs.forEach { it.cancel() }
        }
    }

    override fun close() {
        devices.asReversed().forEach {
            it.driver.close()
            it.blobRoot.toFile().deleteRecursively()
        }
    }
}

private class Connection(
    private val a: SyncDevice,
    private val b: SyncDevice,
    private val wire: SimulatedNetwork,
    private val scheduler: TestCoroutineScheduler,
) {
    var peakReader = 0L
        private set
    var peakWriter = 0L
        private set

    private fun settled() = !wire.closed && wire.empty &&
        a.sessions.isSettled(a.accountId, b.device) && b.sessions.isSettled(b.accountId, a.device)

    // Sample the drivers' high-water marks while they still exist, also on an idle timeout.
    private fun sample(
        from: SyncDevice,
        to: SyncDevice,
    ) {
        val writer = from.sessions.backlog(from.accountId, to.device)
        val reader = from.sessions.readQueue(from.accountId, to.device)
        peakWriter = maxOf(peakWriter, writer?.second ?: 0L)
        peakReader = maxOf(peakReader, reader?.second ?: 0L)
    }

    fun runUntil(deadline: Long): Boolean {
        // The 10 ms step bounds only settlement observation. Frames, commits and protocol timers
        // run at their exact scheduled times inside each step.
        scheduler.runCurrent()
        while (true) {
            sample(a, b)
            sample(b, a)
            if (settled() || wire.closed || scheduler.currentTime >= deadline) break
            scheduler.advanceTimeBy(minOf(10, deadline - scheduler.currentTime))
            scheduler.runCurrent()
        }
        return settled()
    }

    fun stopReason(
        done: Boolean,
        cutAfter: Int?,
        ends: List<NativeSessionEnd>,
    ): String = when {
        done -> "settled"
        wire.trace.size == cutAfter -> "cut"
        !wire.closed -> "deadline"
        else -> ends.filterIsInstance<NativeSessionEnd.Closed>().firstOrNull()?.why?.name ?: "closed"
    }

    fun assertReleased() {
        assertTrue(peakReader <= READER_MARK_FRAMES)
        for (device in listOf(a, b)) {
            assertTrue(device.sessions.running(device.accountId).isEmpty())
            assertEquals(0, device.lockWaiters.get())
        }
    }
}

internal fun SyncDevice.edit(
    id: String,
    value: String,
) {
    saved(NativeChange.Parts(id, listOf(NativePartChange.Set("/notes", text(value)))))
}

/** Restoring nativeEntry also restores its chain sizes and counting ends through triggers. */
internal fun SyncDevice.checkpointTables() = rows(
    "SELECT name FROM sqlite_master WHERE type = 'table' AND ? IS NOT NULL AND " +
        "(name GLOB 'native*' OR name IN ('cipher','folder','collection','profile','meta')) " +
        "AND name NOT IN ('nativeEntryChain','nativeCountingEnd') ORDER BY name",
    1,
)

/**
 * Repeat exactly the same offline history, including signatures and clocks. These fixtures use one
 * isolated in-memory database per device, no blob files and no running links at the checkpoint.
 */
internal class NetworkCheckpoint(vararg devices: SyncDevice) {
    private val restores = devices.map { device ->
        val now = device.now
        val tables = device.checkpointTables()
        fun execute(sql: String) = device.driver.execute(null, sql, 0)
        tables.forEach { execute("CREATE TEMP TABLE initial_$it AS SELECT * FROM $it") }
        fun restore() {
            device.database.transaction {
                tables.asReversed().forEach { execute("DELETE FROM $it") }
                tables.forEach { execute("INSERT INTO $it SELECT * FROM initial_$it") }
            }
            device.now = now
            device.random = Random(42)
            device.restart()
        }
        ::restore
    }

    fun restore() = restores.forEach { it() }
}

/** Check visible rows, entries, payloads, statements, outstanding dependencies and a cold rebuild. */
internal fun assertComplete(vararg devices: SyncDevice) {
    assertSynced(*devices)
    devices.forEach {
        assertEquals(0L, it.inboxCount(), "Unexpected waiting objects on $it")
        val asks = it.rows("SELECT count(*) FROM nativeAsk WHERE accountId = ?", 1).single()
        assertEquals("0", asks, "Pending asks on $it")
        it.checkAgainstRebuild()
    }
}
