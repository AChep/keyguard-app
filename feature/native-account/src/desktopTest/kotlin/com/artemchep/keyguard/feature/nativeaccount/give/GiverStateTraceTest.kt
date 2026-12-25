package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.replay.ModelReplayTest
import com.artemchep.keyguard.feature.nativeaccount.replay.Tally
import com.artemchep.keyguard.feature.nativeaccount.replay.TraceReplay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Over every history the model wrote (as [NotActiveHandingTraceTest] replays them): after each
 * event that changed what a device holds of the statements, the indexes of that device's
 * [GiverState] must answer what a scan of every statement it holds answers. Above all
 * [GiverState.removalsOf] must give, in the same order, what `PeerView.removalsOf` gave when it
 * scanned the statements ([scannedRemovalsOf], a copy of it), for no writer, each person, every
 * person, and an id that signs nothing. And [GiverState.notActiveReceiversOf] must give, for
 * every statement, what filtering [GiverState.notActive] with [mayHandNotActive] gives, and
 * what the frozen rule gives ([FrozenHanding.notActiveReceiversOf]).
 */
class GiverStateTraceTest {
    @Test
    fun `every history's giver state answers what a scan of its statements answers`() {
        val root = System.getProperty(ModelReplayTest.TRACES_PROPERTY)
            ?.let(::File)
            ?: fail("The system property '${ModelReplayTest.TRACES_PROPERTY}' does not name the traces' directory.")
        if (!root.isDirectory) fail("The traces' directory '$root' does not exist: nothing would be checked.")
        val seen = Seen()
        val failures = mutableListOf<String>()
        ModelReplayTest.SUITES.forEach { suite ->
            val files = File(root, suite).listFiles { file -> file.extension == "json" }?.sortedBy { it.name }.orEmpty()
            if (files.isEmpty()) fail("The suite '$suite' has no traces.")
            files.forEach { file ->
                val name = "$suite/${file.name}"
                val sweep = Sweep(name, seen)
                val trace = Json.parseToJsonElement(file.readText()).jsonObject
                try {
                    TraceReplay(name, trace, Tally(), sweep::afterEvent, judgeCopies = false).run()
                } catch (e: AssertionError) {
                    failures += "$name: the replay failed: ${e.message}"
                }
                failures += sweep.failures
            }
        }
        println(seen.report())
        assertEquals(emptyList(), failures.take(FAILURES_SHOWN), "${failures.size} differences.")
        seen.assertSeen()
    }

