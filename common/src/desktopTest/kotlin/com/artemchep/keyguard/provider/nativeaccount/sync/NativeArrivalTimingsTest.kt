package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.Parts
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectBytes
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.give.planHandOver
import com.artemchep.keyguard.feature.nativeaccount.give.slice
import com.artemchep.keyguard.feature.nativeaccount.give.toBundles
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.queryRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaver
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * How long one arrival holds the lock: a second device hands the
 * first 1, 100 and 1,000 new entries, and the first takes each bundle under the lock, on an
 * encrypted database file with an account of 2,000 items and 40,000 entries made through the
 * save. Before that, the first slice of the hand-over to the second device, new to the
 * account, and the whole first sync of the two by a session; after it, the first sync of a
 * third device that wrote entries of its own first. It prints and asserts nothing, and runs
 * only by the task `nativeArrivalTimings` of
 * `:common`, which sets [PROPERTY].
 */
@Suppress("TooManyFunctions") // One function for each thing it times, and what makes the account.
class NativeArrivalTimingsTest {
    @Test
    fun `time under the lock of an arrival`() {
        if (System.getProperty(PROPERTY) == null) {
            println("Skipped: run the task nativeArrivalTimings.")
            return
        }
        val file = File.createTempFile("native-arrival-timings", ".sqlite").apply { deleteOnExit() }
        val a = firstDevice("A", encryptedDriver(file))
        val saver = NativeSaver(a.primitives)
        val started = TimeSource.Monotonic.markNow()
        val items = mutableListOf<String>()
        while (items.size < ITEMS && started.elapsedNow() < DEADLINE) {
            // Each a favourite: its view is a header of the private part.
            val rows = List(BATCH) { noteRow("Item ${items.size + it}", notes = "Text").copy(favorite = true) }
            save(saver, a, NativeSave(rows.map { NativeChange.NewItem(it) }))
            items += rows.map { it.cipherId }
        }
        var round = 0
        while (count(a, "nativeEntry") < ENTRIES && started.elapsedNow() < DEADLINE) {
            val batch = items.drop((round * BATCH) % items.size).take(BATCH)
            save(
                saver,
                a,
                NativeSave(
                    batch.map { NativeChange.Parts(it, listOf(NativePartChange.Set("/notes", text("Text $round")))) },
                ),
            )
            round++
        }
        println(
            "Made ${items.size} items and ${count(a, "nativeEntry")} entries in ${started.elapsedNow()}, " +
                "on ${file.length() / KIB} KiB.",
        )

        printGivingQuestions(a)

        a.checkArrivals = false
        val b = pairDevice(a, "B", encryptedDriver(tempFile("b")))
        b.checkArrivals = false
        printFirstSlice(a, b)
        printFirstSync("The first sync of a device that holds only the statements", a, b)
        printArrivals(a, b)
        a.checkAgainstRebuild()

        printBothLacking(a)
    }

    /** How long one arrival on [a] of 1, 100 and 1,000 entries [b] wrote holds the lock, made and taken by hand. */
    private fun printArrivals(
        a: SyncDevice,
        b: SyncDevice,
    ) {
        val bSaver = NativeSaver(b.primitives)
        println("Time under the lock of one arrival on A, of the entries B wrote:")
        listOf(1, 100, 1_000).forEach { size ->
            val before = count(b, "nativeEntry")
            while (count(b, "nativeEntry") - before < size) {
                val left = size - (count(b, "nativeEntry") - before).toInt()
                val rows = List(minOf(BATCH, left)) { noteRow("From B") }
                save(bSaver, b, NativeSave(rows.map { NativeChange.NewItem(it) }))
            }
            val written = count(b, "nativeEntry") - before
            val made = handOverByHand(b, a)
            val arrivals = NativeArrivals(a.primitives)
            val times = made.bundles.map { bundle ->
                val read = arrivals.read(bundle)
                measure {
                    a.lockedTakingRemovals { database, removals ->
                        arrivals.takeIn(database, a.accountId, b.device, read, emptySet(), a.now, removals)
                    }
                }
            }
            val total = times.fold(Duration.ZERO, Duration::plus)
            println("  $written entries in ${made.bundles.size} bundles: $total (each: $times)")
        }
    }

