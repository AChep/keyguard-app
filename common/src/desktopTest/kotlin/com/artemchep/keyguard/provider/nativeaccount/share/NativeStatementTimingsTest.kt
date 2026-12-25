@file:Suppress("TooManyFunctions") // The account made, each kind of statement timed, and the table printed.

package com.artemchep.keyguard.provider.nativeaccount.share

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.queryRows
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaver
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivalAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.lockedTakingRemovals
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.io.File
import java.util.Locale
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * A figure, not a pass or fail: how long the vault's lock is held where a statement of a kind
 * that may end in a full rebuild of the rows (`create`, `grant`, `personAdd`, `rename`, `rekey`,
 * `settings`) is signed by the host's device and taken by a guest's device, in a collection of
 * 2,000 items and 40,000 entries the guest edits, on database files encrypted as the desktop
 * app's vault is; and whether a full rebuild ran in that hold (`CountingDriver.fullRebuildReads`
 * or `rebuildCostProbes` grew: the first sees a rebuild in memory, the second the adaptive one,
 * also where it runs in batches) and how many history reads were made
 * (`CountingDriver.rebuildItemReads`). A full rebuild of each side is timed for scale, and so is
 * the check of signatures not checked yet that every arrival of a statement runs.
 *
 * Each hold is timed at the lock itself ([HoldRecorder]); of an action, the holds that stored a
 * statement are its figure: the checks of the tests' helpers, which store none, are not. The
 * guest takes exactly the statements the host's signing added, in one arrival, as a session's
 * bundle hands them; after each, untimed, the two devices hand each other what they lack.
 *
 * It prints a table, and writes it to the file [REPORT] names; it asserts nothing of a rebuild,
 * and fails only where a statement was not signed or not taken, or the devices are not in sync.
 * It runs only by the task `nativeStatementTimings` of `:common`, which sets [PROPERTY].
 */
class NativeStatementTimingsTest {
    @Test
    fun `time under the lock of each kind of statement, signed and taken`() {
        if (System.getProperty(PROPERTY) == null) {
            println("Skipped: run the task nativeStatementTimings.")
            return
        }
        val items = System.getProperty(ITEMS_PROPERTY)?.toInt() ?: ITEMS
        val entries = System.getProperty(ENTRIES_PROPERTY)?.toLong() ?: ENTRIES
        val repeat = System.getProperty(REPEAT_PROPERTY)?.toInt() ?: REPEAT
        val started = TimeSource.Monotonic.markNow()
        val hostProbe = DriverProbe(tempFile("host"))
        val host = MeasuredDevice(firstDevice("Host", hostProbe.driver, type = AccountType.Shareable), hostProbe)
        host.device.checkArrivals = false
        val family = host.device.hostCreate("Family")
        makeEntries(host.device, family, items, entries)
        val guest = joinGuest(host, family)
        println(
            "Made the account and the guest's device in ${started.elapsedNow()}: the host holds " +
                "${count(host.device)} entries, the guest ${count(guest.device)}.",
        )
        assertEquals(count(host.device), count(guest.device), "The guest's device is not in sync with the host's.")
        listOf(host, guest).forEach { side ->
            assertEquals(items.toLong(), ciphers(side.device), "${side.device} shows another number of items.")
        }

        val rows = StatementBench(host, guest, family, repeat).run()
        val text = table("Items $items, entries $entries, repeat $repeat.", rows)
        println(text)
        System.getProperty(REPORT)?.let { path -> File(path).apply { parentFile?.mkdirs() }.writeText(text) }
        listOf(host, guest).forEach { it.device.checkAgainstRebuild() }
    }

    /**
     * [items] note items in [family], saved twenty at a time, then saves of one part of twenty
     * items each until the host holds [entries] entries, as `NativeShareTimingsTest` makes them.
     */
    private fun makeEntries(
        host: SyncDevice,
        family: Id,
        items: Int,
        entries: Long,
    ) {
        val saver = NativeSaver(host.primitives)
        val made = mutableListOf<String>()
        while (made.size < items) {
            val rows = List(minOf(BATCH, items - made.size)) { noteRow("Item ${made.size + it}", notes = "Text") }
            save(saver, host, NativeSave(rows.map { NativeChange.NewItem(it, family.toString()) }))
            made += rows.map { it.cipherId }
        }
        var round = 0
        while (count(host) < entries) {
            val batch = made.drop((round * BATCH) % made.size).take(BATCH)
            val change = { cipherId: String ->
                NativeChange.Parts(cipherId, listOf(NativePartChange.Set("/notes", text("Text $round"))))
            }
            save(saver, host, NativeSave(batch.map(change)))
            round++
        }
    }

