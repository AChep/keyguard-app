package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.REMOVAL_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.SignedRemoval
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalMark
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalOutcome
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSigned
import com.artemchep.keyguard.provider.nativeaccount.host.mark
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.keptPeers
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The host's commands of removal: `revoke`, `personRemove` and `deviceCut`, each with the
 * app password and the mark of the preview the host saw, and a device of the host's own reported
 * lost. What each must leave true, on the cast of a host with two devices and three guests with
 * four. Which sessions a removal closes, and that it returns only once their writers ended, is
 * in [NativeShareRemovalTest] and [NativeStatementRuleTest], whose removals go through the same
 * command; a pairing of the removed person under way, in `NativeInvitedGuardTest`.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each thing a removal must leave true, and what they share.
class NativeRemovalCommandTest {
    @Test
    fun `after a revoke of Ann's grant on Family, what is written there is sealed away from her, and she reads Work`() {
        val cast = cast()
        cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.View)
        settleRecorded(cast.devices)
        val inside = cast.a1.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries
        settleRecorded(listOf(cast.h1, cast.a1))
        // Written while the host's device does not hear of it; Ben's device takes it.
        val outside = cast.a1.saved(NativeChange.NewItem(noteRow("Outside"), cast.family.toString())).entries
        settleRecorded(listOf(cast.a1, cast.b1))
        val target = RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann))

        val preview = cast.h1.removalPreview(target)
        assertEquals(listOf(cast.family), preview.mayKeep)
        assertEquals(mapOf(cast.family to listOf(cast.host, cast.ben).sorted()), preview.readersAfter)
        assertEquals(listOf(cast.a1.device, cast.a2.device).sorted(), preview.devices.map { it.device })
        val fromA1 = preview.devices.single { it.device == cast.a1.device }
        assertTrue(fromA1.newest in inside, "$fromA1")
        assertNotNull(fromA1.arrivedAt)
        assertNull(preview.devices.single { it.device == cast.a2.device }.newest)
        assertEquals(emptyList(), preview.notReceived)
        assertFalse(preview.rekeys)
        assertFalse(preview.enrolsAnother)

        val answer = cast.h1.command { db, seed, now, after ->
            remove(db, cast.h1.accountId, target, preview.mark, seed, now, after)
        }
        assertIs<NativeHostAnswer.Signed>(answer)
        // Everyone but Ann's devices holds the revoke before anyone meets hers.
        listOf(cast.h2, cast.b1, cast.c1).forEach { handOver(cast.h1, it) }
        val wire = Wire()
        settleRecorded(cast.devices, wire)
        // Every reader that writes to Family afterwards: the host's two devices; Ben views.
        val written = listOf(cast.h1, cast.h2).map { device ->
            noteRow("${device.name} after").also { device.saved(NativeChange.NewItem(it, cast.family.toString())) }
        }
        val work = noteRow("Work after")
        cast.h1.saved(NativeChange.NewItem(work, cast.work.toString()))
        settleRecorded(cast.devices, wire)

        val entries = written.flatMap { row -> cast.h1.entriesOfCipher(row.cipherId) }
        val gens = cast.h1.gensOf(entries)
        assertTrue(gens.isNotEmpty())
        val newSecrets = gens.map { gen -> checkNotNull(cast.h1.keySecretOf(cast.family, gen)) }
        listOf(cast.a1, cast.a2).forEach { device ->
            assertTrue(gens.none { it in device.keyIds() }, "$device holds the key written under.")
            val held = device.keySecrets()
            assertTrue(newSecrets.none { new -> held.any { it.contentEquals(new) } }, "$device holds its secret.")
            written.forEach { assertNull(device.cipher(it.cipherId)) }
            // Still a person of the account, who reads what else she is granted.
            assertNotNull(device.cipher(work.cipherId), "$device does not read Work.")
        }
        assertTrue(cast.b1.keyIds().containsAll(gens))
        written.forEach { assertNotNull(cast.b1.cipher(it.cipherId)) }
        assertEquals(true, cast.h1.state().people[cast.ann])
        Wire().also { only -> only.given += wire.given.filter { it.from != cast.a1 && it.from != cast.a2 } }
            .assertNothingOf(cast.h1.factsOf(cast.family), listOf(cast.a1, cast.a2))

        // Her entries inside the cut-off count everywhere, those outside are void wherever it is held.
        cast.devices.filter { it.person != cast.cy }.forEach { device ->
            val counts = device.verdictsOf(inside)
            assertTrue(counts == setOf("Counts") || (device === cast.a2 && counts.isEmpty()), "$device: $counts")
            val held = device.verdictsOf(outside)
            assertTrue(held.isEmpty() || held == setOf("Void"), "$device: the entry outside is $held.")
        }
        assertEquals(setOf("Void"), cast.b1.verdictsOf(outside))
        assertEquals(setOf("Void"), cast.a1.verdictsOf(outside))
    }

    @Test
    fun `after a personRemove of Cy, Work has a new key, and Cy's device is handed nothing and kept by nobody`() {
        val cast = cast()
        settleRecorded(cast.devices)
        cast.c1.saved(NativeChange.NewItem(noteRow("Cy's work"), cast.work.toString()))
        settleRecorded(cast.devices)
        val before = cast.h1.storedKeys()
        val target = RemovalTarget.PersonRemove(cast.cy)

        val preview = cast.h1.removalPreview(target)
        assertEquals(listOf(cast.work), preview.mayKeep)
        assertEquals(listOf(cast.c1.device), preview.devices.map { it.device })
        assertNotNull(preview.devices.single().newest)
        assertFalse(preview.enrolsAnother)

        val answer = cast.h1.command { db, seed, now, after ->
            remove(db, cast.h1.accountId, target, preview.mark, seed, now, after)
        }
        val removal = assertIs<NativeHostAnswer.Signed>(answer).statements.firstOrNull()
        listOf(cast.h2, cast.a1, cast.a2, cast.b1).forEach { handOver(cast.h1, it) }
        val wire = Wire()
        val ends = settleRecorded(cast.devices, wire)

        // Every collection Cy read has a new key, and what is written there goes under it.
        val newWork = cast.h1.storedKeys().filter { it.collection == cast.work } - before
        assertTrue(newWork.isNotEmpty(), "Work has no new key.")
        val row = noteRow("Work after")
        cast.h1.saved(NativeChange.NewItem(row, cast.work.toString()))
        val gens = cast.h1.gensOf(cast.h1.entriesOfCipher(row.cipherId))
        assertEquals(newWork.map { it.key.toString().uppercase() }.toSet(), gens)
        assertTrue(gens.none { it in cast.c1.keyIds() })

        // In a session Cy's device is handed nothing but its removal.
        val toCy = wire.toward(listOf(cast.c1)).filter { it.from != cast.c1 }
        toCy.mapNotNull { (it.message as? SessionMessage.BundlePart)?.bundle }.forEach { bundle ->
            assertTrue(bundle.entries.isEmpty() && bundle.payloads.isEmpty() && bundle.names.isEmpty(), "$bundle")
            assertTrue(bundle.ends.isEmpty)
            val ids = bundle.statements.mapTo(HashSet()) { statementId(cast.h1, it.toByteArray()) }
            assertTrue(ids.isEmpty() || ids == setOf(removal), "Cy's device was handed $ids.")
        }
        // No device keeps a room with it, so none dials it, and every session with it ends as removed.
        listOf(cast.h1, cast.h2, cast.a1, cast.a2, cast.b1).forEach { device ->
            val kept = device.locked { keptPeers(it, device.store(), device.now) }
            assertTrue(cast.c1.device !in kept, "$device keeps a room with Cy's device.")
        }
        val removed = NativeSessionEnd.Closed(CloseWhy.Removed)
        val withC1 = ends.last().filterKeys { it.endsWith(">${cast.c1.name}") }
        assertTrue(withC1.isNotEmpty() && withC1.values.all { it == removed }, "$withC1")
    }

    @Test
    fun `after a deviceCut of one of Ann's two devices, the other goes on, the cut one stops, she can enrol one`() {
        val cast = cast()
        cutOneOfTwo(cast, cut = cast.a2, other = cast.a1, keeps = listOf(cast.family))
    }

    @Test
    fun `after the host cuts one of their devices from another, the other goes on, and the host can enrol another`() {
        val cast = cast()
        cutOneOfTwo(cast, cut = cast.h2, other = cast.h1, keeps = listOf(cast.family, cast.work).sorted())
    }

    /**
     * [cut], a device that wrote to Family inside the cut-off and outside it, is cut by the host's
     * first device: [other], of the same person, reads and writes on; nothing more reaches [cut];
     * what it wrote outside is void; and the person's key enrols a new device.
     */
    private fun cutOneOfTwo(
        cast: Cast,
        cut: SyncDevice,
        other: SyncDevice,
        keeps: List<Id>,
    ) {
        settleRecorded(cast.devices)
        val inside = cut.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries
        settleRecorded(listOf(cast.h1, cut))
        val outside = cut.saved(NativeChange.NewItem(noteRow("Outside"), cast.family.toString())).entries
        settleRecorded(listOf(cut, cast.b1))
        val target = RemovalTarget.DeviceCut(cut.device)

        val preview = cast.h1.removalPreview(target)
        assertEquals(listOf(cut.device), preview.devices.map { it.device })
        assertTrue(preview.devices.single().newest in inside, "${preview.devices}")
        assertEquals(keeps, preview.mayKeep)
        assertTrue(preview.enrolsAnother, "The app must say that the person key enrols another device.")
        assertFalse(preview.rekeys)

        val answer = cast.h1.command { db, seed, now, after ->
            remove(db, cast.h1.accountId, target, preview.mark, seed, now, after)
        }
        assertEquals(1, assertIs<NativeHostAnswer.Signed>(answer).statements.size, "A device removal makes no key.")
        cast.devices.filter { it !== cut && it !== cast.h1 }.forEach { handOver(cast.h1, it) }
        val wire = Wire()
        settleRecorded(cast.devices, wire)

        // The other device reads and writes on.
        val fromOther = noteRow("From the other")
        other.saved(NativeChange.NewItem(fromOther, cast.family.toString()))
        val fromHost = noteRow("From the host's first device")
        cast.h1.saved(NativeChange.NewItem(fromHost, cast.family.toString()))
        val ends = settleRecorded(cast.devices, wire)
        listOf(cast.h1, cast.b1, other).forEach { device ->
            assertNotNull(device.cipher(fromOther.cipherId), "$device lacks what the other device wrote.")
            assertNotNull(device.cipher(fromHost.cipherId), "$device lacks what the host wrote.")
        }
        // The cut device stops: nothing more reaches it, and every session with it ends as removed.
        assertNull(cut.cipher(fromOther.cipherId))
        assertNull(cut.cipher(fromHost.cipherId))
        Wire().also { only -> only.given += wire.given.filter { it.from != cut } }
            .assertNothingOf(cast.h1.factsOf(cast.family), listOf(cut))
        val removed = NativeSessionEnd.Closed(CloseWhy.Removed)
        val withCut = ends.last().filterKeys { it.endsWith(">${cut.name}") }
        assertTrue(withCut.isNotEmpty() && withCut.values.all { it == removed }, "$withCut")
        assertEquals(false, cast.h1.state().devices[cut.device]?.active)
        // What it wrote inside counts, and outside is void, wherever the cut is held.
        listOf(cast.h1, cast.b1, other).forEach { device ->
            assertEquals(setOf("Counts"), device.verdictsOf(inside), "$device: inside")
            val held = device.verdictsOf(outside)
            assertTrue(held.isEmpty() || held == setOf("Void"), "$device: the entry outside is $held.")
        }
        assertEquals(setOf("Void"), cast.b1.verdictsOf(outside))

        // The person key still enrols a device.
        val third = pairDevice(other, "${other.name}3")
        settleRecorded(listOf(other, third, cast.h1))
        assertEquals(true, cast.h1.state().devices[third.device]?.active)
    }

    @Test
    fun `the preview lists a change inside the cut-off whose value never arrived`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val saved = cast.a1.saved(NativeChange.NewItem(noteRow("Kept back"), cast.family.toString())).entries
        // The host's device takes the headers, and none of the values.
        handOverByHand(cast.a1, cast.h1).bundles.forEach { bundle ->
            val headers = bundle.copy(entries = bundle.entries.map { it.copy(payload = null) }, payloads = emptyList())
            takeByHand(cast.h1, cast.a1, headers)
        }
        assertTrue(cast.h1.holdsAll(saved))
        val preview = cast.h1.removalPreview(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        assertEquals(saved.sorted(), preview.notReceived.map { it.entry }.sorted())
        assertTrue(preview.notReceived.all { it.device == cast.a1.device && it.collection == cast.family })
        assertTrue(preview.devices.single { it.device == cast.a1.device }.newest in saved)
    }

    @Test
    fun `a wrong app password signs nothing and stores nothing`() {
        val cast = cast(passwordHost(PASSWORD))
        settleRecorded(cast.devices)
        val grant = cast.h1.grantOf(cast.family, cast.ann)
        val revoke = cast.h1.removalPreview(RemovalTarget.Revoke(grant))
        val cut = cast.h1.removalPreview(RemovalTarget.DeviceCut(cast.h2.device))
        val before = cast.h1.held()
        val host = cast.h1.host()
        runBlocking {
            assertEquals(
                NativeHostAnswer.WrongPassword,
                host.revoke(cast.h1.accountId, grant, revoke.mark, "wrong").bind(),
            )
            assertEquals(
                NativeHostAnswer.WrongPassword,
                host.reportLost(cast.h1.accountId, cast.h2.device, cut.mark, "wrong").bind(),
            )
        }
        assertEquals(before, cast.h1.held())
        // The right one signs.
        val signed = runBlocking { host.revoke(cast.h1.accountId, grant, revoke.mark, PASSWORD).bind() }
        assertIs<NativeHostAnswer.Signed>(signed)
        assertNotEquals(before, cast.h1.held())
    }

    @Test
    fun `a plan that changed between the preview and the command signs nothing`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val target = RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann))
        val seen = cast.h1.removalPreview(target)
        // An entry of Ann's arrives in between.
        cast.a1.saved(NativeChange.NewItem(noteRow("In between"), cast.family.toString()))
        handOver(cast.a1, cast.h1)
        val before = cast.h1.held()
        val crypto = RecordingCrypto()
        val signer = NativeHostSigner(crypto)
        val answer = cast.h1.command { db, seed, now, after ->
            signer.remove(db, cast.h1.accountId, target, seen.mark, seed, now, after)
        }
        assertEquals(NativeHostAnswer.PlanChanged, answer)
        assertEquals(before, cast.h1.held())
        // Checked before anything was signed: no key was drawn for it, nor anything sealed.
        assertEquals(0, crypto.drawn.size, "The writer signed before the plan was checked.")
        val again = cast.h1.removalPreview(target)
        assertNotEquals(seen.mark, again.mark)
        val signed = cast.h1.command { db, seed, now, after ->
            signer.remove(db, cast.h1.accountId, target, again.mark, seed, now, after)
        }
        assertIs<NativeHostAnswer.Signed>(signed)
        assertTrue(crypto.newKey().all { it == 0.toByte() }, "The new key was not wiped.")
    }

    @Test
    fun `a new predecessor alone leaves the confirmed removal valid`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val target = RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann))
        val seen = cast.h1.removalPreview(target)
        val before = cast.h1.planOf(target)
        val outcome = NativeRemovalOutcome(seen.readersAfter, seen.mayKeep, seen.rekeys)
        assertEquals(seen.mark, before.copy(size = before.size + 1).mark(outcome))
        cast.h1.hostCreate("Unrelated")
        val current = cast.h1.planOf(target)
        assertNotEquals(before.prev, current.prev)
        assertEquals(before.copy(prev = current.prev, size = current.size), current)
        assertEquals(seen.mark, cast.h1.removalPreview(target).mark)
        val answer = cast.h1.command { db, seed, now, after ->
            remove(db, cast.h1.accountId, target, seen.mark, seed, now, after)
        }
        assertIs<NativeHostAnswer.Signed>(answer)
    }

    @Test
    fun `reaching the bound of rekey statements rolls everything back, the removal too`() {
        val cast = cast()
        settleRecorded(cast.devices)
        // The host's device stores a secret of Family's key that is not the key's: no rekey can
        // seal it, so the module asks for one after every rekey. Cy, granted Family after, lacks it.
        cast.h1.spoilKeysOf(cast.family)
        cast.h1.hostGrant(cast.family, cast.cy, GrantLevel.View)
        val target = RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann))
        // A bound of one: the first rekey, which seals the revoke's new key to Ben and Cy, is
        // signed and taken; the module asks for a second, past the bound.
        val signer = cast.h1.signerLeavingKeyboxes(target, rekeyLimit = 1)
        val preview = cast.h1.removalPreview(target, signer)
        assertTrue(preview.rekeys)
        val before = cast.h1.held()
        val answer = cast.h1.command { db, seed, now, after ->
            signer.remove(db, cast.h1.accountId, target, preview.mark, seed, now, after)
        }
        assertEquals(NativeHostAnswer.Refused(null), answer)
        assertEquals(before, cast.h1.held())
        assertTrue(target.grant !in cast.h1.state().revoked)
        // With a bound of two, the same command signs the removal and that one rekey: the second
        // the module asks for finds nothing it can seal.
        val two = cast.h1.signerLeavingKeyboxes(target, rekeyLimit = 2)
        val signed = cast.h1.command { db, seed, now, after ->
            two.remove(db, cast.h1.accountId, target, preview.mark, seed, now, after)
        }
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(signed).statements.size, "$signed")
    }

    @Test
    fun `a removal whose keyboxes do not all fit is followed by its rekeys, and every reader that stays has the key`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val target = RemovalTarget.PersonRemove(cast.cy)
        val signer = cast.h1.signerLeavingKeyboxes(target, rekeyLimit = REKEYS)
        val preview = cast.h1.removalPreview(target, signer)
        assertEquals(listOf(cast.ann, cast.ben).sorted(), preview.leftOut.keyboxes)
        assertTrue(preview.rekeys)
        val answer = cast.h1.command { db, seed, now, after ->
            signer.remove(db, cast.h1.accountId, target, preview.mark, seed, now, after)
        }
        val statements = assertIs<NativeHostAnswer.Signed>(answer).statements
        assertTrue(statements.size >= 2, "No rekey followed: $statements")
        assertFalse(cast.h1.locked { NativeHostSigner(testNativeCrypto).isRekeyNeeded(it, cast.h1.accountId) })
        settleRecorded(cast.devices)
        val row = noteRow("Family after")
        cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
        settleRecorded(cast.devices)
        val gens = cast.h1.gensOf(cast.h1.entriesOfCipher(row.cipherId))
        assertTrue(gens.isNotEmpty())
        listOf(cast.h2, cast.a1, cast.a2, cast.b1).forEach { device ->
            assertTrue(device.keyIds().containsAll(gens), "$device lacks the new key of Family.")
            assertNotNull(device.cipher(row.cipherId), "$device lacks what was written under it.")
        }
    }

    @Test
    fun `a second removal while one runs waits for it, and signs nothing for the state the first changed`() = realTime {
        val cast = cast()
        settleRecorded(cast.devices)
        val revoke = RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann))
        val remove = RemovalTarget.PersonRemove(cast.cy)
        // Both seen from the same state.
        val marks = listOf(revoke, remove).associateWith { cast.h1.removalPreviewNow(it).mark }
        val statements = cast.h1.statementCount()
        val holding = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val holder = async(Dispatchers.Default) {
            cast.h1.manager.mutate("hold") {
                holding.complete(Unit)
                gate.await()
            }.bind()
        }
        withTimeout(WAIT_MILLIS) { holding.await() }
        val commands = marks.map { (target, mark) ->
            async(Dispatchers.Default) {
                cast.h1.commandNow { db, seed, now, after ->
                    remove(db, cast.h1.accountId, target, mark, seed, now, after)
                }
            }
        }
        delay(HELD_MILLIS)
        assertTrue(commands.none { it.isCompleted }, "A command did not wait for the lock.")
        gate.complete(Unit)
        holder.await()
        val answers = commands.map { withTimeout(WAIT_MILLIS) { it.await() } }
        val signed = answers.filterIsInstance<NativeHostAnswer.Signed>()
        assertEquals(1, signed.size, "$answers")
        assertEquals(1, answers.count { it == NativeHostAnswer.PlanChanged }, "$answers")
        assertEquals(statements + signed.single().statements.size, cast.h1.statementCount())
        cast.h1.checkAgainstRebuild()
    }

    @Test
    fun `a device of the host reported lost signs its deviceRemove and the cut, both or neither`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val inside = cast.h2.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries
        settleRecorded(listOf(cast.h1, cast.h2))
        val target = RemovalTarget.DeviceCut(cast.h2.device)
        // Neither: an entry arrived after the preview.
        val stale = cast.h1.lostPreview(cast.h2.device).mark
        cast.h2.saved(NativeChange.NewItem(noteRow("Late"), cast.family.toString()))
        handOver(cast.h2, cast.h1)
        val before = cast.h1.held()
        assertEquals(NativeHostAnswer.PlanChanged, cast.h1.reportLost(cast.h2, stale))
        assertEquals(before, cast.h1.held())
        // Neither: on itself, "lost" is refused, in the preview and the command, and the cut with it.
        assertEquals(
            NativeRemovalPreviewAnswer.Refused(StatementRefusal.LostOnItself),
            cast.h1.lostPreviewAnswer(cast.h1.device),
        )
        assertEquals(
            NativeHostAnswer.Refused(StatementRefusal.LostOnItself),
            cast.h1.reportLost(cast.h1, stale),
        )
        assertEquals(before, cast.h1.held())
        // Neither: a guest's device signs no cut.
        val guest = cast.a1.held()
        val refused = cast.a1.reportLost(cast.a2, stale)
        assertEquals(NativeHostAnswer.Refused(StatementRefusal.NotHost), refused)
        assertEquals(guest, cast.a1.held())

        val outside = cast.h2.saved(NativeChange.NewItem(noteRow("Outside"), cast.family.toString())).entries
        settleRecorded(listOf(cast.h2, cast.b1))
        val answer = cast.h1.reportLost(cast.h2, cast.h1.lostPreview(cast.h2.device).mark)
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(answer).statements.size)
        val state = cast.h1.state()
        val removes = state.countingOf<DeviceRemove>().filter { it.device == cast.h2.device }
        assertEquals(listOf(true), removes.map { it.lost })
        assertEquals(1, state.countingOf<DeviceCut>().count { it.device == cast.h2.device })
        cast.devices.filter { it !== cast.h2 && it !== cast.h1 }.forEach { handOver(cast.h1, it) }
        settleRecorded(cast.devices)
        assertEquals(setOf("Void"), cast.b1.verdictsOf(outside))
        listOf(cast.h1, cast.b1, cast.a1).forEach { assertEquals(setOf("Counts"), it.verdictsOf(inside), "$it") }
    }

    @Test
    fun `in a private account a device reported lost is removed and cut`() {
        val p1 = firstDevice("P1")
        val p2 = pairDevice(p1, "P2")
        val inside = p2.saved(NativeChange.NewItem(noteRow("Inside"))).entries
        settle(listOf(p1, p2))
        val preview = p1.lostPreview(p2.device)
        assertTrue(preview.devices.single().newest in inside)
        val answer = p1.reportLost(p2, preview.mark)
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(answer).statements.size)
        val state = p1.state()
        assertEquals(false, state.devices[p2.device]?.active)
        assertEquals(1, state.countingOf<DeviceCut>().count { it.device == p2.device })
        assertEquals(setOf("Counts"), p1.verdictsOf(inside))
    }

    @Test
    fun `a second grant to the person a revoke takes Family from, made after the preview, signs nothing`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val target = RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann))
        // The other readers' keyboxes are left to rekeys: the revoke itself names nobody but the host.
        val signer = cast.h1.signerLeavingKeyboxes(target, rekeyLimit = REKEYS)
        val seen = cast.h1.removalPreview(target, signer)
        assertEquals(listOf(cast.ben), seen.leftOut.keyboxes)
        assertEquals(listOf(cast.family), seen.mayKeep)
        assertEquals(mapOf(cast.family to listOf(cast.host, cast.ben).sorted()), seen.readersAfter)
        // In between, Ann is granted Family a second time: the new key would reach her by a rekey.
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.View)
        val before = cast.h1.held()
        val answer = cast.h1.command { db, seed, now, after ->
            signer.remove(db, cast.h1.accountId, target, seen.mark, seed, now, after)
        }
        assertEquals(NativeHostAnswer.PlanChanged, answer)
        assertEquals(before, cast.h1.held())
        // The preview read again says that Ann reads Family on, and keeps nothing of it.
        val again = cast.h1.removalPreview(target, signer)
        assertEquals(emptyList(), again.mayKeep)
        assertEquals(mapOf(cast.family to listOf(cast.host, cast.ann, cast.ben).sorted()), again.readersAfter)
        val signed = cast.h1.command { db, seed, now, after ->
            signer.remove(db, cast.h1.accountId, target, again.mark, seed, now, after)
        }
        assertIs<NativeHostAnswer.Signed>(signed)
    }

    @Test
    fun `a new chain that moves a cut to pages requires a new preview`() {
        val cast = cast()
        settleRecorded(cast.devices)
        // The host's chains are of a collection each: the one that sorts first is written first.
        val (first, second) = listOf(cast.family, cast.work).sorted()
        cast.h2.saved(NativeChange.NewItem(noteRow("First"), first.toString()))
        settleRecorded(listOf(cast.h1, cast.h2))
        val target = RemovalTarget.DeviceCut(cast.h2.device)
        // A cut of exactly the size of the one it is now: one more chain does not fit beside it.
        val limit = cast.h1.planOf(target).size
        val signer = NativeHostSigner(testNativeCrypto, REKEYS, removalLimit = limit)
        val seen = cast.h1.removalPreview(target, signer)
        assertTrue(seen.leftOut.isEmpty, "${seen.leftOut}")
        val cuts = cast.h1.planOf(target, limit).cuts
        assertEquals(1, cuts.single().entries.size, "$cuts")

        // Another chain needs a page. The device must confirm the complete new cut.
        val late = cast.h2.saved(NativeChange.NewItem(noteRow("Second"), second.toString())).entries
        handOver(cast.h2, cast.h1)
        assertTrue(cast.h1.holdsAll(late))
        val now = cast.h1.planOf(target, limit)
        assertEquals(cuts.single(), now.cuts.first())
        assertEquals(listOf(first, second), now.cuts.map { it.chain.auth })
        assertTrue(now.pages.isNotEmpty())
        assertTrue(now.leftOut.isEmpty)
        val before = cast.h1.held()
        val answer = cast.h1.command { db, seed, now, after ->
            signer.remove(db, cast.h1.accountId, target, seen.mark, seed, now, after)
        }
        assertEquals(NativeHostAnswer.PlanChanged, answer)
        assertEquals(before, cast.h1.held())
        assertEquals(now.leftOut, cast.h1.removalPreview(target, signer).leftOut)
    }

    @Test
    fun `a lost report at the size limit signs the plan its preview showed, one statement number later`() {
        val p1 = firstDevice("P1")
        val p2 = pairDevice(p1, "P2")
        p2.saved(NativeChange.NewItem(noteRow("Inside")))
        settle(listOf(p1, p2))
        // The cut would be number 23, whose number is one byte; after the deviceRemove it is 24, two.
        var i = 0
        while (p1.nextNumber() < BOUNDARY) p1.hostCreate("Collection ${i++}")
        assertEquals(BOUNDARY, p1.nextNumber())
        val target = RemovalTarget.DeviceCut(p2.device)
        // The smallest limit the cut fits whole at number 23: its bytes with no id in prev.
        var low = 1
        var high = p1.planOf(target).size
        while (low < high) {
            val middle = (low + high) / 2
            val fits = p1.locked { HostStatementWriter(p1.primitives, middle).plan(p1.store(), target) }
                .let { it is Planned.Ready && it.plan.leftOut.isEmpty && it.plan.pages.isEmpty() }
            if (fits) high = middle else low = middle + 1
        }
        val signer = NativeHostSigner(testNativeCrypto, REKEYS, removalLimit = low)
        val now = p1.removalPreview(target, signer)
        assertTrue(now.leftOut.isEmpty, "${now.leftOut}")
        val lost = p1.lostPreview(p2.device, signer)
        assertTrue(lost.leftOut.isEmpty, "The extra byte must never cost a branch end.")
        assertNotEquals(now.mark, lost.mark)

        val answer = p1.command { db, seed, now, after ->
            signer.reportLost(db, p1.accountId, p2.device, lost.mark, seed, now, after)
        }
        assertEquals(3, assertIs<NativeHostAnswer.Signed>(answer, "$answer").statements.size)
        assertEquals(false, p1.state().devices[p2.device]?.active)
        assertEquals(1, p1.state().countingOf<DeviceCut>().count { it.device == p2.device })
    }

    @Test
    fun `a host's device does not cut itself, in the preview or the command`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val target = RemovalTarget.DeviceCut(cast.h1.device)
        assertEquals(NativeRemovalPreviewAnswer.CutsItself, runBlocking { cast.h1.removalPreviewAnswer(target) })
        val before = cast.h1.held()
        val other = cast.h1.removalPreview(RemovalTarget.DeviceCut(cast.h2.device)).mark
        val answer = cast.h1.command { db, seed, now, after ->
            remove(db, cast.h1.accountId, target, other, seed, now, after)
        }
        assertEquals(NativeHostAnswer.CutsItself, answer)
        assertEquals(before, cast.h1.held())
        // Its other device may cut it.
        assertIs<NativeRemovalPreviewAnswer.Ready>(runBlocking { cast.h2.removalPreviewAnswer(target) })
    }

    @Test
    fun `a device that owes a rekey says so in the preview, and a removal signs it after`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val target = RemovalTarget.DeviceCut(cast.a2.device)
        val seen = cast.h1.removalPreview(target)
        val plan = cast.h1.planOf(target)
        assertFalse(seen.rekeys)

        cast.h1.oweRekey(cast)
        val preview = cast.h1.removalPreview(target)
        val current = cast.h1.planOf(target)
        assertEquals(plan.copy(prev = current.prev, size = current.size), current)
        assertEquals(seen.readersAfter, preview.readersAfter)
        assertEquals(seen.mayKeep, preview.mayKeep)
        assertTrue(preview.leftOut.isEmpty)
        assertTrue(preview.rekeys, "The preview says no rekey follows.")
        val before = cast.h1.held()
        val stale = cast.h1.command { db, seed, now, after ->
            remove(db, cast.h1.accountId, target, seen.mark, seed, now, after)
        }
        assertEquals(NativeHostAnswer.PlanChanged, stale)
        assertEquals(before, cast.h1.held())

        val answer = cast.h1.command { db, seed, now, after ->
            remove(db, cast.h1.accountId, target, preview.mark, seed, now, after)
        }
        val statements = assertIs<NativeHostAnswer.Signed>(answer).statements
        assertTrue(statements.size >= 2, "No rekey followed the cut: $statements")
        assertFalse(cast.h1.isRekeyNeeded())
    }

    @Test
    fun `a device that owes a rekey owes none once its build is below the minimum`() {
        val cast = cast()
        cast.h1.oweRekey(cast)
        // A later build of the host raises the minimum: this build signs no rekey.
        takeByHand(cast.h1, cast.h1, Bundle(statements = listOf(cast.h1.laterBuildSettings(2uL))))
        assertTrue(cast.h1.locked { cast.h1.store().isBelowMinimum() })
        assertFalse(cast.h1.isRekeyNeeded())
    }

    @Test
    fun `a device that owes a rekey says so in the preview of a lost report, and the report signs it after`() {
        val cast = cast()
        cast.h1.oweRekey(cast)
        val preview = cast.h1.lostPreview(cast.h2.device)
        assertTrue(preview.rekeys, "The preview says no rekey follows.")
        val answer = cast.h1.reportLost(cast.h2, preview.mark)
        val statements = assertIs<NativeHostAnswer.Signed>(answer).statements
        assertTrue(statements.size >= 3, "No rekey followed the deviceRemove and the cut: $statements")
        assertFalse(cast.h1.isRekeyNeeded())
    }

    @Test
    fun `a lost report whose cut fails after its deviceRemove was taken stores neither`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val entry = cast.h2.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries.single()
        handOver(cast.h2, cast.h1)
        val seen = cast.h1.lostPreview(cast.h2.device)
        assertEquals(entry, seen.devices.single().newest)
        val before = cast.h1.held()
        // Only after the simulated cut has passed, make the real cut lose its named entry.
        val change = """
            CREATE TEMP TRIGGER changeCut AFTER INSERT ON nativeStatement
            WHEN NEW.kind = 'deviceRemove'
            BEGIN
                UPDATE nativeEntry SET whole = 0 WHERE accountId = NEW.accountId AND entryId = x'$entry';
            END
        """.trimIndent()
        val answer = cast.h1.command { db, seed, now, after ->
            cast.h1.driver.execute(null, change, 0)
            try {
                reportLost(db, cast.h1.accountId, cast.h2.device, seen.mark, seed, now, after)
            } finally {
                cast.h1.driver.execute(null, "DROP TRIGGER changeCut", 0)
            }
        }
        assertEquals(NativeHostAnswer.PlanChanged, answer)
        assertEquals(seen.mark, cast.h1.lostPreview(cast.h2.device).mark)
        assertEquals(before, cast.h1.held())
        assertEquals(true, cast.h1.state().devices[cast.h2.device]?.active)
    }

    // ------------------------------------------------------------------------ support

    /**
     * A host's signer whose removals are a little smaller than the whole of [target] now, so that
     * they leave the other readers' keyboxes to `rekey` statements; [rekeyLimit] of those at most.
     */
    private fun SyncDevice.signerLeavingKeyboxes(
        target: RemovalTarget,
        rekeyLimit: Int,
    ): NativeHostSigner {
        val size = when (val whole = locked { HostStatementWriter(primitives).plan(store(), target) }) {
            is Planned.Ready -> whole.plan.size
            is Planned.Refused -> error("$this: $whole")
        }
        return NativeHostSigner(testNativeCrypto, rekeyLimit, removalLimit = size - SMALLER_BY)
    }

    /**
     * The plan of a removal of [target] by the module's writer, from [this] device's state now,
     * at most [limit] bytes.
     */
    private fun SyncDevice.planOf(
        target: RemovalTarget,
        limit: Int = REMOVAL_LIMIT,
    ): RemovalPlan = when (val planned = locked { HostStatementWriter(primitives, limit).plan(store(), target) }) {
        is Planned.Ready -> planned.plan
        is Planned.Refused -> error("$this: $planned")
    }

    /** The number the next statement of [this] device's person carries. */
    private fun SyncDevice.nextNumber(): ULong = locked { statementBasis(store().statements()).n }

    /**
     * Makes every secret of a key of [collection] that [this] device stores one that is not the
     * key's, then rebuilds its rows from that: no statement changes a stored secret, so the
     * statements signed after this are not what brings the rows up to date.
     */
    private fun SyncDevice.spoilKeysOf(collection: Id) = locked { database ->
        driver.execute(null, "UPDATE nativeKey SET secret = zeroblob(32) WHERE accountId = ? AND collection = ?", 2) {
            bindString(0, accountId)
            bindBytes(1, collection.toByteArray())
        }
        database.transaction { NativeAccountRows(database, store(), primitives).rebuild(now) }
    }

    /**
     * Leaves [this], the host's first device, owing a rekey, as another device of the host leaves
     * it: the host's second device revokes Ben's grant on Family by the module alone, its
     * keyboxes left out, and signs no rekey; this device takes that revoke.
     */
    private fun SyncDevice.oweRekey(cast: Cast) {
        settleRecorded(cast.devices)
        val target = RemovalTarget.Revoke(cast.h2.grantOf(cast.family, cast.ben))
        val limit = cast.h2.planOf(target).size - SMALLER_BY
        cast.h2.signByModule { store, sources ->
            val signed = HostStatementWriter(cast.h2.primitives, limit).remove(store, target, cast.h2.signer(), sources)
            val removal = assertIs<Signed.Done<SignedRemoval>>(signed, "$signed").value
            assertEquals(listOf(cast.ann), removal.plan.leftOut.keyboxes)
            NativeSigned(removal.statement, removal.newKeys)
        }
        handOver(cast.h2, this)
        assertTrue(isRekeyNeeded())
    }

    private fun SyncDevice.isRekeyNeeded(): Boolean =
        locked { NativeHostSigner(testNativeCrypto).isRekeyNeeded(it, accountId) }

    /** [this] host's device reports [device] lost, for the plan of [mark], through the app's command. */
    private fun SyncDevice.reportLost(
        device: SyncDevice,
        mark: NativeRemovalMark,
    ): NativeHostAnswer = command { db, seed, now, after ->
        reportLost(db, accountId, device.device, mark, seed, now, after)
    }

    /** What a command that signs nothing leaves as it was: the statements, entries, rows and keys. */
    private fun SyncDevice.held(): List<Any> = listOf(synced(), storedKeys(), nameRecords(), statementCount())

    private fun SyncDevice.statementCount(): Int =
        rows("SELECT count(*) FROM nativeStatement WHERE accountId = ?", 1).single().toInt()

    /** The entries [this] device holds of the cipher [cipherId]'s item. */
    private fun SyncDevice.entriesOfCipher(cipherId: String): List<Id> {
        val item = checkNotNull(ItemIds.item(cipherId))
        return rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ? AND item = x'$item'", 1)
            .map(Id::parseHex)
    }

    /** The secret of the key [gen] of [collection] that [this] device stores. */
    private fun SyncDevice.keySecretOf(
        collection: Id,
        gen: String,
    ): ByteArray? = locked { store().keySecret(collection, Id.parseHex(gen)) }

    /** The secrets of every key [this] device stores. */
    private fun SyncDevice.keySecrets(): List<ByteArray> = locked {
        val store = store()
        store.storedKeys().mapNotNull { store.keySecret(it.collection, it.key) }
    }

    private fun statementId(
        device: SyncDevice,
        bytes: ByteArray,
    ): Id = assertIs<Read.Ok<StatementObject>>(Statements(device.primitives).read(bytes)).value.id

    /** Record the writer's random draws so the test can check when a key was drawn and wiped. */
    private class RecordingCrypto : NativeAccountCrypto by testNativeCrypto {
        val drawn = ConcurrentLinkedQueue<ByteArray>()

        /** The secret of the first key drawn: the removal's new key. */
        fun newKey(): ByteArray = checkNotNull(drawn.firstOrNull()) { "No key was drawn." }

        override fun randomBytes(size: Int): ByteArray =
            testNativeCrypto.randomBytes(size).also { if (size == KEY_BYTES) drawn += it }
    }

    private companion object {
        const val PASSWORD = "app password"
        const val REKEYS = 16
        const val WAIT_MILLIS = 30_000L
        const val HELD_MILLIS = 500L

        /** Less than two keyboxes, more than the ids a `prev` names in the cast. */
        const val SMALLER_BY = 400

        /** The first number of a statement that CBOR writes in two bytes is 24. */
        const val BOUNDARY = 23uL

        const val KEY_BYTES = 32
    }
}