    /** Both sides lack a lot: a new device writes entries of its own before its first sync with [a]. */
    private fun printBothLacking(a: SyncDevice) {
        val d = pairDevice(a, "D", encryptedDriver(tempFile("d")))
        d.checkArrivals = false
        val dSaver = NativeSaver(d.primitives)
        while (count(d, "nativeEntry") < OWN_ENTRIES) {
            save(dSaver, d, NativeSave(List(BATCH) { NativeChange.NewItem(noteRow("From D")) }))
        }
        printFirstSync("The first sync of a device that holds ${count(d, "nativeEntry")} entries of its own", a, d)
    }

    private fun tempFile(name: String) = File.createTempFile("native-arrival-timings-$name", ".sqlite").apply {
        deleteOnExit()
    }

    /**
     * The first slice of the hand-over of all that [b], new to the account and holding only its
     * statements, lacks: how long its plan and the slice each hold the lock, and how many
     * bundles and bytes it gives. Nothing is sent. Then where a slice's time goes: the module's
     * slice, and the bytes read for it, of the next slices.
     */
    private fun printFirstSlice(
        a: SyncDevice,
        b: SyncDevice,
    ) {
        val ends = b.locked { NativeHanding(b.primitives).view(it, b.accountId, a.device, b.now) }?.ends
        val handing = NativeHanding(a.primitives)
        var plan: NativeHandOverPlan? = null
        val planTime = measure {
            plan = a.locked { database ->
                database.transactionWithResult {
                    handing.plan(database, a.accountId, b.device, ends, emptySet(), PeerHas())
                }
            }
        }
        var made: NativeHandOverMade? = null
        val sliceTime = measure {
            made = a.locked { database ->
                database.transactionWithResult {
                    handing.slice(database, a.accountId, checkNotNull(plan), NATIVE_SLICE_ROWS, emptyList(), PeerHas())
                }
            }
        }
        val bundles = checkNotNull(made).bundles
        val writer = FrameWriter()
        val messages = bundles.flatMap { Parts.bundle(it) }.map { SessionMessages.write(it, testNaming) }
        val frames = messages.flatMap { writer.frames(it) }
        println(
            "The first hand-over to a device that holds only the statements, its first slice: " +
                "make held the lock ${planTime + sliceTime} (the plan of ${checkNotNull(plan).plan.rows.size} rows " +
                "$planTime, the slice $sliceTime), " +
                "${bundles.size} bundles of ${bundles.sumOf { it.entries.size }} rows, " +
                "${messages.sumOf { it.bytes.size.toLong() } / KIB} KiB as messages, " +
                "${frames.size} frames of ${frames.sumOf { it.size.toLong() } / KIB} KiB queued.",
        )
        val (module, bytes) = a.locked { database ->
            database.transactionWithResult {
                val store = a.store()
                val again = planHandOver(store, b.device, ends)
                val objects = object : ObjectBytes {
                    override fun statement(id: Id) = store.statementBytes(id)?.let(::PublicBytes)

                    override fun header(id: Id) = store.headerBytes(id)?.let(::PublicBytes)

                    override fun payload(id: Id) = store.payloadBytes(id)?.let(::PublicBytes)
                }
                val slices = List(REPEATS * 2) { again.slice(store, NATIVE_SLICE_ROWS) }
                val times = slices.map { slice -> measure { slice.toBundles(objects) } }
                val modules = List(REPEATS * 2) { measure { again.slice(store, NATIVE_SLICE_ROWS) } }
                modules to times
            }
        }
        println("A slice of $NATIVE_SLICE_ROWS rows: the module's slice $module; its bytes read and bundled $bytes")
        printPlanParts(a, b, ends)
    }

