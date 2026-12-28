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
 * Over every history the model wrote (`reference/model/traces`, as [ModelReplayTest]
 * replays them): after each event that changed what a device holds of the statements, that
 * device as the giver, every statement of the history so far, and every device of the history,
 * the giver itself, statements of other kinds held under a peer's id and an id nobody holds as
 * peers, with no recorded person, the one the history gives, and another, `PeerView.mayHand`
 * must give what [FrozenHanding] gives. So must the module's mailbox receivers, and the devices
 * that are not active a row of each statement held would be written for.
 *
 * Each case of the rule is counted ([Coverage]); the counts are printed, and those the traces
 * are known to hold must not be zero, so that a sweep that stops seeing them shows.
 */
class NotActiveHandingTraceTest {
    @Test
    fun `every history hands a device that is not active what the frozen rule hands it`() {
        val root = System.getProperty(ModelReplayTest.TRACES_PROPERTY)
            ?.let(::File)
            ?: fail("The system property '${ModelReplayTest.TRACES_PROPERTY}' does not name the traces' directory.")
        if (!root.isDirectory) fail("The traces' directory '$root' does not exist: nothing would be checked.")
        val coverage = Coverage()
        val failures = mutableListOf<String>()
        ModelReplayTest.SUITES.forEach { suite ->
            val files = File(root, suite).listFiles { file -> file.extension == "json" }?.sortedBy { it.name }.orEmpty()
            if (files.isEmpty()) fail("The suite '$suite' has no traces.")
            files.forEach { file ->
                val name = "$suite/${file.name}"
                val sweep = Sweep(name, coverage)
                val trace = Json.parseToJsonElement(file.readText()).jsonObject
                try {
                    TraceReplay(name, trace, Tally(), sweep::afterEvent, judgeCopies = false).run()
                } catch (e: AssertionError) {
                    failures += "$name: the replay failed: ${e.message}"
                }
                failures += sweep.failures
            }
        }
        println(coverage.report())
        assertEquals(emptyList(), failures.take(FAILURES_SHOWN), "${failures.size} differences.")
        coverage.assertCovered()
    }

    /** What the sweep of one trace saw differ, and the state it keeps between events. */
    private class Sweep(
        private val name: String,
        private val coverage: Coverage,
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

        @Suppress("CyclomaticComplexMethod", "LongMethod") // Each peer, each recorded person, each statement.
        private fun check(
            where: String,
            held: StatementsHeld,
        ) {
            if (failures.size >= FAILURES_SHOWN) return
            val statements = universe.values.toList()
            val people = statements.filterIsInstance<PersonAdd>().map { it.id } + held.account.host
            val otherKinds = held.statements.values.filter { it !is DeviceAdd }.map { it.id }.sorted().take(2)
            val peers = (
                universe.values.filterIsInstance<DeviceAdd>().map { it.id } +
                    listOfNotNull(held.device) + otherKinds + nobody
                ).distinct()
            val views = HashMap<Id, PeerView>()
            val isActive = FrozenHanding.activeOf(held)
            peers.forEach { peer ->
                val active = isActive(peer)
                val inHistory = (universe[peer] as? DeviceAdd)?.by
                val recorded = if (active) {
                    listOf(null)
                } else {
                    listOf(null, inHistory, people.firstOrNull { it != inHistory }).distinct()
                }
                recorded.forEach { person ->
                    val view = PeerView(held, peer, person)
                    if (person == null) views[peer] = view
                    if (view.isActive != active) {
                        failures += "$name, $where: $peer is active by PeerView ${view.isActive}, frozen $active"
                    }
                    statements.forEach { statement ->
                        // FrozenHanding.mayHand, with the state worked out once for every peer.
                        val frozen = active || FrozenHanding.mayHandNotActive(held, peer, person, statement)
                        if (view.mayHand(statement) != frozen) {
                            failures += "$name, $where: ${statement.id} to $peer (recorded $person): " +
                                "PeerView ${!frozen}, frozen $frozen"
                        }
                        if (!active) coverage.count(held, peer, person, statement, frozen)
                    }
                }
            }
            // Whom the mailbox leaves items for, and which of those that are not active a row of
            // each statement held is written for.
            val lastMet = { device: Id ->
                device.hashCode().mod(LAST_MET_KINDS).takeIf { it > 0 }?.let { NOW - it * DAY }
            }
            val receivers = mailboxReceivers(held, lastMet, NOW)
            val frozenActive = FrozenHanding.activeReceivers(held, lastMet, NOW)
            if (receivers.active != frozenActive) {
                failures += "$name, $where: the active receivers ${receivers.active}, frozen $frozenActive"
            }
            val frozenNotActive = FrozenHanding.notActiveReceivers(held)
            if (receivers.notActive != frozenNotActive) {
                failures += "$name, $where: the receivers not active ${receivers.notActive}, frozen $frozenNotActive"
            }
            // The question of one device, which works out none of the others, says the same.
            val giverState = GiverState.of(held, TEST_ENDS_PRIMITIVES)
            (held.statements.keys + held.keptBeside.keys + held.foundVoid).forEach { device ->
                if (giverState.isNotActive(device) != (device in frozenNotActive)) {
                    failures += "$name, $where: $device is not active by isNotActive ${!(device in frozenNotActive)}"
                }
            }
            (held.statements.values + held.keptBeside.values).forEach { statement ->
                val byModule = receivers.notActive.filter { device ->
                    views.getOrPut(device) { PeerView(held, device) }.mayHand(statement)
                }
                // FrozenHanding.notActiveReceiversOf, with its receivers worked out once.
                val frozen = frozenNotActive.filter { FrozenHanding.mayHandNotActive(held, it, null, statement) }
                if (byModule != frozen) {
                    failures += "$name, $where: ${statement.id} is written for $byModule, frozen $frozen"
                }
                coverage.receiverSets += 1
            }
        }
    }

