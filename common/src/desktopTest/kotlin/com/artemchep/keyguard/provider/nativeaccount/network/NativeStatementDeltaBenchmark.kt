@file:Suppress("TooManyFunctions") // The accounts, their histories, the runs over each network and the report.

package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.owedByEnds
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.history.NativeHistoryFixture
import com.artemchep.keyguard.provider.nativeaccount.history.NativeHistoryFixtures
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.command
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.share.state
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeReadBundle
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.assertSynced
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/**
 * What a session sends where two devices' statements differ, over [NetworkProfile]s. Each account
 * is brought in sync, then each history is signed from that state, and each network runs it from
 * the same bytes: both devices are put back before every run. One row per account, history,
 * profile and mode:
 *
 * - `long`: one connection, at most [LONG_WINDOW_MS] of simulated time;
 * - `visits`: on [VISITED] profiles, visits of [VISIT_MS] with [VISIT_GAP_MS] offline
 *   between them, until settled or [MOST_VISITS];
 * - `cut`: of a shareable account's history `one` on `mobile`, a connection cut after
 *   [CUT_FRAMES] frames, then one to the end.
 *
 * Where a session ends `Restated` (a statement it took dropped what its writer had queued), the
 * app's link opens another at once: so does every mode, within the same window. `visits` counts
 * the connections, `settle_ms` sums their simulated time, offline time aside.
 *
 * `lacked_*` are the statements one store holds that the other does not know, read before the
 * run; `sent_*` the statements in the bundles the receiver read (`onBundleRead`), duplicates
 * included, and `entries_*` the entry rows in them; `mail_owed*` what `owedByEnds` says A owes B
 * by mailbox for the ends B shows A; `stop` how the last connection ended; `held_*` those of
 * `sent_*` the receiver knew before the run, or read a second time. It asserts only what
 * holds whatever the giver sends: the history was signed, B lacks what it says, and a run that
 * settled leaves both devices holding the same statements, and the same edited values.
 *
 * Opt in with `:common:nativeStatementDelta`, which sets [REPORT]: the ordinary test task
 * excludes the class. [ACCOUNTS], [PROFILES] and [HISTORIES] pick subsets, [ROSTER] the least
 * host statements of the roster.
 */
class NativeStatementDeltaBenchmark {
    private val file = File(checkNotNull(System.getProperty(REPORT)))
    private val summary = file.resolveSibling("summary.md")
    private val accounts = listed(ACCOUNTS, ALL_ACCOUNTS)
    private val profiles = listed(PROFILES, ALL_PROFILES.map { it.name }).map { name ->
        ALL_PROFILES.singleOrNull { it.name == name } ?: error("Unknown profile $name")
    }
    private val historyNames = listed(HISTORIES, ALL_HISTORIES).onEach {
        require(it in ALL_HISTORIES) { "Unknown history $it" }
    }
    private val roster = System.getProperty(ROSTER, DEFAULT_ROSTER.toString()).toInt().also { require(it > 0) }
    private val measured = mutableListOf<Row>()
    private val sizes = mutableListOf<String>()

    @Test
    fun measure() {
        file.parentFile.mkdirs()
        file.writeText(HEADER.joinToString(",") + "\n")
        for (account in accounts) {
            when (account) {
                PRIVATE -> privateAccount()
                HOUSEHOLD -> household()
                ROSTER_ACCOUNT -> rosterAccount()
                else -> error("Unknown account $account")
            }
            writeSummary()
        }
        println(summary.readText())
    }

    // ---------------------------------------------------------------- accounts

    /** Two devices of one person, a few items, then [PURGES] purges by A, all taken by B. */
    private fun privateAccount() = deltaTest {
        val a = device()
        val b = pair(a)
        quiet(a, b)
        val items = List(PURGES + SPARE_ITEMS) { noteRow("Item $it", notes = "Small") }
        a.saved(*items.map { NativeChange.NewItem(it) }.toTypedArray())
        sync(a, b)
        items.take(PURGES).forEach { a.purgeOf(it.cipherId) }
        sync(a, b)
        sizes += "$PRIVATE: ${items.size} items, $PURGES purges by A, ${a.heldIds().size} statements"
        val spare = items.drop(PURGES).map { it.cipherId }
        val account = Account(PRIVATE, a, b, Saved(a, b, BASE), shareable = false)
        measure(account, privateHistories(account, spare))
    }

