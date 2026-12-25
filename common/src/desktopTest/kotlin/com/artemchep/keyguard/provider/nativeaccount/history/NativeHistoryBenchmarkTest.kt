package com.artemchep.keyguard.provider.nativeaccount.history

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.Decoded
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameJoiner
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.Parts
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionRead
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.decodeCbor
import com.artemchep.keyguard.feature.nativeaccount.give.MailboxReceivers
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.keyguard.transport.PacedRelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RELAY_QUEUE_BUDGET_UNITS
import com.artemchep.keyguard.provider.keyguard.transport.RELAY_QUEUE_BUDGET_WINDOW_MS
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueBatchLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudget
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.share.commandNow
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.store.NativeSnapshotCounts
import com.artemchep.keyguard.provider.nativeaccount.store.leaveActiveReceivers
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_FETCH_SILENT_MOST
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_FETCH_SILENT_SPAN_MS
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchPlan
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeLeaveRunner
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.ScriptedQueue
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.lockedTakingRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.readFetchInputs
import com.artemchep.keyguard.provider.nativeaccount.sync.slotFrom
import com.artemchep.keyguard.provider.nativeaccount.sync.slotTo
import com.artemchep.keyguard.provider.nativeaccount.sync.testNaming
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory
import kotlin.math.ln
import kotlin.math.pow
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Measures elapsed time, allocations and heap use for accounts holding about 16, 64 and
 * 128 MiB of statements by default. [NativeHistoryGenerator] creates the histories with
 * the protocol writers and [NativeHistoryFixtures] stores them on disk.
 *
 * - (a) a fresh load of the statements, and of the holdings with the headers;
 * - (b) one statement taken on arrival through `NativeArrivals`, with its rebuild;
 * - (c) a rebuild alone;
 * - (d) a session's first hand-over to a peer that lacks one statement of the host's;
 * - (e) flow 1 of a pairing, in memory with each side apart, and over the relay as the app runs it;
 * - (f) the full loads of the statements one statement of the host's costs with N peers;
 * - (g) what stays on the heap: a store's caches, a hand-over plan's basis;
 * - (h) the mailbox cost of saving an item, granting access and receiving a `settings`
 *   statement. Seed a settings row per inactive device and count the requests needed to
 *   drain the outbox, both unpaced and with a simulated relay budget.
 * - (i) the first round of fetching of the host, with no rotation of the silent givers yet, and
 *   one a quarter of an hour later, on a relay without and with batch lists; then the rounds of a
 *   quarter of an hour that take the rotation over every silent giver, twice.
 *
 * Then each measured at the two largest sizes extrapolated to 256 MiB, whose history the writers
 * take hours to sign; [SIZES] asks for it all the same.
 *
 * It writes a report in Markdown to the file [REPORT] names, and prints it. It runs only by the
 * task `nativeHistoryBenchmark` of `:common`, which sets [PROPERTY]; [SIZES] picks the sizes,
 * in MiB, [PEERS] the most peers of (f), and [ONLY] set to `mailbox` runs (h) and (i) alone, into
 * a report of their own beside the whole one.
 */
@Suppress("TooManyFunctions", "LargeClass") // One function for each measurement, and the report.
class NativeHistoryBenchmarkTest {
    private val report = StringBuilder()
    private val summary = mutableListOf<List<String>>()

    /** What each row of the size measured now cost, as numbers: what the notes work out from. */
    private class Sample(
        val what: String,
        val time: Duration,
        val allocated: Long,
        val loads: Long,
        val peakLive: Long? = null,
        val retained: Long? = null,
    )

    private val samples = mutableListOf<Sample>()

    /** The samples of each size measured, by the bytes of statements held: what [extrapolate] fits. */
    private val measured = mutableListOf<Pair<Long, List<Sample>>>()

    @Test
    fun `measure a native account's statements at 16, 64 and 128 MiB, and extrapolate 256 MiB`() {
        if (System.getProperty(PROPERTY) == null) {
            println("Skipped: run the task nativeHistoryBenchmark.")
            return
        }
        val root = File(System.getProperty(CACHE) ?: "build/native-history")
        val sizes = (System.getProperty(SIZES) ?: DEFAULT_SIZES).split(',').map { it.trim().toInt() }
        val fullReport = File(System.getProperty(REPORT) ?: "build/reports/native-history-benchmark.md")
        // The mailbox's rows alone, or the pairing's, go beside the whole report, which they leave as it is.
        val reportFile = when (System.getProperty(ONLY)) {
            ONLY_MAILBOX -> File(fullReport.parentFile, "native-history-benchmark-mailbox.md")
            ONLY_PAIRING -> File(fullReport.parentFile, "native-history-benchmark-pairing.md")
            ONLY_SNAPSHOTS -> File(fullReport.parentFile, "native-history-benchmark-snapshots.md")
            ONLY_CODEC -> File(fullReport.parentFile, "native-history-benchmark-codec.md")
            else -> fullReport
        }
        report.appendLine("# Native account history benchmark")
        report.appendLine()
        report.appendLine(
            "JVM: ${System.getProperty("java.vm.name")} ${System.getProperty("java.version")}, " +
                "${Runtime.getRuntime().availableProcessors()} processors, " +
                "heap at most ${NativeHistoryMeter.maxHeap.bytes()}. " +
                "Fixtures: `${root.absolutePath}`, fingerprint `${NativeHistoryFixtures.fingerprint}`.",
        )
        report.appendLine()
        report.appendLine(LEGEND)
        sizes.forEach { mib ->
            measureSizeOrSay(root, mib)
            flush(reportFile)
        }
        extrapolate(EXTRAPOLATE_MIB * MIB)
        flush(reportFile)
        println(reportFile.readText())
    }

    /** [measureSize], or what failed in the report: the sizes after it still run. */
    @Suppress("TooGenericExceptionCaught") // Whatever fails at one size is reported, and the next size runs.
    private fun measureSizeOrSay(
        root: File,
        mib: Int,
    ) {
        try {
            measureSize(root, mib)
        } catch (e: Throwable) {
            report.appendLine("\n**$mib MiB failed:** `${e::class.simpleName}: ${e.message}`\n")
            System.err.println(e.stackTraceToString())
        }
    }

    private fun flush(file: File) {
        file.parentFile.mkdirs()
        val text = StringBuilder(report)
        if (summary.isNotEmpty()) {
            text.appendLine("\n## Summary\n")
            text.append(table(SUMMARY_HEADER, summary))
        }
        file.writeText(text.toString())
    }

    // ---------------------------------------------------------------- one size

    private fun measureSize(
        root: File,
        mib: Int,
    ) {
        // The smallest stays under the pairing's limit of 16 MiB, so that flow 1 runs as it is.
        val target = if (mib <= SMALL_MIB) mib * MIB - HALF_MIB else mib * MIB
        val label = "${mib}mib"
        val made = TimeSource.Monotonic.markNow()
        val fixture = NativeHistoryFixtures.obtain(root, label, target)
        val obtained = made.elapsedNow()
        val work = createTempDirectory("native-history-$label").toFile()
        val rows = mutableListOf<List<String>>()
        val held = fixture.heldBytes
        report.appendLine("\n## $mib MiB\n")
        describe(fixture, obtained)
        try {
            val host = fixture.openHost(work)
            if (System.getProperty(ONLY) == ONLY_PAIRING) {
                rows += guarded("(e) flow 1") { pairing(host, work, held, mib) }
            } else if (System.getProperty(ONLY) == ONLY_SNAPSHOTS) {
                rows += snapshotMemory(fixture, host, work, held)
            } else if (System.getProperty(ONLY) == ONLY_CODEC) {
                rows += codec(host, held)
            } else {
                if (System.getProperty(ONLY) != ONLY_MAILBOX) rows += beforeTheMailbox(fixture, host, work, held, mib)
                // (h) and (i): the mailbox.
                rows += mailbox(host, held)
                // The leave restores storage to off. Fetch planning requires it on.
                host.setRelayStorage(true)
                listOf(false, true).forEach { batch ->
                    rows += guarded(fetchName(batch, later = false)) { fetchRounds(host, held, batch) }
                }
                rows += guarded(ROTATION_ROW) { listOf(rotation(host, held)) }
            }
            host.driver.close()
        } finally {
            // What was measured goes in the report, also where a later step failed.
            report.append(table(HEADER, rows))
            notes(fixture, rows)
            work.deleteRecursively()
        }
    }

    /** (a) to (g) of one size, on [host] and the guest, which it closes. */
    @Suppress("LongMethod") // The steps of one size, in the order they change the devices.
    private fun beforeTheMailbox(
        fixture: NativeHistoryFixture,
        host: SyncDevice,
        work: File,
        held: Long,
        mib: Int,
    ): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val guest = fixture.openGuest(work)

        // (a) and (g): a fresh load, what it keeps.
        rows += row("(a) load: `statements()`, fresh store, host", host, held, warm = true) {
            host.locked { database ->
                database.transactionWithResult {
                    NativeAccountStore(database, host.token, host.primitives).also { it.statements() }
                }
            }
        }
        rows += row("(a) load: `holdings()` with headers, fresh store, host", host, held, warm = true) {
            host.locked { database ->
                database.transactionWithResult {
                    NativeAccountStore(database, host.token, host.primitives).holdings()
                }
            }
        }
        val guestEnds = guest
            .locked { NativeHanding(guest.primitives).view(it, guest.accountId, host.device, guest.now) }
            ?.ends
        rows += row("(g) one hand-over plan held (its `Basis`), host", host, held, warm = true) {
            host.locked { plan(host, it, guest.device, guestEnds) }
        }
        rows += row("(g) $PLANS hand-over plans held, each of its own load, host", host, held) {
            List(PLANS) { host.locked { plan(host, it, guest.device, guestEnds) } }
        }

