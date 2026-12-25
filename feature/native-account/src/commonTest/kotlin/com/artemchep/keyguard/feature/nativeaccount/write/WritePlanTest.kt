package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.MemoryQuestions
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The plan of a change: where it goes, under which key, what it names, and when it is refused. */
class WritePlanTest {
    private val account = TestAccount()
    private val host = account.host
    private val device = account.deviceAdd(host)
    private val collection = account.create()
    private val item = account.id()
    private val password = FieldPath(TestAccount.FIELD)

    private fun plan(
        holdings: Holdings,
        request: ChangeRequest,
        lastWritten: Map<ChainId, Id> = emptyMap(),
    ): WritePlan = planChange(MemoryQuestions(holdings, rebuild(holdings).headers), request, lastWritten::get)

    private fun request(
        place: WritePlace = WritePlace.Collection(collection.id),
        set: List<String> = listOf(TestAccount.FIELD),
        deleted: List<String> = emptyList(),
    ) = ChangeRequest(place, item, time = 7uL, set = set.map(::FieldPath), deleted = deleted.map(::FieldPath))

    private fun hostHoldings(
        statements: List<Statement> = emptyList(),
        headers: List<EntryHeader> = emptyList(),
    ) = account.holdings(host, device, listOf(device, collection.create) + statements, headers)

    private fun WritePlan.planned(): PlannedChange = assertIs<WritePlan.Planned>(this).change

    @Test
    fun `a host writes under the create with the collection's key and the chain's last entry as prev`() {
        val last = account.id()
        val change = plan(hostHoldings(), request(), mapOf(ChainId(device.id, collection.id) to last)).planned()
        assertEquals(collection.id, change.auth)
        assertEquals(collection.id, change.collection)
        assertEquals(device.id, change.device)
        assertEquals(KeyRef.OfCollection(collection.key), change.key)
        assertEquals(last, change.prev)
        assertEquals(host, change.account)
    }

    @Test
    fun `the paths are sorted and each names the winner first then the rest by id`() {
        val other = account.deviceAdd(host)
        val first = account.entry(device, collection, item)
        val second = account.entry(other, collection, item)
        val holdings = hostHoldings(listOf(other), listOf(first, second))
        val change = plan(holdings, request(set = listOf("/b", TestAccount.FIELD), deleted = listOf("/a"))).planned()
        assertEquals(listOf("/a", "/b", TestAccount.FIELD), change.paths.map { it.path.value })
        assertEquals(listOf(true, false, false), change.paths.map { it.deletes })
        // Both entries were written at their own times without knowing of each other: the later wins.
        assertEquals(listOf(second.id, first.id), change.paths.last().names)
        assertEquals(setOf(first.id, second.id), change.replaces)
        assertEquals(emptyList(), change.paths.first().names)
    }

    @Test
    fun `of two open keys the one with the smaller id is written under`() {
        val smaller = Id.of(ByteArray(8).also { it[7] = 1 })
        val rekey = Rekey(
            base(account.id()),
            KeysPart(listOf(KeyDeclaration(collection.id, smaller, emptySet())), listOf(Keybox(host, setOf(smaller)))),
        )
        val change = plan(hostHoldings(listOf(rekey)), request()).planned()
        assertEquals(KeyRef.OfCollection(smaller), change.key)
    }

    @Test
    fun `a key closed by a removal is not written under and with none open nothing is`() {
        val guest = account.personAdd()
        val removal = PersonRemove(base(account.id()), guest.id, emptySet(), emptyMap(), KeysPart.Empty)
        val closed = plan(hostHoldings(listOf(guest, removal)), request())
        assertEquals(WritePlan.Refused(WriteRefusal.NoKey), closed)

        val renewed = account.id()
        val rekey = Rekey(
            base(account.id()),
            KeysPart(
                listOf(KeyDeclaration(collection.id, renewed, setOf(removal.id))),
                listOf(Keybox(host, setOf(renewed))),
            ),
        )
        val change = plan(hostHoldings(listOf(guest, removal, rekey)), request()).planned()
        assertEquals(KeyRef.OfCollection(renewed), change.key)
    }