    /** What the sweep of one trace saw differ, and the state it keeps between events. */
    private class Sweep(
        private val name: String,
        private val seen: Seen,
    ) {
        val failures = mutableListOf<String>()

        /** Every statement of the history so far, held by any device, by id. */
        private val universe = LinkedHashMap<Id, Statement>()

        /** What each device held of the statements when it was last checked, by identity. */
        private val checked = HashMap<Int, Pair<Map<Id, Statement>, Map<Id, Statement>>>()

        /** An id that names nothing. */
        private val nobody = Id.of(ByteArray(ID_BYTES) { 0x7f })

        fun afterEvent(
            event: Int,
            holdings: Map<Int, Holdings>,
        ) {
            holdings.values.forEach { held ->
                universe.putAll(held.statements)
                universe.putAll(held.keptBeside)
            }
            holdings.forEach { (handle, held) ->
                val last = checked[handle]
                if (last != null && last.first === held.statements && last.second === held.keptBeside) return@forEach
                checked[handle] = held.statements to held.keptBeside
                check("event $event, device $handle", StatementsHeld.of(held))
            }
        }

        private fun check(
            where: String,
            held: StatementsHeld,
        ) {
            if (failures.size >= FAILURES_SHOWN) return
            val giverState = GiverState.of(held, TEST_ENDS_PRIMITIVES)
            val host = held.account.host
            val people = (universe.values.filterIsInstance<PersonAdd>().map { it.id } + host).distinct().sorted()
            checkRemovalsOf(where, held, giverState, people)
            checkRemovalsNaming(where, held, giverState, people)
            checkNotActive(where, held, giverState, people)
            checkNotActiveReceiversOf(where, held, giverState, people)
        }

        /** The removals by signer, in the order a bundle names them. */
        private fun checkRemovalsOf(
            where: String,
            held: StatementsHeld,
            giverState: GiverState,
            people: List<Id>,
        ) {
            val writerSets = listOf(emptySet(), people.toSet(), people.toSet() + nobody, setOf(nobody)) +
                people.map { setOf(it) }
            writerSets.forEach { writers ->
                val scanned = scannedRemovalsOf(held, writers).toList()
                val indexed = giverState.removalsOf(writers).toList()
                if (indexed != scanned) failures += "$name, $where: removals of $writers: $indexed, scanned $scanned"
                if (scanned.size > 1) seen.removalSigners += 1
                if (scanned.isNotEmpty()) seen.removalSets += 1
            }
        }

        /** The removals that name each device, and the `personRemove` statements that name each person. */
        private fun checkRemovalsNaming(
            where: String,
            held: StatementsHeld,
            giverState: GiverState,
            people: List<Id>,
        ) {
            val all = held.statements.values
            val devices = (universe.values.filterIsInstance<DeviceAdd>().map { it.id } + nobody).distinct()
            devices.forEach { device ->
                val scanned = all
                    .filter { (it as? DeviceRemove)?.device == device || (it as? DeviceCut)?.device == device }
                    .sortedBy { it.id }
                val indexed = giverState.removalsNaming(device)
                if (indexed != scanned) failures += "$name, $where: removals naming $device: $indexed, scanned $scanned"
                if (scanned.isNotEmpty()) seen.deviceRemovals += 1
            }
            (people + nobody).forEach { person ->
                val scanned = all.filterIsInstance<PersonRemove>().filter { it.person == person }.sortedBy { it.id }
                val indexed = giverState.personRemovesOf(person)
                if (indexed != scanned) {
                    failures += "$name, $where: personRemoves of $person: $indexed, scanned $scanned"
                }
                if (scanned.isNotEmpty()) seen.personRemovals += 1
            }
        }

        /** The devices that are not active, and by person, as `PeerView.person` tells it. */
        private fun checkNotActive(
            where: String,
            held: StatementsHeld,
            giverState: GiverState,
            people: List<Id>,
        ) {
            val notActive = FrozenHanding.notActiveReceivers(held)
            if (giverState.notActive != notActive) {
                failures += "$name, $where: not active ${giverState.notActive}, frozen $notActive"
            }
            val byPerson = notActive
                .mapNotNull { device -> PeerView(held, device).person?.let { it to device } }
                .groupBy({ it.first }, { it.second })
            if (giverState.notActiveByPerson != byPerson) {
                failures += "$name, $where: not active by person ${giverState.notActiveByPerson}, scanned $byPerson"
            }
            (people + nobody).forEach { person ->
                if (giverState.notActiveOf(person) != byPerson[person].orEmpty()) {
                    failures += "$name, $where: not active of $person ${giverState.notActiveOf(person)}"
                }
            }
            if (byPerson.isNotEmpty()) seen.notActiveByPerson += 1
        }

        /**
         * The devices that are not active a row of each statement is written for: every
         * statement of the history so far, and ones no history holds (a `settings` of each person
         * but the host, a `deviceRemove` of an id that names a statement of another kind, and one
         * of an id nobody holds). [GiverState.notActiveReceiversOf] must give [GiverState.notActive]
         * filtered by [mayHandNotActive], each device's person as `PeerView.person` tells it with
         * no recorded person, as the store's `toLeave` has it; and what the frozen rule gives. It
         * is asked of a state of its own, whose indexes no other question made first.
         */
        private fun checkNotActiveReceiversOf(
            where: String,
            held: StatementsHeld,
            giverState: GiverState,
            people: List<Id>,
        ) {
            val host = held.account.host
            val asked = GiverState.of(held, TEST_ENDS_PRIMITIVES)
            val persons = giverState.notActive.associateWith { PeerView(giverState, it).person }
            val frozenNotActive = FrozenHanding.notActiveReceivers(held)
            val otherKind = held.statements.values.filter { it !is DeviceAdd }.minOfOrNull { it.id } ?: nobody
            val unheld: List<Statement> = people.filter { it != host }.map { Settings(headBy(it), 1uL) } +
                DeviceRemove(headBy(host), otherKind, lost = false) +
                DeviceRemove(headBy(host), nobody, lost = false)
            (universe.values + unheld).forEach { statement ->
                val receivers = asked.notActiveReceiversOf(statement)
                val filtered = giverState.notActive.filter { device ->
                    mayHandNotActive(statement, device, persons.getValue(device))
                }
                val frozen = frozenNotActive.filter { FrozenHanding.mayHandNotActive(held, it, null, statement) }
                if (receivers != filtered || receivers != frozen) {
                    failures += "$name, $where: ${statement.id} is written for $receivers, " +
                        "by the predicate $filtered, frozen $frozen"
                }
                seen.receiverSets += 1
                if (receivers.isNotEmpty()) seen.writtenFor.merge(statement::class.simpleName.orEmpty(), 1, Int::plus)
            }
        }

        /** The head of a statement no history holds, signed by [by]. */
        private fun headBy(by: Id) = StatementBase(nobody, by, n = 1u, prev = emptySet(), personSigned = false)
    }

    /** How often a comparison held something to compare. */
    private class Seen {
        var removalSets = 0
        var removalSigners = 0
        var deviceRemovals = 0
        var personRemovals = 0
        var notActiveByPerson = 0
        var receiverSets = 0

        /** The statements written for some device that is not active, by kind. */
        val writtenFor = sortedMapOf<String, Int>()

        fun report(): String = "Giver state over the traces: $removalSets removal lists " +
            "($removalSigners of several signers), $deviceRemovals devices named by a removal, " +
            "$personRemovals persons named by a personRemove, " +
            "$notActiveByPerson with devices not active by person; $receiverSets receiver sets compared, " +
            "written for a device that is not active: $writtenFor"

        fun assertSeen() {
            assertTrue(removalSets > 0, report())
            assertTrue(removalSigners > 0, report())
            assertTrue(deviceRemovals > 0, report())
            assertTrue(personRemovals > 0, report())
            assertTrue(notActiveByPerson > 0, report())
            assertTrue(receiverSets > 0, report())
            assertEquals(setOf("DeviceRemove", "DeviceCut", "PersonRemove"), writtenFor.keys, report())
        }
    }

    private companion object {
        const val FAILURES_SHOWN = 20
        const val ID_BYTES = 4

        /**
         * Reference for `PeerView.removalsOf`. Scan all held statements for removals that shut
         * someone out, group by signer and sort both the signers and their removals.
         */
        fun scannedRemovalsOf(
            held: StatementsHeld,
            writers: Set<Id>,
        ): Map<Id, List<Id>> = held.statements.values
            .filter { it.isRemovalThatShuts() && (it.by == held.account.host || it.by in writers) }
            .groupBy({ it.by }, { it.id })
            .entries
            .sortedBy { it.key }
            .associate { (signer, ids) -> signer to ids.sorted() }
    }
}