        // (c) a rebuild alone.
        listOf(guest, host).forEach { device ->
            rows += row("(c) rebuild alone, ${role(device, host)}", device, held, retain = false, warm = true) {
                device.locked { database ->
                    database.transaction {
                        val store = NativeAccountStore(database, device.token, device.primitives)
                        NativeAccountRows(database, store, device.primitives).rebuild(device.now)
                    }
                }
            }
        }

        // The host signs a grant to the guest; (b) the guest takes it alone. Then both again
        // with relay storage on, as the app has it by default.
        rows += signAndArrive(host, guest, held)
        rows += signAndArriveRelayOn(host, guest, held)

        // (d) one more grant, and the first session after it.
        rows += guarded("(d) first session after one more host `grant`") { handOver(host, guest, held) }

        // (f) one statement of the host's with N peers, copies of the guest.
        guest.driver.close()
        val peers = (System.getProperty(PEERS)?.toInt() ?: DEFAULT_PEERS)
            // Every peer is a device in this JVM: 15 at 128 MiB do not fit 12 GiB of heap together.
            .let { most -> if (mib >= LARGE_MIB) minOf(most, LARGE_PEERS) else most }
            .coerceAtMost(fixture.guestDevices)
        listOf(1, peers).distinct().filter { it > 0 }.forEach { n ->
            rows += guarded("(f) one host `grant` with $n peers") { withPeers(fixture, work, host, n, held) }
        }
        // (f) again with one peer and the People screen open on the host: `people()` and `thisDevice()`.
        if (peers > 0) {
            rows += guarded("(f) one host `grant` with 1 peer, People open") {
                withPeers(fixture, work, host, 1, held, peopleOpen = true)
            }
        }