    /** How often each case of the rule came, by whether the giver may hand it. */
    private class Coverage {
        private val counts = sortedMapOf<String, IntArray>()

        var receiverSets = 0

        @Suppress("CyclomaticComplexMethod") // One case for each kind and each way to tell the person.
        fun count(
            held: StatementsHeld,
            peer: Id,
            recorded: Id?,
            statement: Statement,
            hands: Boolean,
        ) {
            val counting = held.statements[peer]
            val beside = held.keptBeside[peer]
            val peerCase = when {
                peer == held.device -> "peer: the giver itself"
                counting is DeviceAdd -> "peer: its deviceAdd counts"
                beside is DeviceAdd -> "peer: its deviceAdd kept beside"
                counting != null || beside != null -> "peer: its id holds a statement of another kind"
                else -> "peer: its deviceAdd is not held"
            }
            add(peerCase, hands)
            val person = FrozenHanding.personOf(held, peer, null)
            val case = when (statement) {
                is DeviceRemove -> if (statement.device == peer) "deviceRemove naming it" else "deviceRemove of another"

                is DeviceCut -> if (statement.device == peer) "deviceCut naming it" else "deviceCut of another"

                is PersonRemove -> when {
                    person != null && statement.person == person && beside is DeviceAdd && counting == null ->
                        "personRemove of its person, by a deviceAdd kept beside"

                    person != null && statement.person == person -> "personRemove of its person, by its deviceAdd"

                    person == null && recorded != null && statement.person == recorded ->
                        "personRemove of its person, by the recorded person"

                    else -> "personRemove of another person"
                }

                is Settings -> if (statement.by == held.account.host) "settings of the host" else "settings of another"

                else -> "another kind"
            }
            add(case, hands)
        }

        private fun add(
            case: String,
            hands: Boolean,
        ) {
            counts.getOrPut(case) { IntArray(2) }[if (hands) 1 else 0] += 1
        }

        private fun count(
            case: String,
            hands: Boolean,
        ): Int = counts[case]?.get(if (hands) 1 else 0) ?: 0

        fun report(): String = buildString {
            appendLine("Not-active handing over the traces: ${counts.values.sumOf { it[0] + it[1] } / 2} pairs")
            counts.forEach { (case, tally) -> appendLine("  $case: ${tally[1]} handed, ${tally[0]} not") }
            appendLine("  receiver sets compared: $receiverSets")
        }

        /** The cases the traces hold, each with the answer it gives, seen at least once. */
        fun assertCovered() {
            // A `settings` of another signer is in no history: `NotActiveHandingTest` has it.
            val handed = listOf(
                "deviceRemove naming it",
                "deviceCut naming it",
                "personRemove of its person, by its deviceAdd",
                "personRemove of its person, by a deviceAdd kept beside",
                "personRemove of its person, by the recorded person",
                "peer: the giver itself",
                "peer: its deviceAdd counts",
                "peer: its deviceAdd kept beside",
                "peer: its deviceAdd is not held",
                "peer: its id holds a statement of another kind",
            )
            assertEquals(0, count("settings of the host", hands = true), report())
            val notHanded = listOf(
                "settings of the host",
                "deviceRemove of another",
                "deviceCut of another",
                "personRemove of another person",
                "another kind",
                "peer: the giver itself",
                "peer: its deviceAdd counts",
                "peer: its deviceAdd kept beside",
                "peer: its deviceAdd is not held",
                "peer: its id holds a statement of another kind",
            )
            handed.forEach { assertTrue(count(it, hands = true) > 0, "No pair of the case '$it' handed.\n${report()}") }
            notHanded.forEach { assertTrue(count(it, hands = false) > 0, "No pair of '$it' not handed.\n${report()}") }
            assertTrue(receiverSets > 0)
        }
    }

    private companion object {
        const val FAILURES_SHOWN = 20
        const val ID_BYTES = 4
        const val LAST_MET_KINDS = 5
        const val DAY = 24L * 60 * 60 * 1000
        const val NOW = 400L * DAY
    }
}
