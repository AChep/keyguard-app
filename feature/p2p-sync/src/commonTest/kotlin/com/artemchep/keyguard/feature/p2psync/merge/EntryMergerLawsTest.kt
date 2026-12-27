package com.artemchep.keyguard.feature.p2psync.merge

import com.artemchep.keyguard.feature.p2psync.model.EntryKind
import com.artemchep.keyguard.feature.p2psync.model.SyncEntry
import com.artemchep.keyguard.feature.p2psync.testing.ForwarderBodies
import com.artemchep.keyguard.feature.p2psync.testing.RandomEdits
import com.artemchep.keyguard.feature.p2psync.testing.TestCrypto
import com.artemchep.keyguard.feature.p2psync.testing.TestGroup
import com.artemchep.keyguard.feature.p2psync.testing.nextUuid
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EntryMergerLawsTest {
    private val merger = EntryMerger

    @Test
    fun `merge is commutative associative and idempotent`() {
        histories.forEachIndexed { seed, versions ->
            val random = Random(seed)
            versions.forEach { assertEquals(it, merger.merge(it, it), "seed=$seed: idempotent") }
            repeat(SAMPLES) {
                val a = versions.random(random)
                val b = versions.random(random)
                val c = versions.random(random)
                assertEquals(merger.merge(a, b), merger.merge(b, a), "seed=$seed: commutative")
                assertEquals(
                    merger.merge(merger.merge(a, b), c),
                    merger.merge(a, merger.merge(b, c)),
                    "seed=$seed: associative",
                )
            }
        }
    }

    @Test
    fun `the merge keeps what nothing replaces`() {
        histories.forEachIndexed { seed, versions ->
            val random = Random(seed)
            repeat(SAMPLES) {
                val a = versions.random(random)
                val b = versions.random(random)
                val merged = merger.merge(a, b)
                assertEquals(a.vv.join(b.vv), merged.vv, "seed=$seed: vv")
                assertEquals(maxOf(a.stamp, b.stamp), merged.stamp, "seed=$seed: stamp")
                val versionHistories = (a.versions + b.versions).map { it.history }
                val histories = versionHistories + (a.deletes + b.deletes).map { it.history }
                val kept = merged.versions.map { it.history } + merged.deletes.map { it.history }
                kept.forEach { history ->
                    val replaced = histories.any { it != history && it.covers(history) }
                    assertFalse(replaced, "seed=$seed: kept a replaced version")
                }
                histories.filter { history -> histories.none { it != history && it.covers(history) } }
                    .forEach { assertTrue(it in kept, "seed=$seed: dropped a version nothing replaces") }
            }
        }
    }

    @Test
    fun `a single version shows its own body and a delete shows none`() {
        histories.forEachIndexed { seed, versions ->
            versions.forEach { entry ->
                when {
                    entry.versions.isEmpty() -> assertNull(entry.body, "seed=$seed")
                    entry.versions.size == 1 -> assertEquals(entry.versions.single().body, entry.body, "seed=$seed")
                }
            }
        }
    }

    @Test
    fun `merging the same versions in any order gives the same entry`() {
        histories.forEachIndexed { seed, versions ->
            val random = Random(seed)
            val expected = versions.reduce(merger::merge)
            repeat(ORDERS) {
                assertEquals(expected, versions.shuffled(random).reduce(merger::merge), "seed=$seed")
            }
        }
    }

    @Test
    fun `entries of different kinds are different entries and never merge`() {
        val entry = histories[1].last()
        val other = entry.copy(kind = EntryKind.entries.first { it != entry.knownKind }.wireName)
        assertFailsWith<IllegalArgumentException> { merger.merge(entry, other) }
    }

    private companion object {
        const val SEEDS = 25

        /** The random pairs or triples of versions a law is checked with, for each seed. */
        const val SAMPLES = 100

        /** The random orders the versions of a seed are merged in. */
        const val ORDERS = 5

        /** The [versions] of each seed. No test changes them, so they are made once for all. */
        val histories: List<List<SyncEntry>> by lazy { List(SEEDS) { seed -> versions(seed) } }

        /**
         * Every version of one entry seen while [devices] devices edit, delete and exchange it
         * at random: the reachable states the merge must handle.
         */
        fun versions(seed: Int, devices: Int = 4, steps: Int = 80): List<SyncEntry> {
            val random = Random(seed)
            val edits = RandomEdits(random)
            val group = TestGroup(TestCrypto(seed), size = devices, random = Random(seed))
            var time = 1_000_000L
            val sims = group.simDevices { time }
            val entryId = random.nextUuid()
            sims.first().edit(entryId, ForwarderBodies.forwarder("forwarder"))
            sims.drop(1).forEach { it.receive(sims.first()) }
            val seen = mutableListOf<SyncEntry>()
            repeat(steps) {
                time += random.nextLong(0, 2_000)
                val device = sims.random(random)
                val body = device.view[entryId]
                when {
                    random.nextInt(4) == 0 -> device.receive(sims.random(random))
                    body == null -> device.receive(sims.random(random))
                    random.nextInt(12) == 0 -> device.delete(entryId)
                    else -> device.edit(entryId, edits.apply(body))
                }
                device.entry(entryId)?.let { seen += it }
            }
            return seen.distinct()
        }
    }
}
