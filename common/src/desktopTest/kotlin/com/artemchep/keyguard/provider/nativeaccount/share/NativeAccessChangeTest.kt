package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.isRekeyNeeded
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessMark
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.host.grantStandIn
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One guest's access to one collection, changed in one approval:
 * raised by a `grant`, lowered by a `grant` and a `revoke`, ended by a `revoke` of every grant;
 * all of it or none, for the preview the host saw.
 */
@Suppress("TooManyFunctions") // One function per scenario.
class NativeAccessChangeTest {
    @Test
    fun `raising a guest signs one grant, and they write from then on`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val change = NativeAccessChange(cast.family, cast.ben, GrantLevel.Edit)
        val preview = cast.h1.accessPreview(change)
        assertEquals(AccessLevel.View, preview.from)
        assertEquals("Ben", preview.personName)
        assertEquals("Family", preview.collectionName)
        assertNull(preview.removal)
        assertFalse(preview.rekeys)

        val signed = cast.h1.hostChangeAccess(change)
        assertEquals(GrantLevel.Edit, assertIs<Grant>(cast.h1.state().counting[signed.single()]).level)
        settleRecorded(cast.devices)
        val row = noteRow("From Ben")
        cast.b1.saved(NativeChange.NewItem(row, cast.family.toString()))
        settleRecorded(cast.devices)
        assertNotNull(cast.h1.cipher(row.cipherId))
        assertEquals(0, cast.b1.copyCount())
    }

    @Test
    fun `lowering a guest signs a grant and a revoke, and they read on with no copy`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val inside = cast.a1.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries
        settleRecorded(cast.devices)
        val edit = cast.h1.grantOf(cast.family, cast.ann)
        val change = NativeAccessChange(cast.family, cast.ann, GrantLevel.View)

        val preview = cast.h1.accessPreview(change)
        assertEquals(AccessLevel.Edit, preview.from)
        val removal = assertNotNull(preview.removal)
        assertEquals(emptyList(), removal.mayKeep, "A guest who reads on keeps no copy.")
        assertEquals(mapOf(cast.family to listOf(cast.host, cast.ann, cast.ben).sorted()), removal.readersAfter)
        assertEquals(listOf(cast.a1.device, cast.a2.device).sorted(), removal.devices.map { it.device })
        assertTrue(removal.devices.single { it.device == cast.a1.device }.newest in inside)
        assertNull(removal.devices.single { it.device == cast.a2.device }.newest)
        assertTrue(removal.leftOut.isEmpty)

        val signed = cast.h1.hostChangeAccess(change)
        val state = cast.h1.state()
        assertEquals(GrantLevel.View, assertIs<Grant>(state.counting[signed[0]]).level)
        assertEquals(edit, assertIs<Revoke>(state.counting[signed[1]]).grant)
        assertEquals(2, signed.size)
        // One of her devices hears of it by mail, the other by session.
        byMailbox(cast.h1, cast.a2)
        settleRecorded(cast.devices)
        val after = noteRow("After")
        cast.h1.saved(NativeChange.NewItem(after, cast.family.toString()))
        settleRecorded(cast.devices)
        listOf(cast.a1, cast.a2).forEach { device ->
            assertEquals(0, device.copyCount(), "$device")
            assertEquals(2, device.readRows(cast.family).size, "$device")
            assertEquals(true, device.collectionRow(cast.family.toString())?.readOnly, "$device")
            val refused = device.save(NativeChange.NewItem(noteRow("No"), cast.family.toString()))
            assertEquals(NativeRefusal.NoEdit, assertIs<NativeSaveAnswer.Refused>(refused).reason)
        }
    }

    @Test
    fun `lowering a guest who holds a grant to view revokes every grant to edit and grants nothing`() {
        val cast = cast()
        // Ben may view by his first grant, and edit by two more.
        cast.h1.hostGrant(cast.family, cast.ben, GrantLevel.Edit)
        cast.h1.hostGrant(cast.family, cast.ben, GrantLevel.Edit)
        settleRecorded(cast.devices)
        val signed = cast.h1.hostChangeAccess(NativeAccessChange(cast.family, cast.ben, GrantLevel.View))
        assertEquals(2, signed.size)
        assertTrue(signed.all { cast.h1.state().counting[it] is Revoke })
        assertEquals(listOf(GrantLevel.View), cast.h1.liveGrants(cast.family, cast.ben).map { it.level })
        settleRecorded(cast.devices)
        assertEquals(0, cast.b1.copyCount())
        assertEquals(AccessLevel.View, cast.b1.state().accessOf(cast.ben, cast.family))
        assertEquals(true, cast.b1.collectionRow(cast.family.toString())?.readOnly)
    }

    @Test
    fun `ending the access of a guest with two grants revokes both, and nothing more reaches them`() {
        val cast = cast()
        val old = noteRow("Old")
        cast.h1.saved(NativeChange.NewItem(old, cast.family.toString()))
        settleRecorded(cast.devices)
        val first = cast.a1.saved(NativeChange.NewItem(noteRow("First"), cast.family.toString())).entries
        settleRecorded(cast.devices)
        // The other device of the host gives her a second grant.
        cast.h2.hostGrant(cast.family, cast.ann, GrantLevel.View)
        settleRecorded(cast.devices)
        val change = NativeAccessChange(cast.family, cast.ann, level = null)

        val preview = cast.h1.accessPreview(change)
        val removal = assertNotNull(preview.removal)
        assertEquals(listOf(cast.family), removal.mayKeep)
        assertEquals(mapOf(cast.family to listOf(cast.host, cast.ben).sorted()), removal.readersAfter)
        assertEquals(listOf(cast.a1.device, cast.a2.device).sorted(), removal.devices.map { it.device })
        assertTrue(removal.devices.single { it.device == cast.a1.device }.newest in first)

        val signed = cast.h1.hostChangeAccess(change)
        assertEquals(2, signed.count { cast.h1.state().counting[it] is Revoke })
        assertEquals(emptyList(), cast.h1.liveGrants(cast.family, cast.ann))
        assertNull(cast.h1.state().accessOf(cast.ann, cast.family))
        val after = noteRow("After")
        cast.h1.saved(NativeChange.NewItem(after, cast.family.toString()))
        byMailbox(cast.h1, cast.a2)
        // A device that has not heard of the removal still hands her what it knows her to read.
        settleRecorded(cast.devices - listOf(cast.a1, cast.a2).toSet())
        val wire = Wire()
        settleRecorded(cast.devices, wire)
        listOf(cast.a1, cast.a2).forEach { device ->
            assertNull(device.cipher(after.cipherId), "$device")
            assertEquals(emptyMap(), device.readRows(cast.family), "$device")
            assertEquals(1, device.copyCount(), "$device keeps one copy.")
            assertEquals(2, device.keptRows(cast.family).size, "$device")
            assertEquals(true, device.collectionRow(checkNotNull(device.keptCollectionId(cast.family)))?.readOnly)
        }
        val fromOthers = Wire()
        fromOthers.given += wire.given.filter { it.from != cast.a1 && it.from != cast.a2 }
        fromOthers.assertNothingOf(cast.h1.factsOf(cast.family), listOf(cast.a1, cast.a2))
        assertNotNull(cast.b1.cipher(after.cipherId), "Ben reads on.")
    }

    @Test
    fun `a guest with no access is given it by one grant`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val change = NativeAccessChange(cast.family, cast.cy, GrantLevel.View)
        val preview = cast.h1.accessPreview(change)
        assertNull(preview.from)
        assertNull(preview.removal)
        assertEquals(1, cast.h1.hostChangeAccess(change).size)
        assertEquals(AccessLevel.View, cast.h1.state().accessOf(cast.cy, cast.family))
    }

    @Test
    fun `what changed since the preview signs nothing, and what does not concern the change does not matter`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val lower = NativeAccessChange(cast.family, cast.ann, GrantLevel.View)
        val end = lower.copy(level = null)

        // An entry of hers arrives.
        var marks = listOf(lower, end).associateWith { cast.h1.accessPreview(it).mark }
        cast.a1.saved(NativeChange.NewItem(noteRow("Late"), cast.family.toString()))
        handOver(cast.a1, cast.h1)
        cast.h1.assertStale(marks)

        // The other device of the host gives her one more grant to edit.
        marks = listOf(lower, end).associateWith { cast.h1.accessPreview(it).mark }
        cast.h2.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h2, cast.h1)
        cast.h1.assertStale(marks)

        // The collection has another name.
        marks = listOf(lower, end).associateWith { cast.h1.accessPreview(it).mark }
        cast.h1.saved(NativeChange.CollectionName(cast.family.toString(), "Relatives"))
        cast.h1.assertStale(marks)

        // Another collection, and a statement of the host's about it, change nothing here.
        val mark = cast.h1.accessPreview(end).mark
        cast.h1.hostGrant(cast.work, cast.ben, GrantLevel.View)
        assertEquals(mark, cast.h1.accessPreview(end).mark)

        // The other device ended her access: the change is made already.
        cast.h2.hostChangeAccess(end)
        handOver(cast.h2, cast.h1)
        cast.h1.assertStale(mapOf(end to mark))
        assertEquals(NativeAccessPreviewAnswer.Unchanged, cast.h1.accessPreviewAnswer(end))
        // A mark of one change is not of another.
        val other = NativeAccessChange(cast.family, cast.ben, GrantLevel.Edit)
        cast.h1.assertStale(mapOf(other to cast.h1.accessPreview(other.copy(level = null)).mark))
    }

    @Test
    fun `a change that changes nothing, of nobody, or of nothing has no preview`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val answer = { collection: Id, person: Id, level: GrantLevel? ->
            cast.h1.accessPreviewAnswer(NativeAccessChange(collection, person, level))
        }
        val refused = { reason: StatementRefusal -> NativeAccessPreviewAnswer.Refused(reason) }
        assertEquals(NativeAccessPreviewAnswer.Unchanged, answer(cast.family, cast.ann, GrantLevel.Edit))
        assertEquals(NativeAccessPreviewAnswer.Unchanged, answer(cast.family, cast.ben, GrantLevel.View))
        assertEquals(NativeAccessPreviewAnswer.Unchanged, answer(cast.family, cast.cy, null))
        listOf(GrantLevel.View, GrantLevel.Edit, null).forEach { level ->
            assertEquals(refused(StatementRefusal.IsHost), answer(cast.family, cast.host, level))
            assertEquals(refused(StatementRefusal.NoSuchPerson), answer(cast.family, cast.family, level))
            assertEquals(refused(StatementRefusal.NoSuchCollection), answer(cast.ann, cast.ann, level))
        }
        // Somebody who was removed, and a collection that was deleted.
        cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.cy))
        assertEquals(refused(StatementRefusal.NoSuchPerson), answer(cast.work, cast.cy, null))
        cast.h1.hostDelete(cast.family)
        assertEquals(refused(StatementRefusal.NoSuchCollection), answer(cast.family, cast.ann, null))
        // A guest's device, and a private account.
        val change = NativeAccessChange(cast.family, cast.ann, GrantLevel.View)
        assertEquals(refused(StatementRefusal.NotHost), cast.b1.accessPreviewAnswer(change))
        val private = firstDevice()
        assertEquals(refused(StatementRefusal.PrivateAccount), private.accessPreviewAnswer(change))
    }

    @Test
    fun `a step that is not the one previewed takes back the steps before it`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val entry = cast.a1.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries.single()
        settleRecorded(cast.devices)
        // One more grant to edit, at least, and one that is revoked before the one of the entry.
        val under = cast.h1.grantOf(cast.family, cast.ann)
        while (cast.h1.liveGrants(cast.family, cast.ann).minOf { it.id } == under) {
            cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        }
        val live = cast.h1.liveGrants(cast.family, cast.ann)
        listOf(GrantLevel.View to "grant", null to "revoke").forEach { (level, first) ->
            val change = NativeAccessChange(cast.family, cast.ann, level)
            val mark = cast.h1.accessPreview(change).mark
            val before = cast.h1.held()
            // Only once the first statement is stored does the entry a later revoke names go.
            val trigger = """
                CREATE TEMP TRIGGER changeStep AFTER INSERT ON nativeStatement
                WHEN NEW.kind = '$first'
                BEGIN
                    UPDATE nativeEntry SET whole = 0 WHERE accountId = NEW.accountId AND entryId = x'$entry';
                END
            """.trimIndent()
            val answer = cast.h1.command { db, seed, now, after ->
                cast.h1.driver.execute(null, trigger, 0)
                try {
                    changeAccess(db, cast.h1.accountId, change, mark, seed, now, after)
                } finally {
                    cast.h1.driver.execute(null, "DROP TRIGGER changeStep", 0)
                }
            }
            assertEquals(NativeHostAnswer.PlanChanged, answer, "$level")
            assertEquals(before, cast.h1.held(), "$level")
        }
        assertEquals(live, cast.h1.liveGrants(cast.family, cast.ann))
    }

    @Test
    fun `keyboxes that do not fit follow in rekeys, and where those are too many nothing is signed`() {
        val cast = cast()
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.View)
        settleRecorded(cast.devices)
        val change = NativeAccessChange(cast.family, cast.ann, level = null)
        val target = RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann))
        val limit = cast.h1.removalSize(target) - SMALLER_BY
        val signer = { rekeys: Int -> NativeHostSigner(testNativeCrypto, rekeys, removalLimit = limit) }

        val preview = cast.h1.accessPreview(change, signer(REKEYS))
        assertTrue(preview.rekeys)
        // Ann waits for no key: she reads nothing after the second revoke.
        assertEquals(listOf(cast.ben), assertNotNull(preview.removal).leftOut.keyboxes)
        val before = cast.h1.held()
        val none = cast.h1.command { db, seed, now, after ->
            signer(0).changeAccess(db, cast.h1.accountId, change, preview.mark, seed, now, after)
        }
        assertEquals(NativeHostAnswer.Refused(null), none)
        assertEquals(before, cast.h1.held())
        val answer = cast.h1.command { db, seed, now, after ->
            signer(REKEYS).changeAccess(db, cast.h1.accountId, change, preview.mark, seed, now, after)
        }
        assertTrue(assertIs<NativeHostAnswer.Signed>(answer).statements.size > 2, "No rekey followed.")
        val row = noteRow("After")
        cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
        settleRecorded(cast.devices)
        assertNotNull(cast.b1.cipher(row.cipherId))
        assertNull(cast.a1.cipher(row.cipherId))
    }

    @Test
    fun `a grant too large for every key stands in with those it seals, and a rekey follows`() {
        val cast = cast()
        settleRecorded(cast.devices)
        cast.h1.locked {
            val store = cast.h1.store()
            assertFalse(isRekeyNeeded(store.statements(), store.storedKeys()))
            // Every key by one statement, which no one statement could, for all who read but Ann.
            val many = List(MANY_KEYS) { index ->
                CollectionKey(cast.family, Id.of(index.toString().padStart(32).encodeToByteArray()))
            }
            val keys = many.mapTo(HashSet()) { it.key }
            val declaring = Rekey(
                StatementBase(Id.of(ByteArray(32)), cast.host, n = 100uL, prev = emptySet(), personSigned = true),
                KeysPart(
                    declarations = many.map { KeyDeclaration(it.collection, it.key, emptySet()) },
                    boxes = listOf(Keybox(cast.host, keys), Keybox(cast.ben, keys)),
                ),
            )
            val held = store.statements().let { it.copy(statements = it.statements + (declaring.id to declaring)) }
            val stored = store.storedKeys() + many
            val hosts = HostStatementWriter(cast.h1.primitives)
            val after = grantStandIn(hosts, held, stored, cast.family, cast.ann, GrantLevel.View, testNativeCrypto)
            val grant = assertIs<Grant>(after.held.statements[after.id])
            assertTrue(grant.keys.boxes.single().keys.size in 1..<MANY_KEYS)
            assertTrue(isRekeyNeeded(after.held, after.withSecret))
        }
    }

    @Test
    fun `a change made on either device of the host is the same on every device`() {
        val cast = cast()
        settleRecorded(cast.devices)
        // Each device of the host changes what the other set, offline from the guests.
        cast.h2.hostChangeAccess(NativeAccessChange(cast.family, cast.ann, GrantLevel.View))
        handOver(cast.h2, cast.h1)
        cast.h1.hostChangeAccess(NativeAccessChange(cast.family, cast.ann, GrantLevel.Edit))
        handOver(cast.h1, cast.h2)
        val signed = cast.h2.hostChangeAccess(NativeAccessChange(cast.family, cast.ann, GrantLevel.View))
        assertEquals(1, signed.size, "The grant to view is still live.")
        settleRecorded(cast.devices)
        cast.devices.filter { it.person != cast.cy }.forEach { device ->
            assertEquals(AccessLevel.View, device.state().accessOf(cast.ann, cast.family), "$device")
            assertEquals(0, device.copyCount(), "$device")
        }
        listOf(cast.a1, cast.a2).forEach {
            assertEquals(true, it.collectionRow(cast.family.toString())?.readOnly, "$it")
        }
    }

    // ------------------------------------------------------------------------ support

    /** Each of [marks] is of a preview that is not what the change would sign now: nothing is signed. */
    private fun SyncDevice.assertStale(marks: Map<NativeAccessChange, NativeAccessMark>) {
        val before = held()
        marks.forEach { (change, mark) ->
            val answer = command { db, seed, now, after -> changeAccess(db, accountId, change, mark, seed, now, after) }
            assertEquals(NativeHostAnswer.PlanChanged, answer, "$change")
            val again = accessPreviewAnswer(change)
            if (again is NativeAccessPreviewAnswer.Ready) assertNotEquals(mark, again.preview.mark)
        }
        assertEquals(before, held())
    }

    /** The bytes of a removal of [target] now, with nothing left out. */
    private fun SyncDevice.removalSize(target: RemovalTarget): Int =
        when (val planned = locked { HostStatementWriter(primitives).plan(store(), target) }) {
            is Planned.Ready -> planned.plan.size
            is Planned.Refused -> error("$this: $planned")
        }

    /** What a command that signs nothing leaves as it was: the statements, entries, rows and keys. */
    private fun SyncDevice.held(): List<Any> = listOf(
        synced(),
        storedKeys(),
        rows("SELECT count(*) FROM nativeStatement WHERE accountId = ?", 1),
    )

    private companion object {
        const val REKEYS = 16

        /** More keys than one statement holds in a keybox: each takes 66 bytes of it. */
        const val MANY_KEYS = 4_200

        /** Less than two keyboxes, more than the ids a `prev` names in the cast. */
        const val SMALLER_BY = 400
    }
}
