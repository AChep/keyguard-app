package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Opt in with :common:nativeNetworkBenchmark. One row per connection, including unsuccessful ones. */
class NativeNetworkBenchmark {
    private val file = File(checkNotNull(System.getProperty("keyguard.native-network.report")))
    private val summary = file.resolveSibling("edits.csv")
    private val contacts = file.resolveSibling("contacts.csv")
    private val samples = System.getProperty("keyguard.native-network.samples", "5").toInt().also { require(it > 0) }

    @Test
    fun manualExchange() = manualDeadlines()

    @Test
    fun largeAttachments() {
        for (size in listOf(10, 100)) interruptedAttachment(size * 1024 * 1024L)
    }

    @Test
    fun interruptedPairings() = pairingCuts()

    @Test
    fun histories() {
        val seeds = System.getProperty("keyguard.native-network.seeds", "20").toInt()
        val first = System.getProperty("keyguard.native-network.first-seed", "0").toInt()
        require(seeds > 0)
        repeat(seeds) { networkHistory(first + it) }
    }

    @Test
    fun measure() {
        file.parentFile.mkdirs()
        file.writeText(
            "workload,profile,seed,visit,before,missing,window_ms,elapsed_ms,first_visible_ms,stop," +
                "accepted_up,accepted_down,delivered_bytes,added_bytes,returned_rows,peak_pipe_frames," +
                "peak_writer_frames,peak_reader_frames,max_lock_us," +
                "first_commit_ms,read_up,read_down,unread_up,unread_down\n",
        )
        summary.writeText(
            "history,profile,samples,settled_first_try,visible_p50_ms,visible_p95_ms," +
                "elapsed_p50_ms,elapsed_p95_ms,up_p50,down_p50,returned_p50,route\n",
        )
        contacts.writeText(
            "workload,window_ms,visits,settled,first_visit_entries,missing,online_ms," +
                "accepted_up,accepted_down,delivered_bytes,returned_rows,seed\n",
        )
        for (size in listOf(128, 512, 2_048)) edits(size)
        edits(2_048, forwarded = true)
        for (work in listOf("one", "dozen", "large", "initial")) visits(work)
        openings(mixed = false)
        openings(mixed = true)
    }

    /** Vary jitter on the same signed entries. A short visit must leave a committed prefix. */
    private fun openings(mixed: Boolean) = networkTest {
        val a = device()
        val b = pair(a)
        a.checkArrivals = false
        b.checkArrivals = false
        val notes = List(1_000) { index ->
            val body = if (mixed && index % 8 == 0) "m".repeat(2_048) else "Small"
            NativeChange.NewItem(noteRow("Item $index", notes = body))
        }
        for (batch in notes.chunked(128)) a.saved(*batch.toTypedArray())
        val checkpoint = NetworkCheckpoint(a, b)
        for (seed in 1..samples) {
            checkpoint.restore()
            val work = if (mixed) "mixed" else "small"
            val ms = if (mixed) 15_000L else 10_000L
            val w = record(work, a, b, NetworkProfile.poor, seed, 1, ms)
            assertTrue(w.firstCommitMs != null && w.firstVisibleMs != null, w.toString())
            b.checkAgainstRebuild()
            if (!mixed) {
                for (window in listOf(45_000L, 300_000L)) {
                    checkpoint.restore()
                    repeatVisits(a, b, "initial", window, seed = seed)
                }
            }
        }
    }