    private fun privateHistories(
        account: Account,
        spare: List<String>,
    ): List<History> {
        val (a, b) = account.a to account.b
        return listOf(
            History(ONE) { Expected(up = a.purgeOf(spare[0])) },
            History(TWO) { Expected(up = a.purgeOf(spare[0]) + a.purgeOf(spare[1])) },
            // A third device paired on A, of which B does not hear: its `deviceAdd`.
            History(OTHER_KIND) { Expected(up = setOf(pair(a, "C").device)) },
            History(BOTH) { Expected(up = a.purgeOf(spare[0]), down = b.purgeOf(spare[1])) },
            History(RESTORED) { restored(account) { spare.take(RESTORED_COUNT).flatMap { a.purgeOf(it) }.toSet() } },
            History(HOLE) { hole(a, b, { a.purgeOf(spare[0]) }, { a.purgeOf(spare[1]) }) },
            History(EDITS) { privateEdits(a, b, spare, both = false) },
            History(EDITS_BOTH) { privateEdits(a, b, spare, both = true) },
        )
    }

    /** As `two`, and A edits three items; with [both], B edits a fourth while apart. */
    private fun privateEdits(
        a: SyncDevice,
        b: SyncDevice,
        spare: List<String>,
        both: Boolean,
    ): Expected {
        val up = a.purgeOf(spare[0]) + a.purgeOf(spare[1])
        val edits = a.edited(spare.subList(2, 2 + EDITED))
        val theirs = if (both) b.edited(listOf(spare[2 + EDITED])) else emptyMap()
        return Expected(up, edits = edits + theirs)
    }

    /**
     * A host with two devices, three guests with one device each, six collections of
     * [HOUSEHOLD_ITEMS] items, each granted to two or three of the guests; all in sync. A is the
     * host's first device, B the first guest's.
     */
    private fun household() = deltaTest {
        val a = device(shareableHost("H1"))
        val h2 = pair(a, "H2")
        val collections = List(COLLECTIONS) { a.hostCreate("Collection $it") }
        val guests = GUESTS.map { device(inviteGuest(a, it)) }
        val items = ACCESS.mapIndexed { index, readers ->
            readers.forEach { guest ->
                // B may edit the collection all three read: what B edits while apart.
                val level = if (index == SHARED_COLLECTION && guest == 0) GrantLevel.Edit else GrantLevel.View
                a.granted(collections[index], guests[guest].person, level)
            }
            val notes = List(HOUSEHOLD_ITEMS) { noteRow("Item $index.$it", notes = "Small") }
            a.saved(*notes.map { NativeChange.NewItem(it, collections[index].toString()) }.toTypedArray())
            notes.map { it.cipherId }
        }
        val others = listOf(h2) + guests
        quiet(a, *others.toTypedArray())
        others.forEach { sync(a, it) }
        val b = guests.first()
        sizes += "$HOUSEHOLD: a host with 2 devices, ${guests.size} guests, $COLLECTIONS collections of " +
            "$HOUSEHOLD_ITEMS items, ${a.heldIds().size} statements"
        // Grants the host may still sign: a collection each person lacks.
        val grants = LACKING.map { (collection, guest) -> collections[collection] to guests[guest].person }
        val account = Account(HOUSEHOLD, a, b, Saved(a, b, BASE), shareable = true)
        // A edits one item of each of three collections B reads; B one more of the one it may edit.
        val edited = Edited(byA = B_READS.map { items[it].first() }, byB = items[SHARED_COLLECTION].last())
        measure(account, sharedHistories(account, grants, edited) { guestPairs(b) })
    }