    /** Where a plan's time goes: the ends, the chains' links and counting ends, the asks, a plan of nothing to walk. */
    private fun printPlanParts(
        a: SyncDevice,
        b: SyncDevice,
        ends: com.artemchep.keyguard.feature.nativeaccount.codec.Ends?,
    ) {
        val lines = a.locked { database ->
            database.transactionWithResult {
                val store = a.store()
                val chains = store.chains()
                val all = PeerHas().apply { store.heldHeaders().forEach { addStop(it.header.id) } }
                listOf(
                    "ends toward the peer ${List(REPEATS) { measure { endsToward(store, b.device) } }}",
                    "links of ${chains.size} chains " +
                        "${List(REPEATS) { measure { chains.forEach { store.links(it) } } }}",
                    "counting ends ${List(REPEATS) { measure { chains.forEach { store.countingEnds(it) } } }}",
                    "what items lack ${List(REPEATS) { measure { store.lacking() } }}, " +
                        "not received ${List(REPEATS) { measure { store.notReceived() } }}",
                    "a plan with nothing to walk " +
                        "${List(REPEATS) { measure { planHandOver(store, b.device, ends, peerHas = all) } }}",
                )
            }
        }
        println("Where a plan's time goes on A: ${lines.joinToString("; ")}")
    }