    private fun edits(
        size: Int,
        forwarded: Boolean = false,
    ) = networkTest {
        val a = device()
        val b = pair(a)
        val writer = if (forwarded) pair(a, "C") else a
        val route = if (forwarded) "forwarded" else "direct"
        val notes = List(size) { noteRow("Item $it", notes = "Small") }
        a.checkArrivals = false
        b.checkArrivals = false
        writer.checkArrivals = false
        if (forwarded) {
            assertTrue(exchange(a, b).settled)
            assertTrue(exchange(a, writer).settled)
        }
        for (batch in notes.chunked(128)) writer.saved(*batch.map { NativeChange.NewItem(it) }.toTypedArray())
        if (forwarded) assertTrue(exchange(writer, a).settled)
        assertTrue(exchange(a, b).settled)
        val value = "Offline edit"
        writer.edit(notes.first().cipherId, value)
        if (forwarded) assertTrue(exchange(writer, a).settled)
        val checkpoint = NetworkCheckpoint(a, b)
        val profiles = listOf(50L, 250L, 500L, 1_000L, 2_000L).map { NetworkProfile("rtt-$it", 50_000, 50_000, it) } +
            listOf(NetworkProfile.healthy, NetworkProfile("slow-upload", 10_000, 16, 10)) +
            NetworkProfile.constrained
        for (profile in profiles) {
            val attempts = List(samples) { sample ->
                checkpoint.restore()
                val result = record("$route-$size", a, b, profile, sample + 1, 1, 15_000, notes.first().cipherId)
                checkEditBudget(profile, result)
                assertEquals(value, b.cipher(notes.first().cipherId)?.data_?.notes)
                result
            }
            summarize(size, profile.name, attempts, route)
        }
        if (forwarded) assertComplete(a, b, writer) else assertComplete(a, b)
        if (!forwarded && size == 2_048) {
            for (seconds in listOf(5, 10, 15, 45, 120)) {
                checkpoint.restore()
                repeatVisits(a, b, "recent", seconds * 1_000L, notes.first().cipherId)
            }
        }
    }

    private fun summarize(
        size: Int,
        profile: String,
        attempts: List<Window>,
        route: String,
    ) {
        fun percentile(
            p: Int,
            value: (Window) -> Long,
        ): Long = attempts.map(value).sorted()[(attempts.size * p - 1) / 100]
        val row = listOf(
            size, profile, attempts.size, attempts.count { it.settled },
            percentile(50) { checkNotNull(it.firstVisibleMs) }, percentile(95) { checkNotNull(it.firstVisibleMs) },
            percentile(50) { it.durationMs }, percentile(95) { it.durationMs },
            percentile(50) { it.upload }, percentile(50) { it.download }, percentile(50) { it.returnedRows.toLong() },
            route,
        )
        summary.appendText(row.joinToString(",") + "\n")
    }

    /** Repeated opportunities of the same length. No clean final pass may mask a lack of progress. */
    private fun visits(work: String) = networkTest {
        val a = device()
        val b = pair(a)
        val count = when (work) {
            "initial" -> 1_000
            "dozen" -> 12
            else -> 1
        }
        val body = if (work == "large") "x".repeat(180_000) else "Small"
        val notes = List(count) { noteRow("Item $it", notes = body) }
        for (batch in notes.chunked(128)) a.saved(*batch.map { NativeChange.NewItem(it) }.toTypedArray())
        a.checkArrivals = false
        b.checkArrivals = false
        val checkpoint = NetworkCheckpoint(a, b)
        for (seconds in listOf(1, 3, 5, 10, 15, 30, 45, 60, 120, 300)) {
            checkpoint.restore()
            repeatVisits(a, b, work, seconds * 1_000L)
        }
        if (work == "initial") {
            // Hold everything else fixed. A smaller slice is a test-only intervention.
            for (rows in listOf(32, 16)) {
                a.sliceRows = rows
                for (seconds in listOf(10, 15, 30, 300)) {
                    checkpoint.restore()
                    repeatVisits(a, b, "initial-$rows", seconds * 1_000L)
                }
            }
        }
    }

    private suspend fun NetworkTrial.repeatVisits(
        a: SyncDevice,
        b: SyncDevice,
        work: String,
        windowMs: Long,
        edit: String? = null,
        seed: Int = 42,
    ) {
        var unchanged = 0
        val results = mutableListOf<Window>()
        val start = b.store().headerCount()
        var firstEntries = 0L
        for (visit in 1..70) {
            val before = b.store().headerCount()
            val result = record(work, a, b, NetworkProfile.poor, seed, visit, windowMs, edit)
            results += result
            val after = b.store().headerCount()
            if (visit == 1) firstEntries = after - start
            if (work == "initial" && windowMs >= 10_000 && before < a.store().headerCount()) {
                assertTrue(after > before && result.firstCommitMs != null, "visit $visit: $result")
            }
            assertTrue(after >= before, result.toString())
            if (!result.settled) {
                a.restart()
                b.restart()
            }
            unchanged = if (before == after) unchanged + 1 else 0
            if (result.settled || unchanged >= 3) break
            offline(20_000)
        }
        val done = results.last().settled
        val missing = a.store().headerCount() - b.store().headerCount()
        val row = listOf(
            work, windowMs, results.size, done, firstEntries, missing, results.sumOf { it.durationMs },
            results.sumOf { it.upload }, results.sumOf { it.download }, results.sumOf { it.delivered },
            results.sumOf { it.returnedRows }, seed,
        )
        contacts.appendText(row.joinToString(",") + "\n")
        if (done) assertComplete(a, b) else b.checkAgainstRebuild()
        checkVisits(work, windowMs, results)
    }