    @Test
    fun `a guest writes under a live grant of edit and not under one of view`() {
        val guest = account.personAdd()
        val guestDevice = account.deviceAdd(guest.id)
        val edit = account.grant(collection, guest.id, GrantLevel.Edit)
        val statements = listOf(guest, guestDevice, collection.create)
        val holdings = account.holdings(guest.id, guestDevice, statements + edit, emptyList())
        assertEquals(edit.id, plan(holdings, request()).planned().auth)
        val named = request(place = WritePlace.Collection(collection.id, grant = account.id()))
        assertEquals(WritePlan.Refused(WriteRefusal.NoEdit), plan(holdings, named))

        val view = account.grant(collection, guest.id, GrantLevel.View)
        val viewer = account.holdings(guest.id, guestDevice, statements + view, emptyList())
        assertEquals(WritePlan.Refused(WriteRefusal.NoEdit), plan(viewer, request()))
    }

    @Test
    fun `a collection that does not exist takes no write`() {
        val deleted = account.collectionDelete(collection)
        assertEquals(WritePlan.Refused(WriteRefusal.NoEdit), plan(hostHoldings(listOf(deleted)), request()))
        val nowhere = request(place = WritePlace.Collection(account.id()))
        assertEquals(WritePlan.Refused(WriteRefusal.NoEdit), plan(hostHoldings(), nowhere))
    }

    @Test
    fun `a device that has stopped or is not enrolled writes nothing`() {
        val removed = account.deviceRemove(device, lost = false)
        assertEquals(WritePlan.Refused(WriteRefusal.Stopped), plan(hostHoldings(listOf(removed)), request()))
        val private = request(place = WritePlace.PrivatePart)
        assertEquals(WritePlan.Refused(WriteRefusal.Stopped), plan(hostHoldings(listOf(removed)), private))
        val unenrolled = hostHoldings().copy(device = null)
        assertEquals(WritePlan.Refused(WriteRefusal.NotEnrolled), plan(unenrolled, request()))
    }

    @Test
    fun `a change names each path once and something`() {
        assertEquals(WritePlan.Refused(WriteRefusal.Empty), plan(hostHoldings(), request(set = emptyList())))
        val twice = request(set = listOf("/a", "/a"))
        assertEquals(WritePlan.Refused(WriteRefusal.PathTwice), plan(hostHoldings(), twice))
        val setAndDeleted = request(set = listOf("/a"), deleted = listOf("/a"))
        assertEquals(WritePlan.Refused(WriteRefusal.PathTwice), plan(hostHoldings(), setAndDeleted))
    }

    @Test
    fun `the private part is written under the person's statement and its one key`() {
        val view = account.entry(device, host, KeyRef.OfPrivatePart(host), item)
        val change = plan(hostHoldings(headers = listOf(view)), request(place = WritePlace.PrivatePart)).planned()
        assertEquals(host, change.auth)
        assertEquals(host, change.collection)
        assertEquals(KeyRef.OfPrivatePart(host), change.key)
        assertEquals(emptySet(), change.keyAfter)
        assertEquals(listOf(view.id), change.paths.single().names)
    }

    @Test
    fun `a device of another person does not write to this person's private part`() {
        val guest = account.personAdd()
        val guestDevice: DeviceAdd = account.deviceAdd(guest.id)
        val holdings = account.holdings(host, guestDevice, listOf(guest, guestDevice), emptyList())
        assertEquals(WritePlan.Refused(WriteRefusal.NoEdit), plan(holdings, request(place = WritePlace.PrivatePart)))
    }

    private fun base(id: Id) = StatementBase(id, host, n = 1u, prev = emptySet(), personSigned = true)
}