    /**
     * Ann, a guest invited by [host] who may edit [family], on an encrypted database of her own,
     * handed every entry by a session over a stream in memory, as `NativeShareTimingsTest` hands
     * them, then by hand whatever the session left.
     */
    private fun joinGuest(
        host: MeasuredDevice,
        family: Id,
    ): MeasuredDevice {
        val probe = DriverProbe(tempFile("guest"))
        val guest = MeasuredDevice(inviteGuest(host.device, "Ann", probe.driver), probe)
        guest.device.checkArrivals = false
        host.device.hostGrant(family, guest.device.person, GrantLevel.Edit)
        val settled = runBlocking {
            val running = link(host.device, guest.device, AtomicLong())
            val settled = withTimeoutOrNull(SYNC_DEADLINE) {
                while (!(
                        host.device.sessions.isSettled(host.device.accountId, guest.device.device) &&
                            guest.device.sessions.isSettled(guest.device.accountId, host.device.device)
                        )
                ) {
                    delay(POLL_MILLIS)
                }
            }
            running.jobs.forEach { it.cancelAndJoin() }
            settled != null
        }
        check(settled) { "The first hand-over to the guest's device did not settle within $SYNC_DEADLINE." }
        resync(host.device, guest.device)
        return guest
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

    private fun tempFile(name: String) = File.createTempFile("native-statement-timings-$name", ".sqlite").apply {
        deleteOnExit()
    }

    private companion object {
        const val PROPERTY = "keyguard.native-account.timings"
        const val ITEMS_PROPERTY = "keyguard.native-statement.items"
        const val ENTRIES_PROPERTY = "keyguard.native-statement.entries"
        const val REPEAT_PROPERTY = "keyguard.native-statement.repeat"
        const val REPORT = "keyguard.native-statement.report"
        const val ITEMS = 2_000
        const val ENTRIES = 40_000L
        const val REPEAT = 3
        const val BATCH = 20
        const val POLL_MILLIS = 50L
        val SYNC_DEADLINE = 25.minutes
    }
}

// ---------------------------------------------------------------------------- the rows timed

private const val HOST_SIGNS = "host signs"
private const val GUEST_TAKES = "guest takes"

/**
 * The rows of the table, each kind timed [repeat] times on [host] and [guest]: Ann, who may
 * edit [family]. Bob, a person each `personAdd` adds, is granted [family] by the next rows.
 */
private class StatementBench(
    private val host: MeasuredDevice,
    private val guest: MeasuredDevice,
    private val family: Id,
    private val repeat: Int,
) {
    private val shared = mutableListOf<Id>()
    private val bobs = mutableListOf<SyncDevice>()

    private val accountId get() = host.device.accountId

    fun run(): List<TimingRow> = buildList {
        addAll(
            kind("create") { index ->
                host.device.sign { db, seed, now, after ->
                    createCollection(db, accountId, "Extra $index", seed, now, after)
                }
            },
        )
        val toGuest = kind(
            "grant, to the guest",
            prepare = { index ->
                shared += host.device.hostCreate("Shared $index")
                resync(host.device, guest.device)
            },
        ) { index -> host.device.grantNow(shared[index], guest.device.person, GrantLevel.Edit) }
        addAll(toGuest)
        addAll(kind("personAdd") { index -> bobs += inviteGuest(host.device, "Bob $index") })
        addAll(kind("grant, to another") { index -> host.device.grantNow(family, bobs[index].person, GrantLevel.View) })
        addAll(
            kind("rename") { index ->
                host.device.sign { db, seed, now, after ->
                    rename(db, accountId, guest.device.person, "Ann $index", seed, now, after)
                }
            },
        )
        addAll(rekey())
        // Last: a raised minimum is not lowered again.
        addAll(settings())
        addAll(listOf(host, guest).map { reference(it) })
        addAll(listOf(host, guest).map { signatureReference(it) })
    }

    /**
     * The `rekey` statements the host's device is asked for, where it is asked for any. Only a
     * removal closes a key or leaves a person's keybox to a `rekey` (`write.planRekey`), and
     * this benchmark signs none: a `rekey` is not made up.
     */
    private fun rekey(): List<TimingRow> {
        val needed = host.device.locked { NativeHostSigner(testNativeCrypto).isRekeyNeeded(it, accountId) }
        if (!needed) {
            return notMeasured(
                "rekey",
                "no rekey is needed: only a removal closes a key or leaves a keybox to a rekey " +
                    "(write.planRekey), and this benchmark signs no removal.",
            )
        }
        return kind("rekey", times = 1) {
            host.device.sign { db, seed, now, after -> rekey(db, accountId, seed, now, after) }
        }
    }

    /** A `settings` that raises the minimum by one, where this build writes the format it raises to. */
    private fun settings(): List<TimingRow> {
        val minimum = host.device.locked { host.device.store().minimumVersion() }
        val target = minimum + 1uL
        if (!AccountFormats.Current.canRaise(minimum, target)) {
            return notMeasured(
                "settings",
                "this build writes format $IMPLEMENTED_VERSION at most, so the minimum $minimum is not " +
                    "raised to $target (AccountFormats.canRaise).",
            )
        }
        val preview = host.device.locked { db ->
            db.transactionWithResult { NativeHostSigner(testNativeCrypto).previewUpgrade(db, accountId, target) }
        }
        checkNotNull(preview) { "The host's device offers no upgrade to $target." }
        return kind("settings", times = 1) {
            host.device.sign(previousMinimum = preview.current) { db, seed, now, after ->
                raiseMinimum(db, accountId, preview, seed, now, after)
            }
        }
    }

    /** A full rebuild of [side]'s rows under its lock, as `NativeAccountTimingsTest` times one. */
    private fun reference(side: MeasuredDevice): TimingRow {
        val samples = List(repeat) {
            side.holds {
                side.device.locked { db ->
                    db.transaction {
                        val rows = NativeAccountRows(db, side.device.store(), side.device.primitives)
                        rows.rebuildAdaptive(side.device.now)
                    }
                }
            }.sample { true }
        }
        return TimingRow("full rebuild, reference", if (side == host) "host" else "guest", samples)
    }

    /**
     * One check of the signatures not checked yet under [side]'s lock, as every arrival that
     * stores a statement makes it (`NativeArrivals`): nothing is unchecked here, so it changes nothing.
     */
    private fun signatureReference(side: MeasuredDevice): TimingRow {
        val samples = List(repeat) {
            side.holds {
                side.device.locked { db -> db.transaction { side.device.store().checkUncheckedSignatures() } }
            }.sample { true }
        }
        return TimingRow("signature re-check, reference", if (side == host) "host" else "guest", samples)
    }

    /**
     * [times] rounds of [sign], each made ready by [prepare], untimed: the host's device signs,
     * the guest's takes what it added, and the two hand each other what they lack.
     */
    private fun kind(
        name: String,
        times: Int = repeat,
        prepare: (Int) -> Unit = {},
        sign: (Int) -> Unit,
    ): List<TimingRow> {
        val rounds = List(times) { index ->
            prepare(index)
            timedRound { sign(index) }
        }
        return listOf(
            TimingRow(name, HOST_SIGNS, rounds.map { it.first }),
            TimingRow(name, GUEST_TAKES, rounds.map { it.second }),
        )
    }

    private fun timedRound(sign: () -> Unit): Pair<HoldSample, HoldSample> {
        val before = statementIds(host.device).toSet()
        val signed = host.holds(sign).sample { it.stored > 0 }
        val added = statementIds(host.device).filter { it !in before }
        check(added.isNotEmpty()) { "The host's device signed nothing." }
        val taken = guest.holds { take(guest.device, host.device, added) }.sample { it.stored > 0 }
        resync(host.device, guest.device)
        return signed to taken
    }

    private fun notMeasured(
        name: String,
        why: String,
    ) = listOf(TimingRow(name, HOST_SIGNS, emptyList(), why), TimingRow(name, GUEST_TAKES, emptyList(), why))
}

/**
 * [this] host's device signs [block] with the person's seed, as the app's command does after
 * the app password (`NativeHostStatements.signWithSeed`); the sessions are told. Its rows are not
 * checked against a rebuild here.
 */
private fun SyncDevice.sign(
    previousMinimum: ULong? = null,
    block: NativeHostSigner.(Database, ByteArray, Instant, (NativeAccountStore) -> Unit) -> NativeHostAnswer,
) {
    val keys = personKeys()
    val answer = try {
        runBlocking {
            host().signWithSeed(accountId, previousMinimum) { database, now, after ->
                block(database, keys.signingSeed, now, after)
            }
        }
    } finally {
        keys.signingSeed.fill(0)
        keys.sealingSecret.fill(0)
    }
    val signed = assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer")
    check(signed.statements.isNotEmpty()) { "$this signed nothing." }
}

private fun SyncDevice.grantNow(
    collection: Id,
    to: Id,
    level: GrantLevel,
) = sign { db, seed, now, after -> grant(db, accountId, collection, to, level, seed, now, after) }

/**
 * [to] takes the statements [ids] of [from] in one arrival, as a session's bundle hands them
 * (`NativeVaultFixture.receive`), and holds each after.
 */
private fun take(
    to: SyncDevice,
    from: SyncDevice,
    ids: List<Id>,
) {
    val statements = ids.map { id -> PublicBytes(checkNotNull(from.locked { from.store().statementBytes(id) })) }
    val arrivals = NativeArrivals(to.primitives)
    val read = arrivals.read(Bundle(statements = statements))
    if (to.now < from.now) to.now = from.now
    val answer = to.lockedTakingRemovals { db, removals ->
        arrivals.takeIn(db, to.accountId, from.device, read, emptySet(), to.now, removals)
    }
    assertIs<NativeArrivalAnswer.Taken>(answer, "$to: $answer")
    ids.forEach { id -> checkNotNull(to.locked { to.store().statementBytes(id) }) { "$to did not take $id." } }
}

/** [host] and [guest] hand each other what the other lacks, untimed. */
private fun resync(
    host: SyncDevice,
    guest: SyncDevice,
) {
    handOver(host, guest)
    handOver(guest, host)
}

/** The statements [device] holds, in the order it stored them. */
private fun statementIds(device: SyncDevice): List<Id> =
    device.rows("SELECT hex(statementId) FROM nativeStatement WHERE accountId = ? ORDER BY rowid", 1)
        .map(Id::parseHex)

private fun count(device: SyncDevice): Long =
    queryRows(device.driver, device.accountId, "SELECT COUNT(*) FROM nativeEntry WHERE accountId = ?", 1)
        .single()
        .toLong()

private fun ciphers(device: SyncDevice): Long =
    queryRows(device.driver, device.accountId, "SELECT COUNT(*) FROM cipher WHERE accountId = ?", 1)
        .single()
        .toLong()

// ---------------------------------------------------------------------------- what is counted

/** What a device's driver counted: reads only a full rebuild makes, history reads, statements stored. */
private data class ProbeReads(
    val full: Int,
    val item: Int,
    val stored: Int,
) {
    operator fun minus(other: ProbeReads) = ProbeReads(full - other.full, item - other.item, stored - other.stored)
}

/** One hold of a device's lock: how long, and what its driver counted in it. */
private class LockHold(
    val duration: Duration,
    val reads: ProbeReads,
) {
    val stored: Int get() = reads.stored
}

/** The figure of one action: its longest hold of those picked, and what they counted together. */
private class HoldSample(
    val hold: Duration,
    val fullReads: Int,
    val itemReads: Int,
)

/** The [HoldSample] of the holds [pick] picks; it fails where none is picked: the step did not happen. */
private fun List<LockHold>.sample(pick: (LockHold) -> Boolean): HoldSample {
    val picked = filter(pick)
    check(picked.isNotEmpty()) { "No hold of the lock did the step: $size holds, none stored a statement." }
    return HoldSample(
        hold = picked.maxOf { it.duration },
        fullReads = picked.sumOf { it.reads.full },
        itemReads = picked.sumOf { it.reads.item },
    )
}

/** A database file encrypted as the desktop app's vault is, its reads counted ([CountingDriver]). */
private class DriverProbe(file: File) {
    private val writes = StatementWrites(encryptedDriver(file))
    val driver = CountingDriver(writes)