    @Suppress("LongParameterList")
    private suspend fun NetworkTrial.record(
        workload: String,
        a: SyncDevice,
        b: SyncDevice,
        profile: NetworkProfile,
        seed: Int,
        visit: Int,
        windowMs: Long,
        edit: String? = null,
    ): Window {
        val before = a.store().headerCount() - b.store().headerCount()
        val held = b.objectBytes()
        fun visible() = if (edit != null) {
            b.cipher(edit)?.data_?.notes
        } else {
            b.rows("SELECT count(*) FROM cipher WHERE accountId = ?", 1).single()
        }
        val initial = visible()
        a.lockHolds.clear()
        b.lockHolds.clear()
        val w = exchange(a, b, profile, windowMs, seed, visible = { visible() != initial })
        val missing = a.store().headerCount() - b.store().headerCount()
        val lock = maxOf(a.lockHolds.longest, b.lockHolds.longest).inWholeMicroseconds
        val row = listOf(
            workload, w.profile, seed, visit, before, missing, windowMs, w.durationMs, w.firstVisibleMs ?: "",
            w.stop, w.upload, w.download, w.delivered, b.objectBytes() - held, w.returnedRows, w.peakQueued,
            w.peakWriter, w.peakReader, lock,
            w.firstCommitMs ?: "", w.readUp, w.readDown, w.upload - w.readUp, w.download - w.readDown,
        )
        file.appendText(row.joinToString(",") + "\n")
        return w
    }
}

/** Net new stored object bytes, excluding local projections, indices and the transport. */
private fun SyncDevice.objectBytes(): Long = listOf("nativeStatement", "nativeEntry", "nativePayload").sumOf { table ->
    rows("SELECT coalesce(sum(length(bytes)), 0) FROM $table WHERE accountId = ?", 1).single().toLong()
}

/** The same limits apply regardless of how much history is already shared. */
private fun checkEditBudget(
    profile: NetworkProfile,
    result: Window,
) {
    assertTrue(result.settled && result.durationMs <= 15_000, result.toString())
    val visibleLimit = if (profile == NetworkProfile.poor) 5_000L else 15_000L
    assertTrue(checkNotNull(result.firstVisibleMs) <= visibleLimit, result.toString())
    assertTrue(result.upload <= 20 * 1024, result.toString())
    assertEquals(0, result.returnedRows, result.toString())
    assertTrue(result.download <= 8 * 1024, result.toString())
}

private fun initialVisitLimit(windowMs: Long) = when {
    windowMs >= 300_000 -> 1
    windowMs >= 60_000 -> 5
    windowMs >= 45_000 -> 7
    windowMs >= 30_000 -> 12
    else -> 60
}

private const val CONTINUOUS_BASELINE_MS = 226_520L

private fun checkVisits(
    work: String,
    windowMs: Long,
    results: List<Window>,
) {
    // Enforce the visit budget only for windows long enough to require completion.
    val (minimum, budget) = when (work) {
        "one", "recent" -> {
            if (windowMs == 5_000L) assertTrue(results.first().firstVisibleMs != null, results.first().toString())
            5_000 to if (windowMs < 10_000) 2 else 1
        }

        "dozen" -> 10_000 to 1

        "large" -> 60_000 to 1

        "initial" -> 10_000 to initialVisitLimit(windowMs)

        "initial-32" -> 15_000 to 35

        "initial-16" -> 10_000 to 66

        else -> error("Unknown workload $work")
    }
    if (windowMs >= minimum) {
        val visits = results.size
        val done = results.last().settled
        assertTrue(done && visits <= budget, "$work $windowMs ms took $visits visits, settled=$done, budget=$budget")
    }
    if (work == "initial" && windowMs >= 300_000) {
        // No more than 5% slower than the continuous baseline.
        assertTrue(results.single().durationMs <= CONTINUOUS_BASELINE_MS * 105 / 100, results.single().toString())
    }
}