    /** The history benchmark's generated account; the host signed at least [roster] of its statements. */
    private fun rosterAccount() {
        val work = createTempDirectory("native-delta").toFile()
        try {
            val (fixture, mib) = rosterFixture(work)
            deltaTest { roster(fixture, mib, work) }
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun NetworkTrial.roster(
        fixture: NativeHistoryFixture,
        mib: Int,
        work: File,
    ) {
        val a = device(fixture.openHost(work))
        val b = device(fixture.openGuest(work))
        val state = a.state()
        // The fixture holds no items: a few, in a collection the guest may edit, before the base state.
        val editable = state.collections.sorted().first { state.accessOf(b.person, it) == AccessLevel.Edit }
        val notes = List(EDITED + 1) { noteRow("Item $it", notes = "Small") }
        a.saved(*notes.map { NativeChange.NewItem(it, editable.toString()) }.toTypedArray())
        sync(a, b)
        sizes += "$ROSTER_ACCOUNT: the $mib MiB history fixture, the host signed ${a.signedByHost()} of " +
            "${a.heldIds().size} statements (at least $roster), ${notes.size} items saved in a collection " +
            "the guest may edit"
        val lacking = state.collections.sorted().filter { state.accessOf(b.person, it) == null }
        check(lacking.size >= RESTORED_COUNT) { "The guest lacks only ${lacking.size} collections." }
        val account = Account(ROSTER_ACCOUNT, a, b, Saved(a, b, BASE), shareable = true)
        val edited = Edited(byA = notes.take(EDITED).map { it.cipherId }, byB = notes.last().cipherId)
        measure(account, sharedHistories(account, lacking.map { it to b.person }, edited) { guestPairs(b) })
    }

    /** The smallest history fixture whose host signed at least [roster] statements, and its size. */
    private fun rosterFixture(work: File): Pair<NativeHistoryFixture, Int> {
        val root = File(System.getProperty(CACHE) ?: "build/native-history")
        for (mib in ROSTER_MIB) {
            // The history benchmark's labels and sizes: the same account, kept between runs.
            val target = if (mib <= SMALL_MIB) mib * MIB - MIB / 2 else mib * MIB
            val fixture = NativeHistoryFixtures.obtain(root, "${mib}mib", target)
            val host = fixture.openHost(work)
            val signed = try {
                host.signedByHost()
            } finally {
                host.driver.close()
                host.blobRoot.toFile().deleteRecursively()
            }
            if (signed >= roster) return fixture to mib
        }
        error("No history fixture holds $roster statements of its host.")
    }

    /**
     * The histories of a shareable account: [grants] are grants the host may sign, each of a
     * collection its person lacks, the first to B's person; [edited] the items each side edits;
     * [guestSigns] has B sign something.
     */
    private fun sharedHistories(
        account: Account,
        grants: List<Pair<Id, Id>>,
        edited: Edited,
        guestSigns: suspend NetworkTrial.() -> Set<Id>,
    ): List<History> {
        val (a, b) = account.a to account.b
        return listOf(
            History(ONE) { Expected(up = a.granted(grants[0])) },
            History(TWO) {
                val created = a.hostCreate("New")
                Expected(up = setOf(created) + a.granted(created to b.person))
            },
            History(BOTH) { Expected(up = a.granted(grants[0]), down = guestSigns()) },
            History(RESTORED) { restored(account) { grants.take(RESTORED_COUNT).flatMap { a.granted(it) }.toSet() } },
            History(HOLE) { hole(a, b, { a.granted(grants[1]) }, { a.granted(grants[2]) }) },
            History(EDITS) { sharedEdits(a, b, edited, both = false) },
            History(EDITS_BOTH) { sharedEdits(a, b, edited, both = true) },
        )
    }

    /** As `two`, and A edits three items B reads; with [both], B edits another while apart. */
    private fun sharedEdits(
        a: SyncDevice,
        b: SyncDevice,
        edited: Edited,
        both: Boolean,
    ): Expected {
        val created = a.hostCreate("New")
        val up = setOf(created) + a.granted(created to b.person)
        val edits = a.edited(edited.byA)
        val theirs = if (both) b.edited(listOf(edited.byB)) else emptyMap()
        return Expected(up, edits = edits + theirs)
    }

    // ---------------------------------------------------------------- histories

    /**
     * What a guest signs: the `deviceAdd` of a second device of its own, paired on [b]. Not a
     * `deviceRemove`, which ends the session it arrives in (`NativeSessionEnd.Restated`).
     */
    private fun NetworkTrial.guestPairs(b: SyncDevice): Set<Id> = setOf(pair(b, "${b.name} 2").device)

    /** Signs three statements on A and syncs them, then puts B alone back: a restore from an older copy. */
    private suspend fun NetworkTrial.restored(
        account: Account,
        sign: () -> Set<Id>,
    ): Expected {
        val signed = sign()
        check(signed.size >= RESTORED_COUNT) { "Signed ${signed.size} statements." }
        sync(account.a, account.b)
        account.base.b.restore(clock = false)
        return Expected(up = signed)
    }

    /** A signs [first], then [second]; B takes only [second], as a bundle: a hole behind equal tips. */
    private fun hole(
        a: SyncDevice,
        b: SyncDevice,
        first: () -> Set<Id>,
        second: () -> Set<Id>,
    ): Expected {
        val behind = first()
        val tips = second()
        val bytes = a.locked { tips.map { PublicBytes(checkNotNull(a.store().statementBytes(it))) } }
        takeByHand(b, a, Bundle(statements = bytes))
        val held = b.heldIds()
        assertTrue(tips.all { it.hex in held }, "B did not take the later statements.")
        assertTrue(behind.none { it.hex in held }, "B holds the statements behind them.")
        return Expected(up = behind)
    }

    // ---------------------------------------------------------------- runs

    private suspend fun NetworkTrial.measure(
        account: Account,
        histories: List<History>,
    ) {
        histories.filter { it.name in historyNames }.forEachIndexed { index, history ->
            account.base.restore()
            val expected = history.make(this)
            val lacked = Lacked.of(account.a, account.b)
            val what = "${account.name} ${history.name}"
            assertEquals(expected.up.mapTo(HashSet()) { it.hex }, lacked.up, "$what: what B lacks")
            assertEquals(expected.down.mapTo(HashSet()) { it.hex }, lacked.down, "$what: what A lacks")
            val before = Before(lacked, mailOwed(account.a, account.b), expected.edits)
            val saved = Saved(account.a, account.b, "$HISTORY$index")
            try {
                runs(account, history.name, before, saved)
            } finally {
                saved.drop()
            }
        }
        account.base.drop()
    }

    private suspend fun NetworkTrial.runs(
        account: Account,
        history: String,
        before: Before,
        saved: Saved,
    ) {
        val (a, b) = account.a to account.b
        for (profile in profiles) {
            saved.restore()
            record(account, history, profile, LONG, before) { connect(a, b, profile, LONG_WINDOW_MS) }
            if (profile in VISITED) {
                saved.restore()
                record(account, history, profile, VISITS, before) { visits(a, b, profile) }
            }
        }
        if (account.shareable && history == ONE && NetworkProfile.mobile in profiles) {
            saved.restore()
            record(account, history, NetworkProfile.mobile, CUT, before) { cut(a, b) }
        }
    }

    /**
     * Connections for at most [windowMs] in all: a session that ends [NativeSessionEnd.Restated]
     * is opened again at once, as the app's link does; any other end is the last.
     */
    private suspend fun NetworkTrial.connect(
        a: SyncDevice,
        b: SyncDevice,
        profile: NetworkProfile,
        windowMs: Long,
    ): List<Window> {
        val windows = mutableListOf(exchange(a, b, profile, windowMs))
        while (windows.last().isRestated && windows.size < MOST_RESTATED) {
            val left = windowMs - windows.sumOf { it.durationMs }
            if (left <= 0) break
            windows += exchange(a, b, profile, left)
        }
        return windows
    }

    /** Short visits with time offline between them, until one settles. */
    private suspend fun NetworkTrial.visits(
        a: SyncDevice,
        b: SyncDevice,
        profile: NetworkProfile,
    ): List<Window> {
        val windows = mutableListOf<Window>()
        repeat(MOST_VISITS) { visit ->
            if (visit > 0) {
                a.restart()
                b.restart()
                offline(VISIT_GAP_MS)
            }
            windows += connect(a, b, profile, VISIT_MS)
            if (windows.last().settled) return windows
        }
        return windows
    }

    /** A connection cut after a few frames, then one to the end. */
    private suspend fun NetworkTrial.cut(
        a: SyncDevice,
        b: SyncDevice,
    ): List<Window> {
        val first = exchange(a, b, NetworkProfile.mobile, LONG_WINDOW_MS, cutAfter = CUT_FRAMES)
        a.restart()
        b.restart()
        return listOf(first) + connect(a, b, NetworkProfile.mobile, LONG_WINDOW_MS)
    }

    @Suppress("LongParameterList") // What the row names, what was known before, and the run.
    private suspend fun NetworkTrial.record(
        account: Account,
        history: String,
        profile: NetworkProfile,
        mode: String,
        before: Before,
        run: suspend NetworkTrial.() -> List<Window>,
    ) {
        val crossed = Crossed(before.lacked)
        val started = TimeSource.Monotonic.markNow()
        val windows = crossed.counting(account.a, account.b) { run() }
        val real = started.elapsedNow().inWholeMilliseconds
        val settled = windows.last().settled
        if (settled) account.checkSettled(before.edits)
        val row = Row(account.name, history, profile.name, mode, before, crossed, windows, real)
        measured += row
        file.appendText(row.values.joinToString(",") + "\n")
        println("${row.values.joinToString(" ")} ends=${windows.last().ends}")
    }

    // ---------------------------------------------------------------- the report

    private fun writeSummary() {
        val text = StringBuilder()
        text.appendLine(
            "Sizes: ${sizes.joinToString("; ")}. Profiles: ${profiles.joinToString { it.name }}. " +
                "Long: one connection of at most ${LONG_WINDOW_MS / MILLIS_PER_HOUR} h; visits: " +
                "${VISIT_MS / MILLIS_PER_SECOND} s online, ${VISIT_GAP_MS / MILLIS_PER_SECOND} s offline, " +
                "at most $MOST_VISITS; cut: after $CUT_FRAMES frames on mobile, then one connection. " +
                "A session that ends `Restated` is reopened at once; `visits` counts connections, " +
                "`settle_ms` their simulated time online.",
        )
        measured.map { it.account }.distinct().forEach { account ->
            text.appendLine().appendLine("## $account").appendLine()
            text.append(table(measured.filter { it.account == account }.map { it.values.drop(1) }))
        }
        summary.writeText(text.toString())
    }

    private fun table(rows: List<List<String>>): String {
        val header = HEADER.drop(1)
        val widths = header.indices.map { column -> (rows.map { it[column] } + header[column]).maxOf { it.length } }
        val right = header.map { it !in TEXT_COLUMNS }
        fun line(cells: List<String>) = cells.indices.joinToString(" | ", "| ", " |\n") { column ->
            if (right[column]) cells[column].padStart(widths[column]) else cells[column].padEnd(widths[column])
        }
        val rule = widths.indices.joinToString("|", "|", "|\n") { column ->
            "-".repeat(widths[column] + 1) + if (right[column]) ":" else "-"
        }
        return line(header) + rule + rows.joinToString("") { line(it) }
    }

    private fun deltaTest(block: suspend NetworkTrial.() -> Unit) = runTest(timeout = TEST_TIMEOUT) {
        NetworkTrial(testScheduler).use { it.block() }
    }

    private companion object {
        const val REPORT = "keyguard.native-delta.report"
        const val ROSTER = "keyguard.native-delta.roster"
        const val ACCOUNTS = "keyguard.native-delta.accounts"
        const val PROFILES = "keyguard.native-delta.profiles"
        const val HISTORIES = "keyguard.native-delta.histories"
        const val CACHE = "keyguard.native-history.cache"

        const val PRIVATE = "private"
        const val HOUSEHOLD = "household"
        const val ROSTER_ACCOUNT = "roster"
        val ALL_ACCOUNTS = listOf(PRIVATE, HOUSEHOLD, ROSTER_ACCOUNT)
        val ALL_PROFILES = listOf(
            NetworkProfile.healthy,
            NetworkProfile.mobile,
            NetworkProfile.poor,
            NetworkProfile.edge,
            NetworkProfile.asymmetric,
        )
        val VISITED = setOf(NetworkProfile.mobile, NetworkProfile.edge)

        const val ONE = "one"
        const val TWO = "two"
        const val OTHER_KIND = "other-kind"
        const val BOTH = "both"
        const val RESTORED = "restored"
        const val HOLE = "hole"
        const val EDITS = "edits"
        const val EDITS_BOTH = "edits-both"
        val ALL_HISTORIES = listOf(ONE, TWO, OTHER_KIND, BOTH, RESTORED, HOLE, EDITS, EDITS_BOTH)
        const val LONG = "long"
        const val VISITS = "visits"
        const val CUT = "cut"

        const val PURGES = 64
        const val SPARE_ITEMS = 8
        const val RESTORED_COUNT = 3
        const val COLLECTIONS = 6
        const val HOUSEHOLD_ITEMS = 2
        const val EDITED = 3

        /** The collection all three guests read, which B may edit. */
        const val SHARED_COLLECTION = 3

        /** Three collections B reads, by index in [ACCESS]. */
        val B_READS = listOf(0, 2, 3)
        val GUESTS = listOf("Ann", "Ben", "Cy")

        /** Of each collection, the guests granted it, by index in [GUESTS]. */
        val ACCESS = listOf(listOf(0, 1), listOf(1, 2), listOf(0, 2), listOf(0, 1, 2), listOf(1, 2), listOf(0, 1))

        /** A collection and a guest who lacks it: Ann (B) first. */
        val LACKING = listOf(1 to 0, 2 to 1, 0 to 2)

        const val DEFAULT_ROSTER = 1_000
        val ROSTER_MIB = listOf(16, 64, 128)
        const val SMALL_MIB = 16
        const val MIB = 1_048_576L

        const val MILLIS_PER_SECOND = 1_000L
        const val MILLIS_PER_HOUR = 3_600_000L
        const val LONG_WINDOW_MS = 6 * MILLIS_PER_HOUR
        const val VISIT_MS = 60_000L
        const val VISIT_GAP_MS = 30_000L
        const val MOST_VISITS = 40
        const val MOST_RESTATED = 10
        const val CUT_FRAMES = 6
        val TEST_TIMEOUT = 55.minutes

        const val BASE = "deltabase"
        const val HISTORY = "deltahistory"

        val HEADER = listOf(
            "account", "history", "profile", "mode", "lacked_up", "lacked_down", "sent_up", "sent_down",
            "statement_bytes_up", "statement_bytes_down", "entries_up", "entries_down", "bytes_up", "bytes_down",
            "settle_ms", "visits", "settled", "mail_owed", "mail_owed_bytes", "real_ms", "stop",
            "held_up", "held_down",
        )
        val TEXT_COLUMNS = setOf("account", "history", "profile", "mode", "settled", "stop")

        fun listed(
            property: String,
            all: List<String>,
        ): List<String> = System.getProperty(property)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: all
    }
}

// ---------------------------------------------------------------------------- what a run knows

/** An account in sync: the pair measured, A giving to B, and both as they were before any history. */
private class Account(
    val name: String,
    val a: SyncDevice,
    val b: SyncDevice,
    val base: Saved,
    val shareable: Boolean,
) {
    /**
     * Both hold the same statements and each of [edits]' values; a private account's devices show
     * the same, and both match a rebuild.
     */
    fun checkSettled(edits: Map<String, String>) {
        assertEquals(a.statementRows(), b.statementRows(), "$name: the devices hold other statements.")
        edits.forEach { (cipherId, value) ->
            listOf(a, b).forEach { device ->
                assertEquals(value, device.cipher(cipherId)?.data_?.notes, "$name: $device shows $cipherId")
            }
        }
        if (!shareable) assertSynced(a, b)
        a.checkAgainstRebuild()
        b.checkAgainstRebuild()
    }
}

/** A history signed from the account in sync: what B lacks of A's, and A of B's. */
private class History(
    val name: String,
    val make: suspend NetworkTrial.() -> Expected,
)

private class Expected(
    val up: Set<Id>,
    val down: Set<Id> = emptySet(),
    /** The items edited while apart, each with the value it has now. */
    val edits: Map<String, String> = emptyMap(),
)

/** The items A edits in a shareable account's edit histories, and the one B edits. */
private class Edited(
    val byA: List<String>,
    val byB: String,
)

/** The statements each side holds that the other does not know, by id. */
private class Lacked(
    val up: Set<String>,
    val down: Set<String>,
) {
    companion object {
        fun of(
            a: SyncDevice,
            b: SyncDevice,
        ) = Lacked(
            up = a.heldIds() - b.knownIds(),
            down = b.heldIds() - a.knownIds(),
        )
    }
}

/** What is known before a run: [lacked], what A owes B by mailbox, by count and bytes, and the [edits] made. */
private class Before(
    val lacked: Lacked,
    val mail: Pair<Int, Long>,
    val edits: Map<String, String>,
)

/**
 * The statements in the bundles each side read, duplicates included, and their bytes; of them,
 * `held` those the receiver did not lack before the run ([lacked]) or read before in it.
 */
private class Crossed(private val lacked: Lacked) {
    var up = 0L
    var upBytes = 0L
    var down = 0L
    var downBytes = 0L
    var entriesUp = 0L
    var entriesDown = 0L
    var heldUp = 0L
    var heldDown = 0L
    private val readUp = HashSet<String>()
    private val readDown = HashSet<String>()

    private fun read(
        bundle: NativeReadBundle,
        fromA: Boolean,
    ) {
        val statements = bundle.allStatements
        val bytes = statements.sumOf { it.toByteArray().size.toLong() }
        val ids = statements.map { it.id.hex }
        if (fromA) {
            up += statements.size
            upBytes += bytes
            entriesUp += bundle.rows.size
            heldUp += ids.count { it !in lacked.up || !readUp.add(it) }
        } else {
            down += statements.size
            downBytes += bytes
            entriesDown += bundle.rows.size
            heldDown += ids.count { it !in lacked.down || !readDown.add(it) }
        }
    }

    suspend fun <T> counting(
        a: SyncDevice,
        b: SyncDevice,
        block: suspend () -> T,
    ): T {
        val onA = a.onBundleRead
        val onB = b.onBundleRead
        a.onBundleRead = { peer, bundle ->
            read(bundle, fromA = false)
            onA(peer, bundle)
        }
        b.onBundleRead = { peer, bundle ->
            read(bundle, fromA = true)
            onB(peer, bundle)
        }
        return try {
            block()
        } finally {
            a.onBundleRead = onA
            b.onBundleRead = onB
        }
    }
}

/** One row of the report, as its cells. */
private class Row(
    val account: String,
    history: String,
    profile: String,
    mode: String,
    before: Before,
    crossed: Crossed,
    windows: List<Window>,
    real: Long,
) {
    val values: List<String> = listOf(
        account, history, profile, mode,
        before.lacked.up.size, before.lacked.down.size,
        crossed.up, crossed.down, crossed.upBytes, crossed.downBytes, crossed.entriesUp, crossed.entriesDown,
        windows.sumOf { it.upload }, windows.sumOf { it.download },
        windows.sumOf { it.durationMs }, windows.size, windows.last().settled,
        before.mail.first, before.mail.second, real, windows.last().stop,
        crossed.heldUp, crossed.heldDown,
    ).map { it.toString() }
}

// ---------------------------------------------------------------------------- the devices

/**
 * The account's tables of [device], copied into plain tables of its own database named with
 * [prefix], as [NetworkCheckpoint] copies them into temporary ones: a database file of the
 * history fixture opens a connection for each statement outside a transaction, which would drop
 * temporary tables.
 */
private class Snapshot(
    private val device: SyncDevice,
    private val prefix: String,
) {
    private val now = device.now
    private val tables = device.checkpointTables()

    init {
        tables.forEach { execute("CREATE TABLE ${prefix}_$it AS SELECT * FROM $it") }
    }

    /** Puts the tables back, and with [clock] the device's time; its process state is new. */
    fun restore(clock: Boolean = true) {
        device.database.transaction {
            tables.asReversed().forEach { execute("DELETE FROM $it") }
            tables.forEach { execute("INSERT INTO $it SELECT * FROM ${prefix}_$it") }
        }
        if (clock) device.now = now
        device.random = Random(RANDOM_SEED)
        device.restart()
    }

    fun drop() = tables.forEach { execute("DROP TABLE ${prefix}_$it") }

    private fun execute(sql: String) = device.driver.execute(null, sql, 0)
}

/** Both devices of a pair, kept as [Snapshot]s. */
private class Saved(
    a: SyncDevice,
    b: SyncDevice,
    prefix: String,
) {
    val a = Snapshot(a, prefix)
    val b = Snapshot(b, prefix)

    fun restore() {
        a.restore()
        b.restore()
    }

    fun drop() {
        a.drop()
        b.drop()
    }
}

private const val RANDOM_SEED = 42
private const val SYNC_TRIES = 3
private const val SYNC_WINDOW_MS = 600_000L

/** No arrival is checked against a rebuild: a settled run checks once. */
private fun quiet(vararg devices: SyncDevice) = devices.forEach { it.checkArrivals = false }

/** Healthy connections until [a] and [b] settle holding the same statements. */
private suspend fun NetworkTrial.sync(
    a: SyncDevice,
    b: SyncDevice,
) {
    repeat(SYNC_TRIES) {
        val window = exchange(a, b, NetworkProfile.healthy, SYNC_WINDOW_MS)
        if (window.settled && a.statementRows() == b.statementRows()) return
        a.restart()
        b.restart()
    }
    fail("$a and $b did not sync.")
}

/** What [a] owes [b] by mailbox for the ends [b] shows [a] now: the statements, and their bytes. */
private fun mailOwed(
    a: SyncDevice,
    b: SyncDevice,
): Pair<Int, Long> {
    val ends = b.locked { NativeHanding(b.primitives).view(it, b.accountId, a.device, b.now) }?.ends ?: Ends.None
    return a.locked {
        val store = a.store()
        val owed = owedByEnds(store, b.device, ends, limit = Int.MAX_VALUE, statementLimit = Int.MAX_VALUE)
        owed.statements.size to owed.statements.sumOf { (store.statementBytes(it)?.size ?: 0).toLong() }
    }
}

private val Id.hex: String get() = toString().uppercase()

/** The connection ended unsettled because a side's session restated: the app opens another at once. */
private val Window.isRestated: Boolean get() = !settled && NativeSessionEnd.Restated in ends

/** The ids of the statements whose bytes this device keeps. */
private fun SyncDevice.heldIds(): Set<String> =
    rows("SELECT hex(statementId) FROM nativeStatement WHERE accountId = ? AND bytes IS NOT NULL", 1).toSet()

/** The ids of the statements this device knows, those found void too. */
private fun SyncDevice.knownIds(): Set<String> =
    rows("SELECT hex(statementId) FROM nativeStatement WHERE accountId = ?", 1).toSet()

private fun SyncDevice.statementRows(): List<String> =
    rows("SELECT hex(statementId), state FROM nativeStatement WHERE accountId = ? ORDER BY 1", 2)

private fun SyncDevice.signedByHost(): Int = locked { store().statements().statements.values.count { it.by == person } }

private fun SyncDevice.signedBy(answer: NativeHostAnswer): Set<Id> =
    assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements.toSet()

private fun SyncDevice.purgeOf(cipherId: String): Set<Id> = signedBy(purge(listOf(read(cipherId))))

/** A `grant` of the collection of [grant] to its person, with any `rekey` that follows. */
private fun SyncDevice.granted(
    what: Pair<Id, Id>,
    level: GrantLevel = GrantLevel.View,
): Set<Id> = signedBy(
    command { database, seed, now, after ->
        grant(database, accountId, what.first, what.second, level, seed, now, after)
    },
)

private fun SyncDevice.granted(
    collection: Id,
    to: Id,
    level: GrantLevel,
): Set<Id> = granted(collection to to, level)

/** [this] device edits the notes of each of [cipherIds]: each id, with the value it now has. */
private fun SyncDevice.edited(cipherIds: List<String>): Map<String, String> = cipherIds.associateWith { cipherId ->
    "Edited on $name".also { edit(cipherId, it) }
}
