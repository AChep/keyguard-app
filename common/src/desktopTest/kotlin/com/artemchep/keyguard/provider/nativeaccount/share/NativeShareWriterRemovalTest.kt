package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceRemoveFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.lackingStatementIds
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceShower
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.nativeSnapshot
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.acct
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.sync.lockedTakingRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeShareWriterRemovalTest {
    private val host = shareableHost()
    private val family = host.hostCreate("Family")
    private val work = host.hostCreate("Work")
    private val writer = inviteGuest(host, "Writer")
    private val tablet = pairDevice(writer, "Tablet")
    private val viewer = inviteGuest(host, "Reader")
    private val grant = host.hostGrant(family, writer.person, GrantLevel.Edit)
    private val original = noteRow("Original")
    private val item = original.cipherId
    private val other = noteRow("Other")
    private val untouched = noteRow("Unrelated")

    init {
        host.hostGrant(work, writer.person, GrantLevel.Edit)
        host.hostGrant(family, viewer.person, GrantLevel.View)
        host.hostGrant(work, viewer.person, GrantLevel.View)
        host.saved(
            NativeChange.NewItem(original, family.toString()),
            NativeChange.NewItem(other, work.toString()),
            NativeChange.NewItem(untouched, family.toString()),
        )
        handOver(writer, host)
        for (device in listOf(writer, tablet, viewer)) handOver(host, device)
    }

    @AfterTest
    fun close() {
        listOf(host, writer, tablet, viewer).forEach { it.driver.close() }
    }

    private fun rename(
        name: String,
        id: String = item,
    ) = writer.saved(NativeChange.Parts(id, listOf(NativePartChange.Set("/name", text(name))))).entries.single()

    private fun SyncDevice.payload(id: Id) =
        database.nativePayloadQueries.getByEntryId(accountId, id.toByteArray()).executeAsOne()

    @Test
    fun failedRekeyRollsBackTheDecisionAndAllItsPages() {
        rename("Seen")
        rename("Elsewhere", other.cipherId)
        handOver(writer, host)
        val target = RemovalTarget.PersonRemove(writer.person)
        val signer = NativeHostSigner(testNativeCrypto, 0, removalLimit = 3650)
        val preview = host.removalPreview(target, signer)
        assertTrue(preview.rekeys)
        val before = nativeSnapshot(host.driver, host.accountId)
        val result = host.command { db, seed, now, after ->
            signer.remove(db, host.accountId, target, preview.mark, seed, now, after)
        }
        assertEquals(NativeHostAnswer.Refused(null), result)
        assertEquals(before, nativeSnapshot(host.driver, host.accountId))
        assertTrue(host.state().isActive(writer.device))
        assertTrue(host.state().countingOf<CutPage>().isEmpty())
    }

    @Test
    fun pagedRemovalWaitsWithoutShowingTheReplacedValueAndRepairsFromTheHost() {
        val changed = listOf(rename("Seen"), rename("Seen elsewhere", other.cipherId))
        handOver(writer, host)
        handOver(writer, viewer)
        val target = RemovalTarget.PersonRemove(writer.person)
        val planner = HostStatementWriter(host.primitives, 3650)
        val plan = host.locked { assertIs<Planned.Ready<RemovalPlan>>(planner.plan(host.store(), target)).plan }
        assertTrue(plan.pages.isNotEmpty())
        val signer = NativeHostSigner(testNativeCrypto, 16, removalLimit = 3650)
        val mark = host.removalPreview(target, signer).mark
        val answer = host.command { db, seed, now, after ->
            signer.remove(db, host.accountId, target, mark, seed, now, after)
        }
        val signed = assertIs<NativeHostAnswer.Signed>(answer).statements
        val removal = host.state().countingOf<PersonRemove>().single().id
        val page = host.state().countingOf<CutPage>().single().id
        assertTrue(signed.containsAll(listOf(removal, page)))
        assertEquals("Seen", host.cipher(item)?.data_?.name)
        val decision = host.locked { PublicBytes(checkNotNull(host.store().statementBytes(removal))) }
        val mail = TestMail()
        mail.put(host, writer, leftItems(host, writer))
        val letter = mail.opened(host, writer).single()
        assertEquals(listOf(decision), letter.statements)
        takeByHand(writer, host, letter)
        assertEquals(false, writer.state().isActive(writer.device))
        assertTrue(writer.state().pendingCuts.isNotEmpty())
        val bundle = Bundle(statements = listOf(decision))
        repeat(2) { takeByHand(viewer, host, bundle) }
        assertEquals(false, viewer.state().people[writer.person])
        assertEquals(setOf("PendingCut"), viewer.verdictsOf(changed))
        assertNull(viewer.cipher(item))
        assertNull(viewer.cipher(other.cipherId))
        assertEquals("Unrelated", viewer.cipher(untouched.cipherId)?.data_?.name)
        for (id in changed) assertNull(viewer.payload(id).dueSince)
        viewer.restart()
        assertNull(viewer.cipher(item))
        viewer.locked {
            val store = viewer.store()
            assertTrue(page in lackingStatementIds(store.giverState()).values.flatten())
            assertEquals(PairingFailure.BadStatements, AddDeviceShower.refusal(store.statements()))
        }
        // An active peer can repair from the mailbox independently of the session below.
        mail.put(host, viewer, leftItems(host, viewer))
        val repair = mail.opened(host, viewer)
        val evidence = host.locked { PublicBytes(checkNotNull(host.store().statementBytes(page))) }
        assertTrue(repair.any { evidence in it.statements })
        handOver(host, viewer)
        assertTrue(viewer.state().pendingCuts.isEmpty())
        assertEquals(setOf("Counts"), viewer.verdictsOf(changed))
        assertEquals("Seen", viewer.cipher(item)?.data_?.name)
        assertEquals("Seen elsewhere", viewer.cipher(other.cipherId)?.data_?.name)
        viewer.checkAgainstRebuild()
    }

    @Test
    fun partialCutRejudgesBothGrantsAndPreservesTheWritersPrivateView() {
        rename("Seen")
        handOver(writer, host)
        val excluded = listOf(rename("Later"), rename("Elsewhere", other.cipherId))
        writer.saved(NativeChange.View(item, listOf(NativePartChange.Set("/favorite", "true"))))
        handOver(writer, tablet)
        handOver(writer, viewer)
        val revision = host.read(item)
        val target = RemovalTarget.DeviceCut(writer.device)
        host.hostRemove(target)
        assertEquals(revision, host.read(item))
        for (peer in listOf(tablet, viewer)) {
            val before = peer.read(untouched.cipherId)
            assertEquals("Later", peer.cipher(item)?.data_?.name)
            handOver(host, peer)
            assertEquals(setOf("Void"), peer.verdictsOf(excluded))
            assertEquals("Seen", peer.cipher(item)?.data_?.name)
            assertEquals("Other", peer.cipher(other.cipherId)?.data_?.name)
            assertEquals(before, peer.read(untouched.cipherId))
            peer.checkAgainstRebuild()
        }
        assertEquals(true, tablet.cipher(item)?.data_?.favorite)
        assertNull(tablet.payload(excluded.first()).dueSince)
        assertNotNull(viewer.payload(excluded.first()).dueSince)
    }

    @Test
    fun onlyTheOwnersLostReportPausesErasureAndOnlyOnUncoveredGrants() {
        val old = rename("Earlier")
        val covered = rename("Work earlier", other.cipherId)
        rename("Current")
        rename("Work now", other.cipherId)
        handOver(writer, host)
        host.hostRemove(RemovalTarget.Revoke(host.grantOf(work, writer.person)))
        val kept = assertNotNull(host.payload(covered).dueSince)
        val before = host.read(item)
        // A valid deviceRemove by another person cannot mask a subsequent report by the owner.
        val basis = statementBasis(viewer.store().statements())
        val common = StatementCommon(viewer.acct, basis.by, basis.n, basis.prev)
        val fields = StatementFields(common, DeviceRemoveFields(writer.device, true))
        val bytes = Statements(viewer.primitives).write(fields, viewer.signer().key)
        val result = takeByHand(host, viewer, Bundle(statements = listOf(PublicBytes(bytes))))
        assertEquals(0, result.refused)
        assertTrue(result.statementsChanged)
        assertTrue(host.state().isActive(writer.device))
        assertNotNull(host.payload(old).dueSince)
        assertIs<NativeHostAnswer.Signed>(runBlocking { tablet.removeDevice(writer.device, lost = true) })
        handOver(tablet, host)
        assertNull(host.payload(old).dueSince)
        assertEquals(kept, host.payload(covered).dueSince)
        assertEquals(before, host.read(item))
        host.hostRemove(RemovalTarget.DeviceCut(writer.device))
        assertNotNull(host.payload(old).dueSince)
        assertEquals(kept, host.payload(covered).dueSince)
        assertEquals(before, host.read(item))
        host.checkAgainstRebuild()
    }

    @Test
    fun cutBeforeTheNamedTipWaitsForDeliveryAndUsesTheSamePlanAsAFullScan() {
        val early = rename("Early")
        handOver(writer, viewer)
        repeat(3) { rename("Change $it") }
        handOver(writer, host)
        val target = RemovalTarget.DeviceCut(writer.device)
        host.locked {
            val current = host.store()
            val scan = object : GiveQuestions by current {
                override fun wholeEnds(chain: ChainId) = null
            }
            val planner = HostStatementWriter(host.primitives)
            assertEquals(1, assertNotNull(current.wholeEnds(ChainId(writer.device, grant))).size)
            val targets = listOf(target, RemovalTarget.Revoke(grant), RemovalTarget.PersonRemove(writer.person))
            for (removal in targets) {
                val expected = assertIs<Planned.Ready<*>>(planner.plan(scan, removal)).plan
                assertEquals(expected, assertIs<Planned.Ready<*>>(planner.plan(current, removal)).plan)
            }
        }
        host.hostRemove(target)
        val before = viewer.read(untouched.cipherId)
        val bundles = handOverByHand(host, viewer).bundles
        bundles.forEach { takeByHand(viewer, host, it.copy(entries = emptyList(), payloads = emptyList())) }
        assertEquals(setOf("CannotTell"), viewer.verdictsOf(listOf(early)))
        assertEquals(before, viewer.read(untouched.cipherId))
        bundles.forEach { takeByHand(viewer, host, it) }
        assertEquals(setOf("Counts"), viewer.verdictsOf(listOf(early)))
        assertEquals("Change 2", viewer.cipher(item)?.data_?.name)
        viewer.checkAgainstRebuild()
    }

    @Test
    fun reportingAnotherHostDeviceLostSignsBothStatementsWithoutRewritingUnrelatedRows() {
        val laptop = pairDevice(host, "Laptop")
        try {
            handOver(host, laptop)
            handOver(host, viewer)
            laptop.saved(NativeChange.Parts(item, listOf(NativePartChange.Set("/name", text("Seen")))))
            handOver(laptop, host)
            handOver(laptop, viewer)
            laptop.saved(NativeChange.Parts(item, listOf(NativePartChange.Set("/name", text("Late")))))
            handOver(laptop, viewer)
            val hostRevision = host.read(item)
            val viewerRevision = viewer.read(untouched.cipherId)
            val mark = host.lostPreview(laptop.device).mark
            val signed = runBlocking {
                host.commandNow { db, seed, now, after ->
                    reportLost(db, host.accountId, laptop.device, mark, seed, now, after)
                }
            }
            assertEquals(2, assertIs<NativeHostAnswer.Signed>(signed).statements.size)
            assertEquals(hostRevision, host.read(item))
            assertEquals("Late", viewer.cipher(item)?.data_?.name)
            handOver(host, viewer)
            assertEquals("Seen", viewer.cipher(item)?.data_?.name)
            assertEquals(viewerRevision, viewer.read(untouched.cipherId))
            host.checkAgainstRebuild()
            viewer.checkAgainstRebuild()
        } finally {
            laptop.driver.close()
        }
    }

    @Test
    fun anEarlierKeptCopyStaysFixedWhileALiveCollectionLosesTheSameWritersEdit() {
        rename("Kept")
        rename("Later", other.cipherId)
        handOver(writer, viewer)
        host.hostRemove(RemovalTarget.Revoke(host.grantOf(family, viewer.person)))
        handOver(host, viewer)
        val kept = assertNotNull(viewer.keptRowOf(family, item))
        assertEquals("Kept", kept.name)
        assertEquals("Later", viewer.cipher(other.cipherId)?.data_?.name)
        host.hostRemove(RemovalTarget.DeviceCut(writer.device))
        handOver(host, viewer)
        assertEquals(kept, viewer.keptRowOf(family, item))
        assertEquals("Other", viewer.cipher(other.cipherId)?.data_?.name)
        viewer.checkAgainstRebuild()
    }

    @Test
    fun cancellingAfterTheVerdictChangeRollsBackTheCutAndAllowsRetry() {
        val late = rename("Unsynced")
        handOver(writer, viewer)
        val cut = host.hostRemove(RemovalTarget.DeviceCut(writer.device))
        val arrivals = NativeArrivals(viewer.primitives)
        val statement = PublicBytes(assertNotNull(host.store().statementBytes(cut)))
        val bundle = arrivals.read(Bundle(statements = listOf(statement)))
        val before = nativeSnapshot(viewer.driver, viewer.accountId)
        val revision = viewer.read(item)
        assertFailsWith<CancellationException> {
            viewer.lockedTakingRemovals { database, removals ->
                arrivals.takeIn(database, viewer.accountId, host.device, bundle, emptySet(), viewer.now, removals) {
                    if ("Void" in viewer.verdictsOf(listOf(late))) throw CancellationException()
                }
            }
        }
        assertNull(viewer.store().statementBytes(cut))
        assertEquals(before, nativeSnapshot(viewer.driver, viewer.accountId))
        assertEquals(revision, viewer.read(item))
        handOver(host, viewer)
        assertEquals("Original", viewer.cipher(item)?.data_?.name)
        viewer.checkAgainstRebuild()
    }
}
