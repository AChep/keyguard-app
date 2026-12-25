package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.MAILBOX_SIGNED_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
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
 * Over every history the model wrote (as [NotActiveHandingTraceTest] replays them): after each
 * event that changed what a device holds of the statements, that device as the giver, and as the
 * receiver every device of the history that is not active to it, the giver itself, an id that
 * holds a statement of another kind and an id nobody holds, with no recorded person, the one the
 * history gives, and another. [owedNotActive], which reads the giver state's indexes, must owe
 * what [owedByEnds] owes for no ends shown and no entry, the same ids in the same order.
 *
 * [letterItems] must fit the removals into one item in that order. Try small removals, then
 * removals of half an item where only one fits. A missing or oversized first removal must not
 * keep any later removal out.
 *
 * And [isMailboxActiveReceiver] must answer, of each of those devices and of every active one,
 * whether [mailboxActiveReceivers] chooses it: the check a leave makes before each add.
 */
class NotActiveLetterTraceTest {
    @Test
    fun `every history owes a device that is not active by its indexes what a scan owes it`() {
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
                check("event $event, device $handle", held)
            }
        }

        private fun check(
            where: String,
            holdings: Holdings,
        ) {
            if (failures.size >= FAILURES_SHOWN) return
            // No header is read for a device that is not active: no entry is owed to it.
            val questions = MemoryGiveQuestions(holdings, emptyMap())
            val giverState = questions.giverState()
            val held = giverState.statements
            val people = universe.values.filterIsInstance<PersonAdd>().map { it.id } + held.account.host
            val otherKinds = held.statements.values.filter { it !is DeviceAdd }.map { it.id }.sorted().take(2)
            val peers = (
                universe.values.filterIsInstance<DeviceAdd>().map { it.id } +
                    listOfNotNull(held.device) + otherKinds + nobody
                ).distinct()
            peers.forEach { peer ->
                if (PeerView(giverState, peer).isActive) return@forEach
                val inHistory = (universe[peer] as? DeviceAdd)?.by
                listOf(null, inHistory, people.firstOrNull { it != inHistory }).distinct().forEach { person ->
                    val byIndex = owedNotActive(giverState, peer, person)
                    val scanned = owedByEnds(questions, peer, Ends.None, 0, Int.MAX_VALUE, person, giverState)
                    if (Owed(statements = byIndex, entries = emptyList()) != scanned) {
                        failures += "$name, $where: owed to $peer (recorded $person): $byIndex, scanned $scanned"
                    }
                    seen.count(held, byIndex)
                    checkLetter(where, giverState, questions, peer, person, byIndex)
                }
            }
            val lastMet = { device: Id ->
                device.hashCode().mod(LAST_MET_KINDS).takeIf { it > 0 }?.let { NOW - it * DAY }
            }
            val chosen = mailboxActiveReceivers(giverState, lastMet, NOW).toSet()
            peers.forEach { peer ->
                val one = isMailboxActiveReceiver(giverState, peer, lastMet, NOW)
                if (one != peer in chosen) {
                    failures += "$name, $where: $peer chosen alone $one, among all ${peer in chosen}"
                }
                if (one) seen.chosen += 1
            }
        }

        private fun checkLetter(
            where: String,
            giverState: GiverState,
            questions: GiveQuestions,
            peer: Id,
            person: Id?,
            removals: List<Id>,
        ) {
            val cases = listOfNotNull(
                SizedBytes(emptySet(), 0) to removals,
                SizedBytes(removals.toSet(), MAILBOX_SIGNED_LIMIT / 2) to removals.take(1),
                removals.firstOrNull()?.let { SizedBytes(emptySet(), 0, gone = setOf(it)) to removals.drop(1) },
                removals.firstOrNull()?.let { SizedBytes(setOf(it), MAILBOX_SIGNED_LIMIT) to removals.drop(1) },
            )
            cases.forEach { (bytes, expected) ->
                val letter = letterItems(questions, bytes, peer, person, giverState)
                val item = letter.items.singleOrNull()
                val ok = if (giverState.statements.device == null) {
                    // A giver with no device of its own leaves nothing.
                    letter.items.isEmpty() && letter.notLeft == removals
                } else {
                    letter.items.size <= 1 && item?.statements.orEmpty() == expected &&
                        letter.notLeft == removals.filter { it !in expected } && letter.bySession.isEmpty() &&
                        item?.bundle?.statements == item?.statements?.map(bytes::statement)
                }
                if (!ok) {
                    failures += "$name, $where: the letter to $peer (recorded $person, $bytes): $letter"
                }
            }
            if (removals.size > 1) seen.lettersCut += 1
        }
    }

    /** Statements of a test's size, but each of [sized] [size] bytes long, and those of [gone] no longer held. */
    private class SizedBytes(
        private val sized: Set<Id>,
        private val size: Int,
        private val gone: Set<Id> = emptySet(),
    ) : ObjectBytes {
        override fun statement(id: Id): PublicBytes? = when (id) {
            in gone -> null
            in sized -> PublicBytes(ByteArray(size))
            else -> PublicBytes(id.toByteArray() + 1)
        }

        override fun header(id: Id): PublicBytes? = null

        override fun payload(id: Id): PublicBytes? = null

        override fun toString(): String = "${sized.size} of $size bytes, ${gone.size} gone"
    }

    /** How often a comparison held something to compare. */
    private class Seen {
        var owing = 0
        var chosen = 0

        /** The letters checked that owed more than one removal. */
        var lettersCut = 0

        /** The statements owed to some device that is not active, by kind. */
        val owed = sortedMapOf<String, Int>()

        fun count(
            held: StatementsHeld,
            owedNow: List<Id>,
        ) {
            if (owedNow.isNotEmpty()) owing += 1
            owedNow.forEach { id ->
                val kind = held.statements[id]?.let { it::class.simpleName }.orEmpty()
                owed.merge(kind, 1, Int::plus)
            }
        }

        fun report(): String = "Owed to devices that are not active over the traces: $owing with statements, " +
            "owed by kind $owed; $chosen devices chosen alone; " +
            "$lettersCut of more than one removal"

        fun assertSeen() {
            assertTrue(owing > 0, report())
            assertTrue(chosen > 0, report())
            assertTrue(lettersCut > 0, report())
            assertEquals(setOf("DeviceRemove", "DeviceCut", "PersonRemove"), owed.keys, report())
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