    /**
     * The whole first sync of [a] and [b] by a session over a stream in memory, until both are
     * settled: how long it took, how long each side held the lock at most and in all, the bytes
     * that crossed against the bytes of the account's objects, and the most frames that waited.
     */
    private fun printFirstSync(
        label: String,
        a: SyncDevice,
        b: SyncDevice,
    ) {
        val sides = listOf(a, b)
        sides.forEach { it.lockHolds.clear() }
        val removalWaits = sides.associateWith { LockHolds() }
        val slices = sides.associateWith { AtomicLong() }
        sides.forEach { side -> side.beforeSend = { slices.getValue(side).incrementAndGet() } }
        val most = sides.associateWith { 0L }.toMutableMap()
        val counter = AtomicLong()
        var took: Duration? = null
        var crossed = 0L
        runBlocking {
            // Queue the lock acquisition a removal uses at the start of each session hold.
            // Stop at acquisition so the probe leaves the full sync and its writers running.
            sides.forEach { side ->
                side.insideLock = {
                    val queued = TimeSource.Monotonic.markNow()
                    launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                        side.sessions.takingRemovals {
                            side.manager.mutate("removal wait") {
                                removalWaits.getValue(side).add(queued.elapsedNow())
                            }()
                        }
                    }
                }
            }
            val started = TimeSource.Monotonic.markNow()
            val ab = link(a, b, counter)
            took = awaitBothSettled(a, b, most)?.let { started.elapsedNow() }
            crossed = ab.link.a.bytes.get() + ab.link.b.bytes.get()
            ab.jobs.forEach { it.cancelAndJoin() }
            sides.forEach { it.insideLock = {} }
        }
        val objects = sides.first().objectBytes()
        println("$label:")
        println(
            "  both settled ${took?.let { "after $it" } ?: "not within $SYNC_DEADLINE"} from the first frame; " +
                "${crossed / KIB} KiB crossed the stream, of ${objects / KIB} KiB of the account's objects; " +
                "entries: ${sides.joinToString { "${it.name} ${count(it, "nativeEntry")}" }}.",
        )
        sides.forEach { side ->
            println(
                "  ${side.name}: the lock held at most ${side.lockHolds.longest}, in all ${side.lockHolds.sum} " +
                    "(${side.lockHolds.count} holds); ${slices.getValue(side)} slice turns; " +
                    "at most ${most.getValue(side)} frames waited for the stream, " +
                    "a removal waited at most ${removalWaits.getValue(side).longest} for the lock.",
            )
        }
        sides.forEach { it.beforeSend = {} }
    }

    /**
     * Waits until [a] and [b] are both settled with each other, recording the most frames that
     * waited for each one's stream in [most]; null where they are not within [SYNC_DEADLINE].
     */
    private suspend fun awaitBothSettled(
        a: SyncDevice,
        b: SyncDevice,
        most: MutableMap<SyncDevice, Long>,
    ): Unit? = withTimeoutOrNull(SYNC_DEADLINE) {
        val peers = mapOf(a to b, b to a)
        while (true) {
            delay(POLL_MILLIS)
            peers.forEach { (side, peer) ->
                side.sessions.backlog(side.accountId, peer.device)?.let { (_, peak) ->
                    most[side] = maxOf(most.getValue(side), peak)
                }
            }
            if (peers.all { (side, peer) -> side.sessions.isSettled(side.accountId, peer.device) }) break
        }
    }

    /** The bytes of the statements, headers and payloads [this] holds. */
    private fun SyncDevice.objectBytes(): Long = OBJECT_TABLES.sumOf { table ->
        queryRows(driver, accountId, "SELECT COALESCE(SUM(length(bytes)), 0) FROM $table WHERE accountId = ?", 1)
            .single()
            .toLong()
    }

    /**
     * How long the store's answer to `namedInPrivatePart` takes, by its index, beside the
     * reference scan, which reads every header of the private part; and a payload's header
     * found by its hash.
     */
    private fun printGivingQuestions(a: SyncDevice) {
        val (byIndex, byScan, payload) = a.locked { database ->
            database.transactionWithResult {
                val store = a.store()
                val entry = checkNotNull(store.heldHeaders().last { store.payloadBytes(it.header.id) != null })
                val bytes = checkNotNull(store.payloadBytes(entry.header.id))
                Triple(
                    List(REPEATS) { measure { store.namedInPrivatePart() } },
                    List(REPEATS) { measure { store.scanPrivateNames() } },
                    List(REPEATS) { measure { check(entry.header.id in store.headersOfPayload(bytes)) } },
                )
            }
        }
        println("namedInPrivatePart by the store's index: $byIndex; by the scan: $byScan")
        println("A payload's header by its hash: $payload")
    }

    private fun save(
        saver: NativeSaver,
        device: SyncDevice,
        save: NativeSave,
    ) {
        val answer = device.locked { saver.save(it, device.accountId, save, device.now) }
        check(answer is NativeSaveAnswer.Saved) { "The save was not saved: $answer." }
        device.now += 1.seconds
    }

    private fun count(
        device: SyncDevice,
        table: String,
    ): Long = queryRows(device.driver, device.accountId, "SELECT COUNT(*) FROM $table WHERE accountId = ?", 1)
        .single()
        .toLong()

    /** A driver of [file] encrypted as the desktop app's vault is, as `NativeAccountTimingsTest` makes it. */
    private fun encryptedDriver(file: File): JdbcSqliteDriver {
        val cipher = SQLiteMCSqlCipherConfig.getDefault()
            .withRawUnsaltedKey(ByteArray(KEY_SIZE) { it.toByte() })
            .build()
            .toProperties()
        return JdbcSqliteDriver(
            url = "jdbc:sqlite:file:${file.absolutePath}",
            properties = Properties().apply {
                putAll(cipher)
                put("foreign_keys", "true")
            },
        )
    }

    private inline fun measure(block: () -> Unit): Duration {
        val mark = TimeSource.Monotonic.markNow()
        block()
        return mark.elapsedNow()
    }

    private companion object {
        const val PROPERTY = "keyguard.native-account.timings"
        const val KEY_SIZE = 32
        const val ITEMS = 2_000
        const val ENTRIES = 40_000
        const val BATCH = 20
        const val KIB = 1024
        const val REPEATS = 3
        const val OWN_ENTRIES = 3_000L
        const val POLL_MILLIS = 50L
        val OBJECT_TABLES = listOf("nativeStatement", "nativeEntry", "nativePayload")
        val DEADLINE = 8.minutes
        val SYNC_DEADLINE = 15.minutes
    }
}