        // (e) flow 1.
        rows += guarded("(e) flow 1") { pairing(host, work, held, mib) }
        return rows
    }

    private fun describe(
        fixture: NativeHistoryFixture,
        obtained: Duration,
    ) {
        val shape = fixture.section("shape.")
        report.appendLine(
            "${fixture.heldBytes.bytes()} of statements held in ${fixture.heldCount.grouped()} statements " +
                "(${fixture.signedCount.grouped()} signed, ${fixture.manifest.getProperty("voidCount")} made void). " +
                "${shape["people"]} people (${shape["removedPeople"]} removed), " +
                "${shape["activeDevices"]} active devices (${shape["removedDevices"]} removed), " +
                "${shape["collections"]} collections, ${shape["liveGrants"]} live grants, ${shape["keys"]} keys.",
        )
        report.appendLine()
        val run = if (obtained.inWholeSeconds < 2) "reused it" else "took ${obtained.pretty()}"
        report.appendLine(
            "Signed by the module's writers in ${fixture.generatedSeconds.seconds()}, taken by both devices in " +
                "${fixture.takenSeconds.seconds()} (once; this run $run).",
        )
        report.appendLine()
        val total = fixture.totalSigned()
        val kinds = fixture.section("kind.")
            .map { (kind, tally) -> kind to tally.split(' ').map { it.toLong() } }
            .sortedByDescending { (_, tally) -> tally[1] }
            .map { (kind, tally) ->
                val (count, bytes) = tally
                listOf("`$kind`", count.grouped(), bytes.bytes(), (bytes / count).grouped(), percent(bytes, total))
            }
        report.append(table(listOf("Kind", "Signed", "Bytes", "Average bytes", "Share of bytes signed"), kinds))
        report.appendLine()
    }

    private fun NativeHistoryFixture.totalSigned(): Long =
        section("kind.").values.sumOf { it.substringAfter(' ').toLong() }

    // ---------------------------------------------------------------- the measurements

    /** A row of the table: [block] measured on [device], with its full loads of the statements. */
    @Suppress("LongParameterList") // What, where, how, and the notes beside it.
    private fun row(
        what: String,
        device: SyncDevice,
        held: Long,
        retain: Boolean = true,
        warm: Boolean = false,
        /** The full loads of the other devices that take part, the guest's or the peers'. */
        others: () -> Long = { 0L },
        /** The devices whose statement snapshots and point reads the row counts: all that take part. */
        devices: () -> List<SyncDevice> = { listOf(device) },
        notes: (Measured<*>) -> String = { "" },
        block: () -> Any?,
    ): List<String> {
        if (warm) block()
        val loads = device.statementLoads
        val othersLoads = others()
        val holders = HolderUse.of(devices())
        val measured = NativeHistoryMeter.measure(retain, block = block)
        val spent = device.statementLoads - loads
        val holder = holders.since(devices())
        samples += Sample(
            what = what,
            time = measured.time,
            allocated = measured.allocated,
            loads = spent + others() - othersLoads,
            peakLive = measured.peakLive,
            retained = measured.retained,
        )
        println("$what: ${measured.time.pretty()}, ${measured.allocated.bytes()} allocated")
        return listOf(
            what,
            measured.time.pretty(),
            measured.allocated.bytes(),
            measured.peakLive?.let { "${it.bytes()} (${ratio(it, held)})" } ?: "—",
            measured.retained?.let { "${it.bytes()} (${ratio(it, held)})" } ?: "—",
            spent.toString(),
            listOf(notes(measured), holder).filter { it.isNotEmpty() }.joinToString("; "),
        )
    }

    /**
     * The host signs a grant to the guest through the app's command, with its pass; then (b) the
     * guest takes that statement alone, a bundle of it through `NativeArrivals`, with its rebuild.
     */
    private fun signAndArrive(
        host: SyncDevice,
        guest: SyncDevice,
        held: Long,
    ): List<List<String>> {
        var grant: Pair<Id, ByteArray>? = null
        val signing = row(signing(on = false), host, held, retain = false) {
            grant = signGrant(host, guest.person)
        }
        return listOf(signing, arrival(host, guest, held, checkNotNull(grant), on = false))
    }

    /**
     * As [signAndArrive], with relay storage on, as the app has it by default: on the host while
     * it signs, then on the guest while it takes the grant. Each may need more heap than the
     * benchmark has ([guarded]); where the signing does, the grant is signed again with it off.
     */
    private fun signAndArriveRelayOn(
        host: SyncDevice,
        guest: SyncDevice,
        held: Long,
    ): List<List<String>> {
        val notActive = host.locked { AccountState.of(host.store().statementHoldings()) }
            .devices.count { !it.value.active }
        val why = { _: Measured<*> -> "$notActive devices that are not active, none written for" }
        var grant: Pair<Id, ByteArray>? = null
        host.setRelayStorage(true)
        val signing = guarded(signing(on = true)) {
            listOf(
                row(signing(on = true), host, held, retain = false, notes = why) {
                    grant = signGrant(host, guest.person)
                },
            )
        }
        host.setRelayStorage(false)
        val signed = grant ?: signGrant(host, guest.person)
        guest.setRelayStorage(true)
        val arrival = guarded(arrivalName(on = true)) { listOf(arrival(host, guest, held, signed, on = true, why)) }
        guest.setRelayStorage(false)
        return signing + arrival
    }

    private fun signing(on: Boolean) = "host signs a `grant` (app command, with its pass), relay storage ${onOff(on)}"

    private fun arrivalName(on: Boolean) =
        "(b) arrival: that `grant` alone, `NativeArrivals` with its rebuild, guest, relay storage ${onOff(on)}"

    private fun onOff(on: Boolean) = if (on) "on" else "off"

    /** (b) The guest takes [grant], the host's, alone in a bundle through `NativeArrivals`, with its rebuild. */
    @Suppress("LongParameterList") // Who gives, who takes, what, and the notes.
    private fun arrival(
        host: SyncDevice,
        guest: SyncDevice,
        held: Long,
        grant: Pair<Id, ByteArray>,
        on: Boolean,
        notes: (Measured<*>) -> String = { "" },
    ): List<String> {
        val (grantId, grantBytes) = grant
        // A session read the guest's statements at the number the grant finds, as one would.
        warmSnapshot(guest)
        val arrival = row(arrivalName(on), guest, held, retain = false, notes = notes) {
            val arrivals = NativeArrivals(guest.primitives, snapshots = guest.snapshots)
            val read = arrivals.read(Bundle(statements = listOf(PublicBytes(grantBytes))))
            guest.lockedTakingRemovals { database, removals ->
                arrivals.takeIn(database, guest.accountId, host.device, read, emptySet(), guest.now, removals)
            }
        }
        check(guest.holds(grantId)) { "The guest did not take the grant." }
        return arrival
    }

    /**
     * [block]'s rows; or, where the heap runs out, one row that says so: a measurement that
     * needs more heap than the benchmark has, which the next ones do not need.
     */
    private fun guarded(
        what: String,
        block: () -> List<List<String>>,
    ): List<List<String>> = try {
        block()
    } catch (e: OutOfMemoryError) {
        System.err.println(e.stackTraceToString())
        val heap = NativeHistoryMeter.maxHeap.bytes()
        listOf(listOf(what, "out of heap", "—", "—", "—", "—", "`OutOfMemoryError` with $heap of heap"))
    }

    /** A hand-over plan toward [peer] made under the lock of [device], as a session makes one. */
    private fun plan(
        device: SyncDevice,
        database: com.artemchep.keyguard.data.Database,
        peer: Id,
        ends: com.artemchep.keyguard.feature.nativeaccount.codec.Ends?,
    ) = database.transactionWithResult {
        NativeHanding(device.primitives).plan(database, device.accountId, peer, ends, emptySet(), PeerHas())
    }

    /** The host signs, through the app's command, a grant to [to] of a collection they lack. */
    private fun signGrant(
        host: SyncDevice,
        to: Id,
    ): Pair<Id, ByteArray> {
        val collection = host.locked {
            val state = AccountState.of(host.store().statementHoldings())
            state.collections.sorted().first { state.accessOf(to, it) == null }
        }
        val answer = runBlocking {
            host.commandNow { database, seed, now, after ->
                grant(database, host.accountId, collection, to, GrantLevel.View, seed, now, after)
            }
        }
        val id = (answer as? NativeHostAnswer.Signed)?.statements?.firstOrNull() ?: error("The grant: $answer.")
        return id to checkNotNull(host.locked { host.store().statementBytes(id) })
    }

    /**
     * (d) The host signs one more grant; then the first session between it and the guest, run
     * until both are settled: what crossed from the host, and the loads on both sides.
     */
    private fun handOver(
        host: SyncDevice,
        guest: SyncDevice,
        held: Long,
    ): List<List<String>> {
        val (grant, _) = signGrant(host, guest.person)
        val byHost = host.locked { host.store().statements().statements.values.count { it.by == host.person } }
        val loads = guest.statementLoads
        val counts = StreamCounts()
        var settled = false
        val what = "(d) first session after one more host `grant`, until settled"
        val session = row(what, host, held, retain = false, others = { guest.statementLoads }, devices = {
            listOf(host, guest)
        }, notes = {
            "${counts.statements.get().grouped()} statements (${counts.statementBytes.get().bytes()}) in " +
                "${counts.bundles.get()} bundles, ${counts.bytes.get().bytes()} on the stream from the host; " +
                "the host signed ${byHost.grouped()} of the statements held; " +
                "guest loads ${guest.statementLoads - loads}" + if (settled) "" else "; **not settled**"
        }) {
            val scope = sessionScope()
            runBlocking {
                val counter = AtomicLong()
                val running = scope.countedLink(host, guest, counter, counts)
                settled = awaitSettled(listOf(running), counter) { guest.holds(grant) }
                running.link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
            }
            scope.cancel()
        }
        if (!settled) dropLastSample()
        return listOf(session)
    }

    /** The last row measured did not end as it should: its numbers stay in its row, and go in no note. */
    private fun dropLastSample() {
        samples.removeAt(samples.lastIndex)
    }

    /**
     * (f) [n] peers, copies of the guest's device as it is now, each a device of the guest's own,
     * linked to the host and settled; then one grant of the host's, until every peer holds it and
     * all are settled: the full loads on the host and on the peers.
     */
    @Suppress("LongParameterList") // The fixture, where, who, how many, and whether People is open.
    private fun withPeers(
        fixture: NativeHistoryFixture,
        work: File,
        host: SyncDevice,
        n: Int,
        held: Long,
        peopleOpen: Boolean = false,
    ): List<List<String>> {
        val source = File(work, "G1.sqlite")
        val peers = List(n) { fixture.openPeer(work, it, source) }
        val rows = mutableListOf<List<String>>()
        val scope = sessionScope()
        try {
            val counter = AtomicLong()
            val links = peers.map { scope.link(host, it, counter) }
            val first = runBlocking { awaitSettled(links, counter) { true } }
            if (peopleOpen) scope.openPeople(host)
            val peerLoads = peers.sumOf { it.statementLoads }
            var settled = false
            val open = if (peopleOpen) ", People open on the host" else ""
            val what = "(f) one host `grant` with $n peer${if (n == 1) "" else "s"}$open, until all settled"
            rows += row(what, host, held, retain = false, others = { peers.sumOf { it.statementLoads } }, devices = {
                listOf(host) + peers
            }, notes = {
                val spent = peers.sumOf { it.statementLoads } - peerLoads
                "peers' loads $spent (${"%.1f".format(Locale.ROOT, spent.toDouble() / n)} each)" +
                    (if (settled) "" else "; **not settled**") +
                    (if (first) "" else "; the first sync did not settle")
            }) {
                val grant = signGrant(host, peers.first().person).first
                settled = runBlocking { awaitSettled(links, counter) { peers.all { it.holds(grant) } } }
            }
            if (!settled || !first) dropLastSample()
            runBlocking {
                links.forEach { it.link.cut() }
                links.flatMap { it.jobs }.forEach { it.cancelAndJoin() }
            }
        } finally {
            scope.cancel()
            peers.forEach { it.driver.close() }
            peers.indices.forEach { File(work, "P$it.sqlite").delete() }
        }
        return rows
    }

    /**
     * (s) What the vault keeps of one account between transactions: one snapshot entry, warmed,
     * with no store left, as published and with every lazy worked out, beside a fresh store's
     * `statements()` (a); then what a loss holds at once: the guest takes the host's revokes, each
     * of a collection it reads by that grant alone, cold by a plain store or warm on its snapshot,
     * each take rolled back and repeated, the heap sampled across them. The host keeps the revokes.
     */
    private fun snapshotMemory(
        fixture: NativeHistoryFixture,
        host: SyncDevice,
        work: File,
        held: Long,
    ): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val guest = fixture.openGuest(work)
        rows += row("(a) load: `statements()`, fresh store, host", host, held, warm = true) {
            host.locked { database ->
                database.transactionWithResult {
                    NativeAccountStore(database, host.token, host.primitives).also { it.statements() }
                }
            }
        }
        listOf(host to false, host to true, guest to true).forEach { (device, forced) ->
            val what = "(s) one snapshot entry, warmed, retained alone, " +
                (if (forced) "every lazy worked out" else "as published") + ", ${role(device, host)}"
            rows += row(what, device, held, warm = true) { warmedEntry(device, forced) }
        }
        val revokes = signRevokes(host, guest, LOSSES)
        val one = revokes.first()
        val all = revokes.flatten()
        listOf(false, true).forEach { warm ->
            val how = if (warm) "warm, on the snapshot" else "cold, a plain store"
            if (warm) warmSnapshotOf(guest)
            rows += row("(s) loss: one `revoke`, $how, guest, $LOSS_REPEATS times", guest, held, retain = false) {
                check(takeLosses(guest, one, warm, LOSS_REPEATS) == 1)
            }
            val several = "(s) losses: $LOSSES `revoke`s in one arrival, $how, guest, $LOSS_REPEATS times"
            rows += row(several, guest, held, retain = false) {
                check(takeLosses(guest, all, warm, LOSS_REPEATS) == LOSSES)
            }
        }
        guest.driver.close()
        return rows
    }

    /**
     * (k) The codec in memory, with no database: every statement of the host, read once from its
     * rows, decoded as a load decodes it, then only its CBOR, then only its id's hash; the headers
     * of a bundle of [BUNDLE_ROWS] rows of the host's device ([headerRows]); and that bundle, each
     * row with its `deviceAdd`, through the parts of a session's messages, written and read. The
     * notes count the calls of the native library.
     */
    private fun codec(
        host: SyncDevice,
        held: Long,
    ): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val stored = storedStatements(host)
        val calls = CryptoCalls()
        val primitives = Primitives(calls.crypto(testNativeCrypto))
        val statements = Statements(primitives)
        val counted = { _: Measured<*> -> calls.describe() }
        val count = "${stored.size.toLong().grouped()} statements, ${stored.sumOf { it.bytes.size.toLong() }.bytes()}"
        val decode = "(k) decode in memory: `Statements.read` + `toStatement`, $count"
        rows += row(decode, host, held, warm = true, notes = counted) {
            calls.reset()
            stored.map { row ->
                val read = statements.read(row.bytes) as Read.Ok
                read.value.toStatement(StatementSignatures(person = row.personSigned, device = row.deviceSigned))
            }
        }
        rows += row("(k) `decodeCbor` alone, the same", host, held, retain = false, warm = true, notes = counted) {
            calls.reset()
            stored.count { decodeCbor(it.bytes) is Decoded.Item }
        }
        val hashed = "(k) `H(\"id/statement\", …)` alone, the same"
        rows += row(hashed, host, held, retain = false, warm = true, notes = counted) {
            calls.reset()
            stored.sumOf { primitives.hash("id/statement", it.bytes).size }
        }
        val bundle = deviceAddBundle(host, BUNDLE_ROWS)
        rows += headerRows(host, held, bundle, primitives, calls)
        val naming = BundleNaming.of(primitives)
        val what = "(k) a bundle of ${BUNDLE_ROWS.toLong().grouped()} rows of one device, each with its `deviceAdd`: " +
            "`Parts.bundle`, `SessionMessages.write` and `read`"
        rows += row(what, host, held, retain = false, warm = true, notes = { calls.describe() + "; $parts parts" }) {
            calls.reset()
            val made = Parts.bundle(bundle)
            parts = made.size
            made.sumOf { part ->
                val read = SessionMessages.read(SessionMessages.write(part, naming), naming) as SessionRead.Ok
                (read.message as SessionMessage.BundlePart).bundle.entries.size
            }.also { check(it == BUNDLE_ROWS) }
        }
        return rows
    }

    /**
     * (k) The headers of [bundle], of one chain, decoded in memory: the fixture's stores hold no
     * headers, so these stand in for them. Once with one [Entries], as a vault reads them, and
     * once with a new one for each header, which keeps no key id of a private part between them.
     */
    private fun headerRows(
        host: SyncDevice,
        held: Long,
        bundle: Bundle,
        primitives: Primitives,
        calls: CryptoCalls,
    ): List<List<String>> {
        val counted = { _: Measured<*> -> calls.describe() }
        val headers = bundle.entries.map { it.header.toByteArray() }
        val count = "${headers.size.toLong().grouped()} headers of one chain, " +
            headers.sumOf { it.size.toLong() }.bytes()
        val entries = Entries(primitives)
        val oneEntries = "(k) decode in memory: `Entries.read`, $count, one `Entries`"
        val one = row(oneEntries, host, held, warm = true, notes = counted) {
            calls.reset()
            headers.map { (entries.read(it) as Read.Ok).value }
        }
        val newEntries = "(k) the same, a new `Entries` for each header"
        val apart = row(newEntries, host, held, retain = false, warm = true, notes = counted) {
            calls.reset()
            headers.map { (Entries(primitives).read(it) as Read.Ok).value }
        }
        return listOf(one, apart)
    }

    /** The parts the last bundle of [codec] went in. */
    private var parts = 0

    /** (e) Flow 1 from the host: in memory, each side apart; and over the relay where the format lets it. */
    private fun pairing(
        host: SyncDevice,
        work: File,
        held: Long,
        mib: Int,
    ): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val limit = System.getProperty(INSTALL_MIB)?.toInt() ?: DEFAULT_INSTALL_MIB
        val install = mib <= limit
        val loads = host.statementLoads
        val holders = HolderUse.of(listOf(host))
        val measured = measureAddDevicePairing(host, work, install)
        val hostLoads = host.statementLoads - loads
        // The showing app's transactions take the host's snapshot, as the app's do.
        val holder = holders.since(listOf(host))
        listOf(measured.showerApp, measured.shower, measured.reader).forEach { side ->
            samples += Sample("(e) flow 1 in memory: ${side.name}", side.time, side.allocated, 0L, side.peakLive)
            val notes = "${side.steps} steps; ${side.sent.bytes()} of frames written; the peak holds both sides " +
                "and the frames waiting"
            rows += listOf(
                "(e) flow 1 in memory: ${side.name}",
                side.time.pretty(),
                side.allocated.bytes(),
                "${side.peakLive.bytes()} (${ratio(side.peakLive, held)})",
                "—",
                if (side === measured.showerApp) hostLoads.toString() else "—",
                if (side === measured.showerApp) "$notes; $holder" else notes,
            )
        }
        listOf(measured.install to false, measured.installRelayOn to true).forEach { (installed, on) ->
            val name = "(e) flow 1 in memory: new device installs, relay storage ${onOff(on)}"
            rows += if (installed == null) {
                val why = "run up to $limit MiB (`$INSTALL_MIB`)"
                listOf(name, "not run", "—", "—", "—", "—", why)
            } else {
                val install = installed.measured
                samples += Sample(name, install.time, install.allocated, 0L, install.peakLive)
                listOf(
                    name,
                    install.time.pretty(),
                    install.allocated.bytes(),
                    install.peakLive?.let { "${it.bytes()} (${ratio(it, held)})" } ?: "—",
                    "—",
                    "—",
                    "`takeStatements` of every statement, then a rebuild; " +
                        "${installed.outboxRows.grouped()} mailbox rows written; " +
                        "${installed.peerReads.grouped()} reads of one device's `nativePeer` row, " +
                        "${installed.personChunkReads.grouped()} of the persons of many at once",
                )
            }
        }
        measured.takeAlone?.let { rows += takeAlone(it, held) }
        println(measured.timeline.joinToString("\n"))
        rows += readerAlone(host, held)
        val rtts = System.getProperty(RELAY_RTTS)?.split(',')?.map { it.trim().toLong() } ?: listOf(0L)
        rtts.forEach { rtt -> rows += relayPairing(host, held, rtt) }
        return rows
    }

    /** (e) The new device's `takeStatements` alone, as its install calls it; then a call that offers nothing. */
    private fun takeAlone(
        taken: TakenAlone,
        held: Long,
    ): List<String> {
        val name = "(e) flow 1 in memory: new device's `takeStatements` alone"
        val alone = taken.install
        samples += Sample(name, alone.time, alone.allocated, 0L, alone.peakLive)
        val nothing = taken.nothing
        return listOf(
            name,
            alone.time.pretty(),
            alone.allocated.bytes(),
            alone.peakLive?.let { "${it.bytes()} (${ratio(it, held)})" } ?: "—",
            "—",
            "—",
            "the install's call alone, from an empty store: ${alone.value.grouped()} statements answered; " +
                "a call that offers nothing, on the ${taken.held.grouped()} statements it took: " +
                "${(nothing.time / NOTHING_CALLS).inWholeMicroseconds} µs and " +
                "${(nothing.allocated / NOTHING_CALLS).bytes()} " +
                "each, the mean of $NOTHING_CALLS",
        )
    }

    /** (e) Flow 1's reader alone, one message at a time as the app's wire hands them, where the format lets it. */
    private fun readerAlone(
        host: SyncDevice,
        held: Long,
    ): List<String> {
        val what = "(e) flow 1 in memory: reader alone, one message at a time"
        if (held > PAIRING_LIMIT) {
            val why = "the showing device refuses over 16 MiB or 16,384 statements (`PAIRING_STATEMENTS_LIMIT`)"
            return listOf(what, "not run", "—", "—", "—", "—", why)
        }
        val alone = measureReaderAlone(host)
        samples += Sample(what, alone.time, alone.allocated, 0L, alone.peakLive, alone.retained)
        return listOf(
            what,
            alone.time.pretty(),
            alone.allocated.bytes(),
            "${alone.peakLive.bytes()} (${ratio(alone.peakLive, held)})",
            "${alone.retained.bytes()} (${ratio(alone.retained, held)})",
            "—",
            "${alone.messages} messages taken; ${alone.beforeFirst.bytes()} " +
                "(${ratio(alone.beforeFirst, held)}) held after the last Statements message, " +
                "${alone.afterFirst.bytes()} (${ratio(alone.afterFirst, held)}) after message 1; " +
                "ended ${alone.end?.let { it::class.simpleName }}; the showing side and the messages " +
                "that wait are taken off",
        )
    }

    /** (e) Flow 1 from the host over the relay, as the app runs it on both sides, where the format lets it. */
    private fun relayPairing(
        host: SyncDevice,
        held: Long,
        rtt: Long,
    ): List<String> {
        val what = "(e) flow 1 over the relay, the app on both sides" + if (rtt > 0L) ", $rtt ms round trip" else ""
        if (held > PAIRING_LIMIT) {
            val why = "the reader refuses over 16 MiB or 16,384 statements (`PAIRING_STATEMENTS_LIMIT`)"
            return listOf(what, "not run", "—", "—", "—", "—", why)
        }
        val relay = measureRelayPairing(host, rtt)
        val (readerEnd, showerEnd) = relay.measured.value
        return listOf(
            what,
            relay.measured.time.pretty(),
            relay.measured.allocated.bytes(),
            relay.measured.peakLive?.let { "${it.bytes()} (${ratio(it, held)})" } ?: "—",
            "—",
            "—",
            "both sides in one JVM; ${relay.showerSent.bytes()} sent by the showing device; " +
                "ended ${readerEnd::class.simpleName}/${showerEnd::class.simpleName}",
        )
    }

    // ---------------------------------------------------------------- the mailbox

    /**
     * (h) The host takes a `settings` of its own, as a later build of it signs one, with relay
     * storage on: the rows the store writes (`NativeAccountStore.toLeave`), and their cost. Then
     * one forced leave of what is due ([leaveTurn]). Where the `settings` runs out of heap, it
     * is taken with relay storage off and its rows written as the store writes them, so that the
     * leave still runs.
     */
    private fun mailbox(
        host: SyncDevice,
        held: Long,
    ): List<List<String>> {
        val rows = storing(host, held).toMutableList()
        host.clearOutbox()
        val notActive = host.locked { AccountState.of(host.store().statementHoldings()) }
            .devices.count { !it.value.active }
        val bytes = host.laterBuildSettings(1uL)
        val settings = assertIsStatement(host, bytes)
        host.setRelayStorage(true)
        rows += guarded(SETTINGS_ROW) {
            val reads = host.peerReads
            listOf(
                row(SETTINGS_ROW, host, held, retain = false, notes = {
                    "${host.outboxRows().grouped()} rows written, for ${host.outboxReceivers().grouped()} devices; " +
                        "$notActive devices that are not active; " +
                        "${(host.peerReads - reads).grouped()} reads of one device's `nativePeer` row"
                }) { arriveOwn(host, bytes) },
            )
        }
        host.setRelayStorage(false)
        if (!host.holds(settings)) {
            arriveOwn(host, bytes)
            host.writeRowsAsToLeave(settings)
            rows += listOf(
                "(h) the same rows, written by the benchmark",
                "—",
                "—",
                "—",
                "—",
                "—",
                "${host.outboxRows().grouped()} rows: the `settings` taken with relay storage off, " +
                    "then a row for each device the store would write one for",
            )
        } else {
            // Exercise a large outbox by seeding a settings row for every inactive device.
            val before = host.outboxRows()
            host.writeRowsAsToLeave(settings)
            rows += listOf(
                "(h) settings rows seeded for inactive devices",
                "—",
                "—",
                "—",
                "—",
                "—",
                "${(host.outboxRows() - before).grouped()} rows, one per inactive device",
            )
        }
        rows += guarded(LEAVE_ROW) { listOf(leaveTurn(host, held, settings)) }
        // The same rows again, for the same leave paced by the relay's budget; the letters of the
        // leave before are forgotten, which would answer the same rows for a day.
        host.writeRowsAsToLeave(settings)
        host.forgetLetters()
        rows += guarded(PACED_LEAVE_ROW) { listOf(leaveTurn(host, held, settings, paced = true)) }
        return rows
    }

    /**
     * (h) What storing one object of its own costs the host, with relay storage off and then on:
     * a new item of a collection (one entry), then a `grant` it signs through the app's command.
     * With it on, the store writes their rows for the mailbox (`NativeAccountStore.toLeave`);
     * with it off, none.
     */
    private fun storing(
        host: SyncDevice,
        held: Long,
    ): List<List<String>> {
        // A person in the account that some collection is not granted to.
        val to = host.locked {
            val state = AccountState.of(host.store().statementHoldings())
            state.people.filterValues { it }.keys.sorted().first { person ->
                person != host.person && state.collections.any { state.accessOf(person, it) == null }
            }
        }
        return listOf(false, true).flatMap { on ->
            host.setRelayStorage(on)
            try {
                val item = "(h) host saves a new item of its own, relay storage ${onOff(on)}"
                val grant = "(h) host signs a `grant` (app command, with its pass), relay storage ${onOff(on)}"
                guarded(item) {
                    listOf(row(item, host, held, retain = false, notes = rowsWritten(host)) { saveItem(host) })
                } + guarded(grant) {
                    listOf(row(grant, host, held, retain = false, notes = rowsWritten(host)) { signGrant(host, to) })
                }
            } finally {
                host.setRelayStorage(false)
            }
        }
    }

    /**
     * Count the outbox rows written during the measurement and the reads of individual `nativePeer`
     * rows. Only a new `deviceAdd` needs to record a device's person.
     */
    private fun rowsWritten(host: SyncDevice): (Measured<*>) -> String {
        val before = host.outboxRows()
        val reads = host.peerReads
        return {
            "${(host.outboxRows() - before).grouped()} mailbox rows written; " +
                "${(host.peerReads - reads).grouped()} reads of one device's `nativePeer` row"
        }
    }

    /** The host saves, as the app does, a new note in the first collection it writes to: one entry. */
    private fun saveItem(host: SyncDevice) {
        val collection = host.locked { database ->
            database.collectionQueries.getByAccountId(host.accountId).executeAsList()
                .first { !it.data_.readOnly }
                .collectionId
        }
        val answer = runBlocking {
            NativeAccountSave(host.manager, testNativeCrypto, host.clock, host.sessions, host.snapshots)
                .invoke(host.accountId, NativeSave(listOf(NativeChange.NewItem(noteRow("Benchmark"), collection))))
                .bind()
        }
        check(answer is NativeSaveAnswer.Saved) { "The save: $answer." }
    }

    /** The `settings` [bytes], taken by [host] as an arrival of its own: `NativeArrivals`, with its rebuild. */
    private fun arriveOwn(
        host: SyncDevice,
        bytes: PublicBytes,
    ) {
        val arrivals = NativeArrivals(host.primitives, snapshots = host.snapshots)
        val read = arrivals.read(Bundle(statements = listOf(bytes)))
        host.lockedTakingRemovals { database, removals ->
            arrivals.takeIn(database, host.accountId, host.device, read, emptySet(), host.now, removals)
        }
    }

    /** The id of the statement [bytes], as [device] reads it. */
    private fun assertIsStatement(
        device: SyncDevice,
        bytes: PublicBytes,
    ): Id {
        val read = Statements(device.primitives).read(bytes.toByteArray()) as? Read.Ok<StatementObject>
        return checkNotNull(read?.value).id
    }

    /** Every row of the mailbox of [this] device's account goes. */
    private fun SyncDevice.clearOutbox() = locked { database ->
        database.transaction {
            val outbox = NativeOutbox(database, accountId)
            outbox.receivers().forEach { outbox.removeAll(it.receiver) }
        }
    }

    /** The letters [this] device left devices that are not active are forgotten: the next goes whatever it holds. */
    private fun SyncDevice.forgetLetters() = locked { database ->
        database.transaction {
            driver.execute(null, "UPDATE nativePeer SET letter = NULL, letterAt = NULL WHERE accountId = ?", 1) {
                bindString(0, accountId)
            }
        }
    }

    private fun SyncDevice.outboxRows(): Long =
        rows("SELECT count(*) FROM nativeOutbox WHERE accountId = ?", 1).single().toLong()

    private fun SyncDevice.outboxReceivers(): Long =
        rows("SELECT count(DISTINCT receiver) FROM nativeOutbox WHERE accountId = ?", 1).single().toLong()

    /** A row of [statement], the host's `settings`, for every device the store writes one for: all it leaves to. */
    private fun SyncDevice.writeRowsAsToLeave(statement: Id) = locked { database ->
        database.transaction {
            val receivers = checkNotNull(leaveReceivers(database, store(), now.toEpochMilliseconds()))
            val outbox = NativeOutbox(database, accountId)
            val at = now.toEpochMilliseconds()
            receivers.all.forEach { outbox.add(it, NativeOutboxIds(statements = listOf(statement)), at) }
        }
    }

    /**
     * (h) One forced leave of what is due on the host, as a sync forces it, against a relay that
     * counts its requests ([ScriptedQueue]): turn after turn until nothing more is due, or
     * [LEAVE_MINUTES]. An active device with nothing due when it starts is made due as the first
     * leave is made, as a save while the turn runs would: how long it waits to be left its item.
     * Where [paced], its requests wait for the relay's budget ([RelayQueueBudget]) on a clock that
     * moves on to the end of each wait at once: the minutes it would take, simulated. Relay storage
     * is on while it runs, as for any leave: one with it off leaves nothing.
     */
    // The relay, the device made due, the leave, and what the notes say of it.
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun leaveTurn(
        host: SyncDevice,
        held: Long,
        settings: Id,
        paced: Boolean = false,
    ): List<String> {
        val mail = TestMail()
        val queue = ScriptedQueue(mail.mailbox)
        val simulated = AtomicLong(0L)
        val takes = Collections.synchronizedList(mutableListOf<Pair<Long, Int>>())
        val budget = RelayQueueBudget(
            nowMs = simulated::get,
            sleep = { ms -> simulated.accumulateAndGet(simulated.get() + ms, ::maxOf) },
        ).also { it.onTaken = { at, units, _, _ -> takes += at to units } }
        val dueAtSimulated = AtomicLong(-1L)
        val servedAtSimulated = AtomicLong(-1L)
        val now = host.now.toEpochMilliseconds()
        val receivers = host.locked { database -> checkNotNull(leaveReceivers(database, host.store(), now)) }
        val due = receivers.active.first()
        host.locked { database ->
            database.transaction {
                NativeOutbox(database, host.accountId).removeAll(due)
                // Told its ends: no item of ends alone is due for it.
                NativePeers(database, host.accountId).recordTold(due, PublicBytes(ByteArray(DIGEST_BYTES)), now)
            }
        }
        val withRows = host.outboxReceivers()
        val slot = host.slotTo(due)
        val dueAt = AtomicReference<TimeMark?>()
        val dueTurn = AtomicInteger(0)
        val servedAfter = AtomicReference<Duration?>()
        val servedBefore = AtomicInteger(-1)
        val served = Collections.synchronizedSet(LinkedHashSet<String>())
        queue.onAdd = { ref, _, pass ->
            pass().also { answer ->
                if (answer is RelayQueueResult.Done) {
                    if (ref.slot == slot && servedAfter.get() == null) {
                        servedAfter.set(dueAt.get()?.elapsedNow())
                        servedBefore.set(served.size)
                        servedAtSimulated.set(simulated.get())
                    }
                    served += ref.slot
                }
            }
        }
        val deadline = (System.getProperty(LEAVE_MINUTES)?.toLong() ?: DEFAULT_LEAVE_MINUTES).minutes
        var finished: Boolean? = null
        host.setRelayStorage(true)
        val runner = NativeLeaveRunner(host, mail, if (paced) PacedRelayMailboxQueue(queue, budget) else queue)
        // The requests of each turn, and the turn the device made due was served in.
        val perTurn = ConcurrentHashMap<Int, AtomicInteger>()
        val servedIn = AtomicInteger(-1)
        queue.beforeEach = {
            mail.relay.touchTicket(mail.ticket)
            perTurn.getOrPut(runner.leave.turns.value) { AtomicInteger() }.incrementAndGet()
        }
        val onAdd = queue.onAdd
        queue.onAdd = { ref, index, pass ->
            onAdd(ref, index, pass).also { answer ->
                if (answer is RelayQueueResult.Done && ref.slot == slot) {
                    servedIn.compareAndSet(-1, runner.leave.turns.value)
                }
            }
        }
        try {
            runner.leave.beforeCheck = { _, _ ->
                if (dueAt.get() == null) {
                    host.locked { database ->
                        val row = NativeOutboxIds(statements = listOf(settings))
                        NativeOutbox(database, host.accountId).add(due, row, now)
                    }
                    dueAt.set(TimeSource.Monotonic.markNow())
                    dueAtSimulated.set(simulated.get())
                    dueTurn.set(runner.leave.turns.value)
                }
            }
            return row(if (paced) PACED_LEAVE_ROW else LEAVE_ROW, host, held, retain = false, notes = {
                val waited = servedAfter.get()
                    ?.let {
                        "after ${it.pretty()}, ${servedBefore.get().grouped()} slots served before it, " +
                            "in turn ${servedIn.get() - dueTurn.get() + 1} after it was made due"
                    }
                    ?: "not before the leave ended"
                "${withRows.grouped()} devices with rows (${receivers.active.size} active, " +
                    "${receivers.notActive.size.grouped()} not); requests: ${queue.count("PUT").grouped()} add, " +
                    "${queue.count("LIST").grouped()} list, ${queue.count("DELETE").grouped()} delete " +
                    "(${queue.units().grouped()} units) in ${perTurn.size.grouped()} turns, at most " +
                    "${(perTurn.values.maxOfOrNull { it.get() } ?: 0).grouped()} in one; " +
                    "${runner.leave.left.value.grouped()} items left to " +
                    "${served.size.grouped()} slots; ${runner.leave.dropped.value} dropped; an active device made " +
                    "due as the first leave was made was served $waited; " + when (finished) {
                        true -> "all left"
                        false -> "ended with something not left"
                        null -> "**stopped at $deadline**"
                    } + if (paced) "; ${pacing(takes, dueAtSimulated.get(), servedAtSimulated.get())}" else ""
            }) {
                finished = try {
                    runner.leaveDue(deadline)
                } catch (_: TimeoutCancellationException) {
                    null
                }
            }
        } finally {
            runner.close()
            host.setRelayStorage(false)
        }
    }

    /** What the budget's [takes] of a paced leave came to, by its simulated clock. */
    private fun pacing(
        takes: List<Pair<Long, Int>>,
        dueAt: Long,
        servedAt: Long,
    ): String {
        val list = synchronized(takes) { takes.toList() }
        val units = list.sumOf { it.second }
        val minutes = (list.maxOfOrNull { it.first } ?: 0L) / MILLIS_PER_MINUTE.toDouble()
        val most = list.maxOfOrNull { (at, _) ->
            list.filter { it.first >= at && it.first < at + RELAY_QUEUE_BUDGET_WINDOW_MS }.sumOf { it.second }
        } ?: 0
        val served = if (dueAt >= 0L && servedAt >= 0L) "${(servedAt - dueAt) / MILLIS_PER_SECOND} s" else "—"
        return "paced: ${units.grouped()} units over ${"%.1f".format(Locale.ROOT, minutes)} simulated minutes, " +
            "at most ${most.grouped()} in any minute (the budget is $RELAY_QUEUE_BUDGET_UNITS); " +
            "the active device made due was served $served after, simulated"
    }

    private fun fetchName(
        batch: Boolean,
        later: Boolean,
    ): String {
        val round = if (later) "a fetch round 15 minutes after one that caught up" else "the first fetch round"
        return "(i) $round, a relay ${if (batch) "with" else "without"} batch lists"
    }

    /**
     * (i) The first round of fetching of the host's, with no rotation of the silent givers yet,
     * then, the rotation taken for caught up as the first round ended, one a quarter of an hour
     * later: a round as rounds are once the window keeps pace. Every slot empty, on a relay that
     * counts its requests.
     */
    private fun fetchRounds(
        host: SyncDevice,
        held: Long,
        batch: Boolean,
    ): List<List<String>> {
        host.resetFetchCursor()
        val mail = TestMail()
        val limits = mail.limits.copy(batch = if (batch) RelayMailboxQueueBatchLimits() else null)
        val fetch = NativeMailboxFetch(host.manager, host.primitives, host.sessions, host.clock)
        return listOf(false, true).map { later ->
            if (later) {
                host.catchUpFetchCursor()
                host.now += ROUND_MINUTES.minutes
            }
            val queue = ScriptedQueue(mail.mailbox)
            queue.beforeEach = { mail.relay.touchTicket(mail.ticket) }
            var round: NativeFetchRound? = null
            val plan = host.fetchPlan(batch)
            row(fetchName(batch, later), host, held, retain = false, notes = {
                val listed = queue.count("LIST") + queue.requests.filter { it.method == "LIST_MANY" }.sumOf { it.size }
                "${listed.grouped()} slots listed (${plan.active.size} active, " +
                    "${(plan.window.size + plan.catchUp.size).grouped()} of ${plan.silent.grouped()} silent) in " +
                    "${queue.requests.size.grouped()} requests, ${queue.units().grouped()} request units " +
                    "(the relay allows $RELAY_UNITS a minute); ended ${round?.end}"
            }) {
                round = runBlocking { fetch.round(host.accountId, queue, mail.ticket, limits) }
            }
        }
    }

    /**
     * (i) Rounds of fetching of the host's a quarter of an hour apart, on a relay with batch
     * lists, from no rotation yet until every silent giver was listed twice: how long the window
     * takes over all of them from a cold start, then over all of them again.
     */
    private fun rotation(
        host: SyncDevice,
        held: Long,
    ): List<String> {
        host.resetFetchCursor()
        val mail = TestMail()
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits())
        val silent = host.locked { database ->
            database.transactionWithResult<List<Id>> {
                val inputs = checkNotNull(readFetchInputs(database, host.accountId, host.primitives))
                inputs.givers.notActive.map { it.id }
            }
        }
        val names = silent.associateBy { slotFrom(host, it) }
        val fetch = NativeMailboxFetch(host.manager, host.primitives, host.sessions, host.clock)
        val start = host.now
        var rounds = 0
        var coldRounds: Int? = null
        var mostUnits = 0
        var units = 0L
        val firstPass = HashSet<Id>()
        val secondPass = HashSet<Id>()
        return row(ROTATION_ROW, host, held, retain = false, notes = {
            val cold = coldRounds?.let { "${it.grouped()} rounds (${"%.1f".format(Locale.ROOT, it * ROUND_HOURS)} h)" }
            val again = if (secondPass.size == silent.size) {
                "${(rounds - (coldRounds ?: 0)).grouped()} rounds " +
                    "(${"%.1f".format(Locale.ROOT, (rounds - (coldRounds ?: 0)) * ROUND_HOURS)} h)"
            } else {
                "not within ${rounds.grouped()} rounds"
            }
            "${silent.size.grouped()} silent givers; every one listed within ${cold ?: "—"} of a cold start, " +
                "then again within $again; at most ${mostUnits.grouped()} request units a round, " +
                "${(units / rounds.coerceAtLeast(1)).grouped()} on average"
        }) {
            while (secondPass.size < silent.size && rounds < ROTATION_MOST_ROUNDS) {
                val queue = ScriptedQueue(mail.mailbox)
                queue.beforeEach = { mail.relay.touchTicket(mail.ticket) }
                val listing = object : RelayMailboxQueue by queue {
                    override suspend fun listMany(refs: List<RelayQueueRef>) = queue.listMany(refs).also {
                        refs.forEach { ref ->
                            val giver = names[ref.slot] ?: return@forEach
                            if (coldRounds == null) firstPass += giver else secondPass += giver
                        }
                    }
                }
                runBlocking { fetch.round(host.accountId, listing, mail.ticket, limits) }
                rounds += 1
                units += queue.units()
                mostUnits = maxOf(mostUnits, queue.units())
                if (coldRounds == null && firstPass.size == silent.size) coldRounds = rounds
                host.now += ROUND_MINUTES.minutes
            }
            host.now = start
        }
    }

    /** What the next round of fetching of [this] device reads, by the fetch's own planning. */
    private fun SyncDevice.fetchPlan(batch: Boolean): NativeFetchPlan = locked { database ->
        database.transactionWithResult<NativeFetchPlan> {
            val inputs = checkNotNull(readFetchInputs(database, accountId, primitives))
            val unit = if (batch) 32 else 1
            inputs.plan(now.toEpochMilliseconds(), NATIVE_FETCH_SILENT_SPAN_MS, NATIVE_FETCH_SILENT_MOST, unit)
        }
    }

    /** The rotation of the silent givers of [this] device's account stands where it does, caught up to now. */
    private fun SyncDevice.catchUpFetchCursor() = locked { database ->
        val row = database.nativeAccountStateQueries.getByAccountId(accountId).executeAsOne()
        database.nativeAccountStateQueries.updateFetchCursor(
            cursor = row.fetchCursor,
            cursorAt = now.toEpochMilliseconds(),
            accountId = accountId,
        )
    }

    /** The rotation of the silent givers of [this] device's account starts over, as it does on a new device. */
    private fun SyncDevice.resetFetchCursor() = locked { database ->
        database.nativeAccountStateQueries.updateFetchCursor(cursor = null, cursorAt = null, accountId = accountId)
    }

    private fun notes(
        fixture: NativeHistoryFixture,
        rows: List<List<String>>,
    ) {
        val byName = rows.associateBy { it[0] }
        fun cell(
            prefix: String,
            column: Int,
        ) = byName.entries.firstOrNull { it.key.startsWith(prefix) }?.value?.get(column) ?: "—"
        summary += listOf(
            "${fixture.heldBytes.bytes()} (${fixture.heldCount.grouped()})",
            cell("(a) load: `statements()`", 1),
            cell("(a) load: `statements()`", 4),
            cell("(g) one hand-over plan", 4),
            cell("(b) arrival", 1),
            cell("(b) arrival", 5),
            byName.entries.firstOrNull { it.key.startsWith("(b) arrival") && it.key.endsWith(" on") }
                ?.value?.get(3) ?: "—",
            cell("(c) rebuild alone, guest", 1),
            cell("(d) first session", 1),
            cell("(d) first session", 6).substringBefore(" in "),
            cell("(f) one host `grant` with 1 peer", 5),
            rows.lastOrNull { it[0].startsWith("(f)") && "People open" !in it[0] }
                ?.let { "${it[5]} (${it[0].substringAfter("with ").substringBefore(",")})" } ?: "—",
            cell("(e) flow 1 in memory: shower", 3),
            cell("(e) flow 1 in memory: reader", 3),
        )
        report.appendLine()
        dominance()
        measured += fixture.heldBytes to samples.toList()
        samples.clear()
    }

    /**
     * Each operation measured at the two largest sizes, extrapolated to [to] bytes held by the
     * power law through them, `v = v₂ · (to / s₂)^e` with `e = ln(v₂ / v₁) / ln(s₂ / s₁)`: a guess
     * for a size the benchmark did not measure, which assumes no new cost starts between.
     */
    private fun extrapolate(to: Long) {
        val (s1, first) = measured.getOrNull(measured.size - 2) ?: return
        val (s2, second) = measured.last()
        if (s2 >= to || s2 <= s1) return
        fun fit(
            v1: Double?,
            v2: Double?,
            format: (Double) -> String,
        ): String {
            val positive = listOfNotNull(v1, v2).filter { it > 0.0 }
            if (positive.size < 2) return "—"
            val (a, b) = positive
            val e = ln(b / a) / ln(s2.toDouble() / s1)
            return "${format(b * (to.toDouble() / s2).pow(e))} (e ${"%.2f".format(Locale.ROOT, e)})"
        }
        val rows = second.mapNotNull { b ->
            val a = first.firstOrNull { it.what == b.what } ?: return@mapNotNull null
            listOf(
                b.what,
                fit(a.time.inWholeMilliseconds.toDouble(), b.time.inWholeMilliseconds.toDouble()) {
                    it.toLong().milliseconds.pretty()
                },
                fit(a.allocated.toDouble(), b.allocated.toDouble()) { it.toLong().bytes() },
                fit(a.peakLive?.toDouble(), b.peakLive?.toDouble()) { it.toLong().bytes() },
                fit(a.retained?.toDouble(), b.retained?.toDouble()) { it.toLong().bytes() },
                fit(a.loads.toDouble(), b.loads.toDouble()) { "%.0f".format(Locale.ROOT, it) },
            )
        }
        report.appendLine("\n## Extrapolated to ${to.bytes()}\n")
        report.appendLine(
            "Not measured: the module's writers sign a history in time that grows faster than its square " +
                "(each statement reads the whole state, and the keys' state grows with keys × revokes), so a " +
                "history of ${to.bytes()} takes hours to make. Each value is fitted through ${s1.bytes()} and " +
                "${s2.bytes()} held as `v₂ · (${to.bytes()} / ${s2.bytes()})^e`; `e` is the exponent the two " +
                "sizes show (1 grows with the history, 2 with its square).",
        )
        report.appendLine()
        report.append(table(listOf("Operation", "Time", "Allocated", "Peak live", "Retained", "Loads"), rows))
    }

    /**
     * What the full loads explain of each operation that loads: its loads, on every device that
     * takes part, times what one load cost alone, against its time and its allocations.
     */
    private fun dominance() {
        val load = samples.firstOrNull { it.what.startsWith("(a) load: `statements()`") } ?: return
        report.appendLine(
            "**What dominates.** One full load of the statements costs ${load.time.pretty()} and allocates " +
                "${load.allocated.bytes()} (a). Of each operation that loads, the share its loads (on every " +
                "device that takes part) would explain at that cost each. It is a bound: a later load of the " +
                "same store reuses the statements it decoded, and devices load at once, so it passes 100%:",
        )
        report.appendLine()
        samples.filter { it.loads > 0 && !it.what.startsWith("(a)") && !it.what.startsWith("(g)") }.forEach {
            val time = it.time.inWholeMicroseconds.coerceAtLeast(1)
            val timeShare = it.loads * load.time.inWholeMicroseconds * PERCENT / time
            val allocShare = it.loads * load.allocated * PERCENT / it.allocated.coerceAtLeast(1)
            report.appendLine(
                "- ${it.what}: ${it.loads} loads, about ${"%.0f".format(Locale.ROOT, timeShare)}% of its time and " +
                    "${"%.0f".format(Locale.ROOT, allocShare)}% of its allocations.",
            )
        }
    }

    // ---------------------------------------------------------------- sessions

    /** Counts what crosses one end of a stream: frames, bundles and the statements in them; keeps none of it. */
    private class StreamCounts {
        val bytes = AtomicLong()
        val bundles = AtomicLong()
        val statements = AtomicLong()
        val statementBytes = AtomicLong()
    }

    /** A stream that counts into [counts] what its device writes, read as the session's messages. */
    private class CountingStream(
        private val inner: ByteStream,
        private val counts: StreamCounts,
    ) : ByteStream by inner {
        private val joiner = FrameJoiner()

        override suspend fun write(bytes: ByteArray) {
            counts.bytes.addAndGet(bytes.size.toLong())
            val joined = joiner.accept(bytes.copyOf())
            if (joined is Joined.Message) {
                joined.messages.forEach { message ->
                    val bundle = (
                        (SessionMessages.read(message, testNaming) as? SessionRead.Ok)?.message
                            as? SessionMessage.BundlePart
                        )?.bundle ?: return@forEach
                    counts.bundles.incrementAndGet()
                    counts.statements.addAndGet(bundle.statements.size.toLong())
                    counts.statementBytes.addAndGet(bundle.statements.sumOf { it.size.toLong() })
                }
            }
            inner.write(bytes)
        }
    }

    /** A session between [a] and [b], what [a] writes counted into [counts]. */
    private fun CoroutineScope.countedLink(
        a: SyncDevice,
        b: SyncDevice,
        counter: AtomicLong,
        counts: StreamCounts,
    ): RunningLink {
        val link = MemoryLink(counter = counter)
        val running = RunningLink(a, b, link)
        val aEnd = CountingStream(link.a, counts)
        running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, aEnd) }
        running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
        return running
    }

    /**
     * Waits until [done] and every session of [links] is settled on both sides, and no frame moved,
     * for a few looks in a row; `false` where they are not within [SETTLE_DEADLINE], or a session
     * ended meanwhile: one that failed never settles.
     */
    private suspend fun awaitSettled(
        links: List<RunningLink>,
        counter: AtomicLong,
        done: () -> Boolean,
    ): Boolean = withTimeoutOrNull(SETTLE_DEADLINE) {
        var quiet = 0
        var last = -1L
        while (quiet < QUIET_LOOKS) {
            if (links.any { running -> running.jobs.any { it.isCompleted } }) return@withTimeoutOrNull null
            delay(LOOK_MILLIS)
            val now = counter.get()
            val settled = links.all { running ->
                running.a.sessions.isSettled(running.a.accountId, running.b.device) &&
                    running.b.sessions.isSettled(running.b.accountId, running.a.device)
            }
            quiet = if (settled && now == last && done()) quiet + 1 else 0
            last = now
        }
    } != null

    private fun SyncDevice.holds(statement: Id): Boolean = locked { store().statementBytes(statement) != null }

    /** Where the sessions of a measurement run: the threads of the app's default dispatcher. */
    private fun sessionScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun role(
        device: SyncDevice,
        host: SyncDevice,
    ) = if (device === host) "host" else "guest"

    private companion object {
        const val PROPERTY = "keyguard.native-history.benchmark"
        const val CACHE = "keyguard.native-history.cache"
        const val REPORT = "keyguard.native-history.report"
        const val SIZES = "keyguard.native-history.sizes"
        const val PEERS = "keyguard.native-history.peers"
        const val INSTALL_MIB = "keyguard.native-history.install-mib"

        /** The round trips of (e) over the relay, in milliseconds, such as `100,300`; one row each. */
        const val RELAY_RTTS = "keyguard.native-history.relay-rtts"

        /** Set to [ONLY_MAILBOX], the mailbox's rows (h) to (j) alone run; to [ONLY_PAIRING], the pairing's (e). */
        const val ONLY = "keyguard.native-history.only"
        const val ONLY_MAILBOX = "mailbox"
        const val ONLY_PAIRING = "pairing"

        /** Set as [ONLY]: what one warmed snapshot entry retains, and what a loss holds at once, alone. */
        const val ONLY_SNAPSHOTS = "snapshots"

        /** Set as [ONLY]: the codec in memory, (k), alone. */
        const val ONLY_CODEC = "codec"

        /** The rows of the bundle of (k). */
        const val BUNDLE_ROWS = 2_048

        /** How many times each loss row takes its statements, each rolled back: the heap is sampled across all. */
        const val LOSS_REPEATS = 3

        /** The revokes of the row with several losses in one arrival. */
        const val LOSSES = 4

        /** The most minutes the leave of (h) runs. */
        const val LEAVE_MINUTES = "keyguard.native-history.leave-minutes"
        const val DEFAULT_LEAVE_MINUTES = 30L
        const val SETTINGS_ROW = "(h) host takes a `settings` of its own, relay storage on"
        const val LEAVE_ROW = "(h) one forced leave after it, until nothing is due"
        const val PACED_LEAVE_ROW = "(h) the same leave, its rows written again, paced by the relay's budget"
        const val ROTATION_ROW = "(i) rounds a quarter of an hour apart, a relay with batch lists, until the window " +
            "listed every silent giver twice"
        const val ROUND_MINUTES = 15
        const val ROUND_HOURS = ROUND_MINUTES / 60.0
        const val ROTATION_MOST_ROUNDS = 1_000
        const val MILLIS_PER_MINUTE = 60_000L
        const val MILLIS_PER_SECOND = 1_000L
        const val DIGEST_BYTES = 32
        const val RELAY_UNITS = 120

        /**
         * The sizes measured by default, in MiB. 256 MiB is extrapolated: its history takes hours
         * to sign; ask for it with [SIZES] to make it once, kept on disk after.
         */
        const val DEFAULT_SIZES = "16,64,128"
        const val EXTRAPOLATE_MIB = 256L
        const val MIB = 1_048_576L
        const val HALF_MIB = MIB / 2
        const val SMALL_MIB = 16
        const val LARGE_MIB = 128
        const val PAIRING_LIMIT = 16 * MIB
        const val DEFAULT_PEERS = 16
        const val LARGE_PEERS = 4
        const val DEFAULT_INSTALL_MIB = 128
        const val PLANS = 4
        const val QUIET_LOOKS = 5
        const val LOOK_MILLIS = 50L
        val SETTLE_DEADLINE = 30.minutes

        val HEADER = listOf("Operation", "Time", "Allocated", "Peak live", "Retained (× held)", "Loads", "Notes")

        val SUMMARY_HEADER = listOf(
            "Held",
            "(a) load",
            "(a) store retained",
            "(g) plan retained",
            "(b) arrival",
            "(b) loads",
            "(b) peak, relay storage on",
            "(c) rebuild",
            "(d) session",
            "(d) sent",
            "(f) host loads, 1 peer",
            "(f) host loads, N peers",
            "(e) shower peak",
            "(e) reader peak",
        )

        val LEGEND = """
            Each operation runs on its own, after full collections; the ones that may run twice run once before,
            unmeasured, so that their code is compiled. **Allocated** is what every thread allocated meanwhile
            (`ThreadMXBean.getTotalThreadAllocatedBytes`). **Peak live** is the most heap in use after a full
            collection that a thread of the benchmark ran every ${NativeHistoryMeter.SAMPLE_INTERVAL} or so while it
            ran, above the heap before (— where it ended before the first): the live data at its peak, as sampled.
            **Time** is without those collections' pauses. **Retained** is the heap after full collections once it
            returned, its result still held. The ratios are to the bytes of statements held. **Loads** are the
            full loads of the statements on the device named (`NativeAccountStore.loadStatements`, counted at
            the driver). Each device has its own statement snapshots (`NativeStatementSnapshots`), as a vault
            does: **holder** in the notes counts, over the devices that take part, the snapshots taken (hits),
            the loads in their place (misses), those published after a commit, those declined, and those dropped;
            **point reads** are the reads of one statement's row by its id there: of its object
            (`getByStatementId`), on a hit or where a store reads again a row it wrote
            (`NativeAccountStore.carried`), or of its bytes to hand on (`getBytes`). **Bulk reads**
            fetch the bytes of many statements at once.

            Relay storage is off on every device but where a row says it is on. With it on, the app's default,
            each statement or entry a device takes is written for the mailbox of each active device the module
            says to leave it for, and a removal for each device that is not active that may be handed it
            (`NativeAccountStore.toLeave`). For (h), the benchmark also seeds a settings row for each
            inactive device. A settings row alone does not trigger a letter to a removed device.

            The mailbox's rows, (h) and (i), run on the host after the rest, its mailbox emptied first, against
            the tests' relay with every request counted. The `settings` of (h) names version 1, which changes
            nothing: this build signs none, and a higher one would put it below the minimum. A request unit is
            the relay's: one a request, a batch list one for each 32 slots; the relay allows 120 a minute and
            1,024 stored items to each address.

            The paced leave waits for the app's budget of a relay: $RELAY_QUEUE_BUDGET_UNITS units in any minute, of
            which work for devices that are not active leaves 20 to active work; its clock moves on to the end of
            each wait at once, so its minutes are simulated. With storage on, (i) reads all active givers
            first. Inactive givers rotate by id once a day. The unpaced relay can read up to 512 when
            more than the usual 128 are due.
        """.trimIndent()
    }
}