    // A batched rebuild makes no whole-table read: the adaptive rebuild's cost probe shows it.
    fun reads() = ProbeReads(
        full = driver.fullRebuildReads + driver.rebuildCostProbes,
        item = driver.rebuildItemReads,
        stored = writes.count,
    )
}

/** A device of the benchmark: each hold of its lock is recorded with what its [probe] counted. */
private class MeasuredDevice(
    val device: SyncDevice,
    probe: DriverProbe,
) {
    private val recorder = HoldRecorder(probe)

    init {
        device.manager.mutationContext = Dispatchers.IO + recorder
    }

    /** The holds of the lock while [action] ran, each recorded: the last may be after the caller resumed. */
    fun holds(action: () -> Unit): List<LockHold> {
        recorder.awaitIdle()
        recorder.holds.clear()
        action()
        recorder.awaitIdle()
        return recorder.holds.toList()
    }
}

/**
 * Times each hold of a device's lock: in the context its manager runs every change in, it is
 * told where the change starts to run and where it stops; a change under the lock that does
 * not suspend is one hold. Where a change stops is told on its own thread, which may be after
 * the caller of the change resumed: [awaitIdle] waits for it.
 */
private class HoldRecorder(private val probe: DriverProbe) : ThreadContextElement<HoldRecorder.Start> {
    class Start(
        val mark: TimeSource.Monotonic.ValueTimeMark,
        val reads: ProbeReads,
    )

