package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

class NativePrivateSyncTest {
    @Test
    fun `a cut covering every held edit of a lost writer leaves all rows and timers alone`() {
        val driver = CountingDriver(openDriver())
        val a = firstDevice(driver = driver)
        val b = pairDevice(a, "B")
        val items = List(40) { noteRow("From B $it") }
        b.saved(*items.map { NativeChange.NewItem(it) }.toTypedArray())
        handOver(b, a)
        val revisions = items.map { a.read(it.cipherId) }
        a.checkCutPlan(b.device)
        val preview = a.lostPreview(b.device)
        val writes = driver.cipherRevisionUpdates + driver.cipherUpdates
        val reads = driver.rebuildItemReads
        val answer = runBlocking {
            a.commandNow { db, seed, now, after ->
                reportLost(db, a.accountId, b.device, preview.mark, seed, now, after)
            }
        }
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(answer).statements.size)
        assertEquals(reads, driver.rebuildItemReads)
        assertEquals(writes, driver.cipherRevisionUpdates + driver.cipherUpdates)
        assertEquals(revisions, items.map { a.read(it.cipherId) })
        a.checkAgainstRebuild()
    }

    @Test
    fun `a lost report pauses replacement erasure until a later cut without rewriting the login`() {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val item = noteRow("One")
        a.saved(NativeChange.NewItem(item))
        val old = a.rename(item.cipherId, "Two").single()
        handOver(a, b)
        b.rename(item.cipherId, "Three")
        handOver(b, a)
        val revision = a.read(item.cipherId)
        fun due() = a.locked { db ->
            db.nativePayloadQueries.getByEntryId(a.accountId, old.toByteArray()).executeAsOne().dueSince
        }
        val first = assertNotNull(due())
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(b.device, lost = true) })
        assertNull(due())
        assertEquals(revision, a.read(item.cipherId))
        a.now += 32.days
        assertTrue(old !in a.clockPass(a.now))
        a.hostRemove(RemovalTarget.DeviceCut(b.device))
        assertTrue(assertNotNull(due()) > first)
        assertEquals(revision, a.read(item.cipherId))
        a.checkAgainstRebuild()
    }

    private fun SyncDevice.rename(
        id: String,
        name: String,
    ) = saved(NativeChange.Parts(id, listOf(NativePartChange.Set("/name", text(name))))).entries

    private fun SyncDevice.checkCutPlan(writer: Id) = locked {
        val current = store()
        val scan = object : GiveQuestions by current {
            override fun wholeEnds(chain: ChainId) = null
        }
        val signer = HostStatementWriter(primitives)
        val target = RemovalTarget.DeviceCut(writer)
        val expected = assertIs<Planned.Ready<*>>(signer.plan(scan, target)).plan
        val actual = assertIs<Planned.Ready<*>>(signer.plan(current, target)).plan
        assertEquals(expected, actual)
    }

    @Test
    fun `a private cut names the same ends after a restore and falls back on a wide fork`() {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val item = noteRow("Before the restore")
        val common = b.saved(NativeChange.NewItem(item)).entries.single()
        val auth = Id.parseHex(assertNotNull(b.cipher(item.cipherId)).data_.collectionIds.single())
        val chain = ChainId(b.device, auth)
        val tips = mutableSetOf<Id>()
        repeat(5) { branch ->
            b.locked { db ->
                db.nativeChainTipQueries.upsert(common.toByteArray(), b.accountId, auth.toByteArray())
            }
            tips += b.saved(NativeChange.NewItem(noteRow("Branch $branch"))).entries.single()
            handOver(b, a)
            val ends = a.locked { a.store().wholeEnds(chain) }
            if (tips.size <= 4) {
                assertEquals(tips, assertNotNull(ends).map { it.header.id }.toSet())
            } else {
                assertNull(ends)
            }
            a.checkCutPlan(b.device)
        }
    }

    @Test
    fun `a partial cut restores another writer's value and preserves the cut device's private view`() {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val item = noteRow("From A")
        val inside = noteRow("From B")
        a.saved(NativeChange.NewItem(item))
        b.saved(NativeChange.NewItem(inside))
        settle(listOf(a, b, c))
        val untouched = c.read(inside.cipherId)
        val excluded = b.rename(item.cipherId, "From B after the cut")
        b.saved(NativeChange.View(item.cipherId, listOf(NativePartChange.Set("/favorite", "true"))))
        handOver(b, c)
        assertEquals("From B after the cut", c.cipher(item.cipherId)?.data_?.name)

        a.hostRemove(RemovalTarget.DeviceCut(b.device))
        handOver(a, c)
        assertEquals(setOf("Void"), c.verdictsOf(excluded))
        // A later cut still names the whole tip even though the first cut excluded it.
        c.checkCutPlan(b.device)
        assertEquals("From A", c.cipher(item.cipherId)?.data_?.name)
        assertEquals(true, c.cipher(item.cipherId)?.data_?.favorite)
        assertEquals(untouched, c.read(inside.cipherId))
        c.checkAgainstRebuild()
    }

    @Test
    fun `a cut arriving before its named tip waits for the missing header`() {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val item = noteRow("Earlier")
        val prefix = b.saved(NativeChange.NewItem(item)).entries
        settle(listOf(a, b, c))
        // Distance three from the tip lies between two explicitly named predecessors.
        b.rename(item.cipherId, "Second")
        b.rename(item.cipherId, "Third")
        b.rename(item.cipherId, "Later")
        handOver(b, a)
        a.hostRemove(RemovalTarget.DeviceCut(b.device))
        val delivery = handOverByHand(a, c)
        delivery.bundles.forEach { bundle ->
            takeByHand(c, a, bundle.copy(entries = emptyList(), payloads = emptyList()))
        }
        assertEquals(setOf("CannotTell"), c.verdictsOf(prefix))
        delivery.bundles.forEach { takeByHand(c, a, it) }
        assertEquals(setOf("Counts"), c.verdictsOf(prefix))
        assertEquals("Later", c.cipher(item.cipherId)?.data_?.name)
        c.checkAgainstRebuild()
    }

    @Test
    fun `a survivor with no entries from the lost device keeps unrelated revisions and enforces a late cut`() {
        val driver = CountingDriver(openDriver())
        val a = firstDevice(driver = driver)
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val kept = noteRow("Visible")
        a.saved(NativeChange.NewItem(kept))
        settle(listOf(a, b, c))
        val late = noteRow("Only B and C know")
        val excluded = b.saved(NativeChange.NewItem(late)).entries
        handOver(b, c)
        assertNotNull(c.cipher(late.cipherId))
        val elsewhere = c.read(kept.cipherId)
        val revision = a.read(kept.cipherId)
        val preview = a.lostPreview(b.device)
        val writes = driver.cipherRevisionUpdates + driver.cipherUpdates
        val answer = runBlocking {
            a.commandNow { db, seed, now, after ->
                reportLost(db, a.accountId, b.device, preview.mark, seed, now, after)
            }
        }
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(answer).statements.size)
        assertEquals(writes, driver.cipherRevisionUpdates + driver.cipherUpdates)
        assertEquals(revision, a.read(kept.cipherId))
        a.checkAgainstRebuild()

        // A refuses the late header outside the cut. C already holds that
        // header when the removal arrives, so it keeps it and marks it void.
        val relay = handOverByHand(c, a)
        assertTrue(relay.planned.containsAll(excluded))
        relay.bundles.forEach { takeByHand(a, c, it) }
        handOver(a, c)
        assertTrue(a.verdictsOf(excluded).isEmpty())
        assertEquals(setOf("Void"), c.verdictsOf(excluded))
        assertEquals(elsewhere, c.read(kept.cipherId))
        for (survivor in listOf(a, c)) {
            assertNull(survivor.cipher(late.cipherId))
            assertEquals(0, survivor.copyCount())
            survivor.checkAgainstRebuild()
        }
        byMailbox(a, b)
        assertEquals(1, b.copyCount())
        assertNull(b.cipher(kept.cipherId))
    }

    @Test
    fun `a private session reuses only its current local ends and a small edit costs bounded reads`() {
        val driver = CountingDriver(openDriver())
        val a = firstDevice(driver = driver)
        val b = pairDevice(a, "B")
        a.saved(*Array(96) { NativeChange.NewItem(noteRow("Note $it")) })
        handOver(a, b)
        val giving = NativeHanding(a.primitives)
        val remote = b.locked { assertNotNull(giving.view(it, b.accountId, a.device, b.now)).ends }
        driver.endReads = 0
        val before = driver.headers
        val local = a.locked { assertNotNull(giving.viewAt(it, a.accountId, b.device, a.now)) }
        assertTrue(driver.headers - before < 16)
        assertEquals(1, driver.endReads)
        fun rows() = a.locked {
            assertNotNull(
                giving.plan(it, a.accountId, b.device, remote, emptySet(), PeerHas(), previous = local),
            ).plan.rows
        }
        val after = driver.headers
        assertTrue(rows().isEmpty())
        // Planning still checks that the peer's one tip may be handed to it.
        // The current local ends need no second query.
        assertTrue(driver.headers - after <= 1)
        assertEquals(1, driver.endReads)
        val saved = a.saved(NativeChange.NewItem(noteRow("Next")))
        driver.endReads = 0
        val changed = driver.headers
        assertEquals(saved.entries.toSet(), rows().toSet())
        assertTrue(driver.headers - changed < 16)
        assertEquals(1, driver.endReads)
    }

    @Test
    fun `one more purge crosses a real session once with no old statements in either direction`() {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val items = List(5) { noteRow("Note $it") }
        a.saved(*items.map { NativeChange.NewItem(it) }.toTypedArray())
        fun purge(index: Int) = assertIs<NativeHostAnswer.Signed>(
            a.purge(listOf(a.read(items[index].cipherId))),
        ).statements.single()
        repeat(items.lastIndex) { purge(it) }
        settle(listOf(a, b))
        a.givenMessages.clear()
        b.givenMessages.clear()
        val extra = purge(items.lastIndex)
        settle(listOf(a, b))
        fun SyncDevice.sent() = givenMessages.map { it.second }.filterIsInstance<SessionMessage.BundlePart>()
            .flatMap { statementsIn(it.bundle) }
        assertEquals(listOf(extra), a.sent())
        assertTrue(b.sent().isEmpty())
        assertNull(b.cipher(items.last().cipherId))
    }
}