// ---------------------------------------------------------------- formatting

internal fun Long.bytes(): String = when {
    this < 0 -> "-" + (-this).bytes()
    this >= GIB -> "%.2f GiB".format(Locale.ROOT, this / GIB.toDouble())
    this >= MIB_BYTES -> "%.1f MiB".format(Locale.ROOT, this / MIB_BYTES.toDouble())
    this >= KIB -> "%.0f KiB".format(Locale.ROOT, this / KIB.toDouble())
    else -> "$this B"
}

internal fun Duration.pretty(): String = when {
    inWholeSeconds >= SECONDS_IN_MINUTE -> "%.1f min".format(Locale.ROOT, inWholeMilliseconds / MILLIS_IN_MINUTE)
    inWholeMilliseconds >= MILLIS_IN_SECOND -> "%.2f s".format(Locale.ROOT, inWholeMilliseconds / MILLIS_IN_SECOND)
    else -> "$inWholeMilliseconds ms"
}

private fun Double.seconds(): String = if (this >= SECONDS_IN_MINUTE) {
    "%.1f min".format(Locale.ROOT, this / SECONDS_IN_MINUTE)
} else {
    "%.1f s".format(Locale.ROOT, this)
}

private fun Number.grouped(): String = "%,d".format(Locale.ROOT, toLong())