    val holds = ConcurrentLinkedQueue<LockHold>()

    /** The changes that started to run and did not stop yet. */
    private val running = AtomicInteger()

    override val key: CoroutineContext.Key<*> get() = Key

    override fun updateThreadContext(context: CoroutineContext): Start {
        running.incrementAndGet()
        return Start(TimeSource.Monotonic.markNow(), probe.reads())
    }

    override fun restoreThreadContext(
        context: CoroutineContext,
        oldState: Start,
    ) {
        holds += LockHold(oldState.mark.elapsedNow(), probe.reads() - oldState.reads)
        running.decrementAndGet()
    }

    /** Waits until every change that started to run has stopped and its hold is recorded. */
    fun awaitIdle() {
        val waited = TimeSource.Monotonic.markNow()
        while (running.get() > 0) {
            check(waited.elapsedNow() < IDLE_DEADLINE) { "A change under the lock did not stop." }
            Thread.yield()
        }
    }

    companion object Key : CoroutineContext.Key<HoldRecorder>
}

/** Counts the statements stored: each insert of a row of `nativeStatement`. */
private class StatementWrites(private val delegate: SqlDriver) : SqlDriver by delegate {
    @Volatile
    var count = 0
        private set

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        if (sql.trimStart().startsWith("INSERT INTO nativeStatement(")) count++
        return delegate.execute(identifier, sql, parameters, binders)
    }
}