private fun ratio(
    value: Long,
    of: Long,
): String = "%.2f×".format(Locale.ROOT, value.toDouble() / of)

private fun percent(
    value: Long,
    of: Long,
): String = "%.1f%%".format(Locale.ROOT, value * PERCENT / of)

private fun table(
    header: List<String>,
    rows: List<List<String>>,
): String = buildString {
    appendLine(header.joinToString(" | ", "| ", " |"))
    appendLine(header.joinToString(" | ", "| ", " |") { "---" })
    rows.forEach { row -> appendLine(row.joinToString(" | ", "| ", " |") { it.replace("|", "\\|") }) }
}

private const val KIB = 1_024L
private const val MIB_BYTES = 1_048_576L
private const val GIB = 1_073_741_824L
private const val SECONDS_IN_MINUTE = 60
private const val MILLIS_IN_SECOND = 1_000.0
private const val MILLIS_IN_MINUTE = 60_000.0
private const val PERCENT = 100.0

private fun leaveReceivers(
    database: Database,
    store: NativeAccountStore,
    now: Long,
): MailboxReceivers? {
    val active = leaveActiveReceivers(database, store, now) ?: return null
    return MailboxReceivers(active, store.giverState().notActive)
}

/**
 * TEST ONLY: what the statement snapshots of some devices counted, and the point reads of their
 * drivers, at one time: [since] gives the difference, for a row's notes.
 */