/** A driver of [file] encrypted as the desktop app's vault is, as `NativeShareTimingsTest` makes it. */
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

private const val KEY_SIZE = 32

private val IDLE_DEADLINE = 10.seconds

// ---------------------------------------------------------------------------- the table

/** One row of the table: its [samples], or none and [note], why it is not measured. */
private class TimingRow(
    val kind: String,
    val side: String,
    val samples: List<HoldSample>,
    val note: String? = null,
)

private val HEADER = listOf("kind", "side", "median", "min", "max", "full rebuild", "item reads")

/** The table of [rows], aligned, after [title]; the reasons of the rows not measured below it. */
private fun table(
    title: String,
    rows: List<TimingRow>,
): String {
    val cells = listOf(HEADER) + rows.map(::cells)
    val widths = HEADER.indices.map { column -> cells.maxOf { it[column].length } }
    val lines = cells.map { row -> row.mapIndexed { i, cell -> cell.padEnd(widths[i]) }.joinToString(" | ").trimEnd() }
    val rule = widths.joinToString("-|-") { "-".repeat(it) }
    val notes = rows.mapNotNull { row -> row.note?.let { "${row.kind}: not measured, $it" } }.distinct()
    return (listOf(title, "", lines.first(), rule) + lines.drop(1) + listOf("") + notes).joinToString("\n")
}

private fun cells(row: TimingRow): List<String> {
    if (row.samples.isEmpty()) return listOf(row.kind, row.side, "not measured", "", "", "", "")
    val holds = row.samples.map { it.hold }.sorted()
    val full = row.samples.count { it.fullReads > 0 }
    val fullCell = when (full) {
        row.samples.size -> "yes"
        0 -> "no"
        else -> "$full of ${row.samples.size}"
    }
    val items = row.samples.map { it.itemReads }
    val itemsCell = if (items.distinct().size == 1) "${items.first()}" else "${items.min()} to ${items.max()}"
    return listOf(
        row.kind,
        row.side,
        millis(holds[holds.size / 2]),
        millis(holds.first()),
        millis(holds.last()),
        fullCell,
        itemsCell,
    )
}

private fun millis(duration: Duration): String =
    String.format(Locale.ROOT, "%.1f ms", duration.inWholeMicroseconds / MICROS_PER_MILLI)

private const val MICROS_PER_MILLI = 1_000.0