private class HolderUse(
    private val counts: List<NativeSnapshotCounts>,
    private val lookups: Long,
    private val objectReads: Long,
    private val bulkReads: Long,
    private val byteReads: List<Long>,
    private val bytesRead: List<Long>,
    private val sizeReads: List<Long>,
) {
    fun since(devices: List<SyncDevice>): String {
        val now = of(devices)
        val d = now.counts.zip(counts) { a, b ->
            listOf(a.hits - b.hits, a.misses - b.misses, a.published - b.published, a.declined - b.declined)
                .plus(a.dropped - b.dropped)
        }.reduceOrNull { a, b -> a.zip(b, Long::plus) } ?: return ""
        return "holder ${d[0]} hits, ${d[1]} misses, ${d[2]} published, ${d[3]} declined, ${d[4]} dropped; " +
            "${now.lookups - lookups} point reads (${now.objectReads - objectReads} of objects), " +
            "${now.bulkReads - bulkReads} bulk reads; reads of bytes to hand on " +
            devices.indices.joinToString { index ->
                "${devices[index].name} ${now.byteReads[index] - byteReads[index]} " +
                    "(${(now.bytesRead[index] - bytesRead[index]).bytes()})"
            } + "; reads of a size alone " +
            devices.indices.joinToString { index ->
                "${devices[index].name} ${now.sizeReads[index] - sizeReads[index]}"
            }
    }

    companion object {
        fun of(devices: List<SyncDevice>) = HolderUse(
            counts = devices.map { it.snapshots.counts() },
            lookups = devices.sumOf { it.statementLookups },
            objectReads = devices.sumOf { it.statementObjectReads },
            bulkReads = devices.sumOf { it.statementBulkReads },
            byteReads = devices.map { it.statementByteReads },
            bytesRead = devices.map { it.statementBytesRead },
            sizeReads = devices.map { it.statementSizeReads },
        )
    }
}

/** TEST ONLY: a session of [device] reads its statements at the state as it is, and publishes them. */
private fun warmSnapshot(device: SyncDevice) {
    device.locked { database ->
        database.transaction { device.sessions.handing.storeOf(database, device.accountId, this)?.statements() }
    }
}

/**
 * TEST ONLY: the People screen of [host] open in this scope, as the app shows it: `people()` and
 * `thisDevice()` collected, each its own flow, read under the lock as the statements change.
 * Returns once each has shown the state as it is.
 */
private fun CoroutineScope.openPeople(host: SyncDevice) {
    val people = NativeAccountPeople(host.manager, testNativeCrypto, host.snapshots)
    val shown = CompletableDeferred<Unit>()
    val device = CompletableDeferred<Unit>()
    launch { people.people(host.accountId).collect { shown.complete(Unit) } }
    launch { people.thisDevice(host.accountId).collect { device.complete(Unit) } }
    runBlocking { listOf(shown, device).awaitAll() }
}
