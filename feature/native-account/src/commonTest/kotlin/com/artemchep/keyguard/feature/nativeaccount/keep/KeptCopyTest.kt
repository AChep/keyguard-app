package com.artemchep.keyguard.feature.nativeaccount.keep

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.give.MemoryGiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.StatementsTaken
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.RebuildRules
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Kept copies, one scenario for each rule, covering when a
 * copy is fixed, what it holds, how one copy and several are read, what erasing may do beside a
 * copy, and what discarding frees.
 */
class KeptCopyTest {
    private val account = TestAccount()
    private val hostDevice = account.deviceAdd(account.host)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val guestDevice = account.deviceAdd(guest.id)
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val item = account.id()
    private val field = FieldPath(TestAccount.FIELD)

    // ---------------------------------------------------------------- when a copy is fixed

    @Test
    fun `revoking the last counting grant stops the guest's device and one of two does not`() {
        val view = account.grant(collection, guest.id, GrantLevel.View)
        val before = onGuest(also = listOf(view))

        assertEquals(emptySet(), stopped(before, account.revoke(grant, cuts = emptyMap())))
        val one = before.taking(account.revoke(grant, cuts = emptyMap()))
        assertEquals(setOf(collection.id), stopped(one, account.revoke(view, cuts = emptyMap())))
    }

    @Test
    fun `removing the person stops their device`() {
        assertEquals(setOf(collection.id), stopped(onGuest(), account.personRemove(guest.id)))
    }

    @Test
    fun `deleting the collection stops a guest's device and fixes no copy on the host's active device`() {
        val delete = account.collectionDelete(collection)

        assertEquals(setOf(collection.id), stopped(onGuest(), delete))
        assertEquals(emptySet(), stopped(onHost(), delete))
    }

    @Test
    fun `the device's own deviceRemove or deviceCut stops every collection it reads`() {
        val other = account.create()
        val otherGrant = account.grant(other, guest.id, GrantLevel.View)
        val before = onGuest(also = listOf(other.create, otherGrant))
        val both = setOf(collection.id, other.id)

        assertEquals(both, stopped(before, account.deviceRemove(guestDevice, lost = false)))
        assertEquals(both, stopped(before, account.deviceCut(guestDevice)))
    }

    @Test
    fun `a device of the host that was cut keeps a copy like anyone`() {
        val cut = account.deviceCut(hostDevice)

        assertEquals(setOf(collection.id), stopped(onHost(), cut))
        val taken = takeStatements(MemoryGiveQuestions.of(onHost()), listOf(cut))
        assertEquals(listOf(cut.id to setOf(collection.id)), taken.lossList(), "taking it lists the loss")
    }

    @Test
    fun `in a private account the device's own deviceRemove stops it too`() {
        val private = TestAccount(AccountType.Private)
        val device = private.deviceAdd(private.host)
        val own = private.create()
        val before = private.holdings(private.host, device, listOf(device, own.create), emptyList())

        assertEquals(setOf(own.id), stopped(before, private.deviceRemove(device, lost = false)))
    }

    // ---------------------------------------------------------------- several statements at once

    @Test
    fun `a revoke and a new grant taken together are a loss and its copy holds no later statement`() {
        val value = hostEntry(item)
        val before = onGuest(value)
        val revoke = account.revoke(grant, cuts = emptyMap())
        val again = account.grant(collection, guest.id, GrantLevel.Edit)

        val taken = takeStatements(MemoryGiveQuestions.of(before), listOf(revoke, again))
        assertEquals(listOf(revoke.id to setOf(collection.id)), taken.lossList())
        val loss = taken.losses.single()
        assertTrue(again.id !in loss.statements.statements, "the loss holds the statements at the revoke")
        val copy = fixCopy(loss, collection.id, before.with(taken), emptyList()) { emptySet() }.copy
        assertEquals(loss.statements.statements, copy.statements)
        assertEquals(Shown.Value(value.id), shownOf(mergedCopy(listOf(copy)), item))
    }

    @Test
    fun `a purge taken after the revoke in one call is not in the copy which keeps the item's payloads`() {
        val value = hostEntry(item)
        val before = onGuest(value)
        val revoke = account.revoke(grant, cuts = emptyMap())
        val purge = account.purge(collection, item)

        val taken = takeStatements(MemoryGiveQuestions.of(before), listOf(revoke, purge))
        assertEquals(setOf(revoke.id, purge.id), taken.taken.map { it.id }.toSet())
        val fixed = fixCopy(taken.losses.single(), collection.id, before.with(taken), emptyList()) { emptySet() }
        assertEquals(setOf(value.id), fixed.copy.payloads)
        assertEquals(emptySet(), fixed.erased.erased)
        assertTrue(ItemKey(collection.id, item) in readCopy(fixed.copy).items)
    }

    @Test
    fun `the host's active device deletes a collection and is then cut in one call - no copy of the deleted one`() {
        val other = account.create()
        val before = onHost(also = listOf(other.create))
        val delete = account.collectionDelete(collection)
        val cut = account.deviceCut(hostDevice)

        val taken = takeStatements(MemoryGiveQuestions.of(before), listOf(delete, cut))
        assertEquals(listOf(cut.id to setOf(other.id)), taken.lossList())
    }

    // ---------------------------------------------------------------- kept copy behavior

    @Test
    fun `a purge a cut-off or a collectionDelete taken after the copy was fixed changes nothing even in its maps`() {
        val value = hostEntry(item)
        val revoke = account.revoke(grant, cuts = emptyMap())
        val read = onGuest(value)
        val taken = read.taking(revoke)
        // The app hands the module maps of its own, and writes later statements into them.
        val statements = LinkedHashMap(taken.statements)
        val headers = LinkedHashMap(taken.headers)
        val lost = taken.copy(statements = statements, headers = headers)
        val loss = assertNotNull(lossBy(StatementsHeld.of(read), revoke, StatementsHeld.of(lost)))
        val copy = fixCopy(loss, collection.id, lost, emptyList()) { emptySet() }.copy
        val reading = readCopy(copy)
        val merged = mergedCopy(listOf(copy))
        val hash = copy.hashCode()

        val later = listOf(
            account.purge(collection, item),
            account.deviceCut(hostDevice, cuts = mapOf(ChainId(hostDevice.id, collection.id) to emptySet())),
            account.collectionDelete(collection),
        )
        var holdings: Holdings = lost
        for (statement in later) {
            assertEquals(emptySet(), stopped(holdings, statement), "no copy is fixed again")
            holdings = holdings.taking(statement)
            statements[statement.id] = statement
        }
        assertEquals(reading, readCopy(copy))
        assertEquals(merged, mergedCopy(listOf(copy)))
        assertEquals(hash, copy.hashCode())
        assertEquals(Shown.Value(value.id), shownOf(merged, item))
    }

    @Test
    fun `an item purged in one copy stays where another copy has it`() {
        // The first copy holds v0. The device reads again, holds v1 over it, and the host deletes
        // the item for good before the second loss: the second copy has no item, and erased v1.
        val v0 = hostEntry(item)
        val lost = onGuest(v0).taking(account.revoke(grant, cuts = emptyMap()))
        val first = fixedBy(onGuest(v0), account.revoke(grant, cuts = emptyMap()))
        val again = account.grant(collection, guest.id, GrantLevel.Edit)
        val v1 = account.entry(hostDevice, collection, item, prev = v0, replaces = setOf(v0))
        val back = lost.taking(again)
        val reading = back.copy(headers = back.headers + (v1.id to v1), payloads = back.payloads + v1.id)
            .taking(account.purge(collection, item))
        val second = fixedBy(reading, account.revoke(again, cuts = emptyMap()), earlier = listOf(first.copy))

        assertTrue(ItemKey(collection.id, item) !in readCopy(second.copy).items, "the later copy alone has no item")
        val merged = mergedCopy(listOf(first.copy, second.copy))
        assertTrue(ItemKey(collection.id, item) in merged.items)
        // v1 wins, and its payload was erased when the second copy was fixed: not received, and
        // the value the first copy showed shows with the item.
        assertEquals(Shown.NotReceived(v1.id), shownOf(merged, item))
        assertEquals(setOf(v0.id), merged.beside.getValue(fieldOf(item)).withItem)
    }

    @Test
    fun `a cut-off one copy held leaves an entry out of the merged copy also where that copy never held it`() {
        // A second guest writes w0, then w1 over it. One device of the keeper holds the cut-off
        // at w0 and never held w1; another holds w1 and never held the cut-off.
        val writer = account.personAdd()
        val writerDevice = account.deviceAdd(writer.id)
        val writerGrant = account.grant(collection, writer.id, GrantLevel.Edit)
        val w0 = writerEntry(writerDevice, writerGrant, item)
        val w1 = writerEntry(writerDevice, writerGrant, item, prev = w0, replaces = setOf(w0))
        val cutOff = account.revoke(writerGrant, cuts = mapOf(w0.chain to setOf(w0.id)))
        val secondDevice = account.deviceAdd(guest.id)
        val writing = listOf(writer, writerDevice, writerGrant, secondDevice)
        val a = fixedBy(onGuest(w0, also = writing + cutOff), account.personRemove(guest.id, last = emptySet())).copy
        val other = account.holdings(guest.id, secondDevice, guestStatements() + writing, listOf(w0, w1))
        val b = fixedBy(other, account.collectionDelete(collection)).copy

        assertEquals(w1.id, readCopy(b).current[fieldOf(item)], "w1 is current in the copy without the cut-off")
        val merged = mergedCopy(listOf(a, b))
        assertEquals(Shown.Value(w0.id), shownOf(merged, item))
        assertEquals(setOf(w1.id), merged.beside.getValue(fieldOf(item)).withItem, "it shows with the item")
    }

    @Test
    fun `the person's own entries a cut-off left out show as also there unless the current entry has seen them`() {
        val own = writerEntry(guestDevice, grant, item)
        val host = hostEntry(item)
        // Another guest's entry that a removal made void is not the keeper's own.
        val writer = account.personAdd()
        val writerDevice = account.deviceAdd(writer.id)
        val writerGrant = account.grant(collection, writer.id, GrantLevel.Edit)
        val theirs = writerEntry(writerDevice, writerGrant, item)
        val theirsVoid = listOf(writer, writerDevice, writerGrant, account.revoke(writerGrant, cuts = emptyMap()))
        val revoke = account.revoke(grant, cuts = emptyMap())
        val copy = fixedBy(onGuest(own, host, theirs, also = theirsVoid), revoke).copy
        val beside = mergedCopy(listOf(copy)).beside.getValue(fieldOf(item))

        assertEquals(EntryVerdict.Void, readCopy(copy).verdicts[theirs.id])
        assertEquals(setOf(own.id), beside.ownLeftOut)
        val over = account.entry(hostDevice, collection, item, prev = host, replaces = setOf(host, own))
        val seen = fixedBy(onGuest(own, host, over), revoke).copy
        val merged = mergedCopy(listOf(seen))
        assertEquals(Shown.Value(over.id), shownOf(merged, item))
        assertEquals(emptySet(), merged.beside.getValue(fieldOf(item)).ownLeftOut, "the current entry has seen it")
    }

    @Test
    fun `kept rows and merged copies hide a replaced edit only for a received value or deletion`() {
        val own = writerEntry(guestDevice, grant, item)
        val winner = account.entry(hostDevice, collection, item, replaces = setOf(own))
        val deletion = winner.copy(change = winner.change.copy(set = emptySet(), deleted = setOf(field)))
        val revoke = account.revoke(grant, cuts = emptyMap())

        fun check(
            held: Holdings,
            expected: Set<Id>,
        ) {
            val copy = fixedBy(held, revoke).copy
            val merged = mergedCopy(listOf(copy))
            val rules = RebuildRules(StatementsHeld.of(copy.asHoldings()))
            val excluded = rules.excludedPaths(copy.headers.values.toList(), merged.verdicts, copy.payloads)
            assertEquals(expected, merged.beside.getValue(fieldOf(item)).ownLeftOut)
            assertEquals(expected.associateWith { listOf(field) }, excluded.mapKeys { it.key.id })
        }

        check(onGuest(own, winner), emptySet())
        check(onGuest(own, deletion).copy(payloads = setOf(own.id)), emptySet())
        check(onGuest(own, winner).copy(payloads = setOf(own.id)), setOf(own.id))
        check(onGuest(own.copy(signed = false), winner).copy(payloads = emptySet()), emptySet())
    }

    @Test
    fun `a field that only the person's own entries a cut-off left out set shows them with nothing current`() {
        val path = FieldPath("notes")
        val own = account.entry(
            device = guestDevice,
            auth = grant.id,
            key = KeyRef.OfCollection(collection.key),
            item = item,
            set = setOf(path.value),
        )
        val host = hostEntry(item)
        val copy = fixedBy(onGuest(own, host), account.revoke(grant, cuts = emptyMap())).copy
        val merged = mergedCopy(listOf(copy))

        val key = FieldKey(ItemKey(collection.id, item), path)
        val answer = assertNotNull(merged.items.getValue(key.item).fields[path], "the field shows")
        assertEquals(Shown.Absent, answer.shown)
        assertEquals(null, answer.field.winner)
        assertEquals(setOf(own.id), merged.beside.getValue(key).ownLeftOut)
    }

    @Test
    fun `what the copy cannot tell shows with the item none of it as current`() {
        // A writer's chain is covered by a cut-off that names w1, which the keeper never held:
        // it cannot tell w0.
        val writer = account.personAdd()
        val writerDevice = account.deviceAdd(writer.id)
        val writerGrant = account.grant(collection, writer.id, GrantLevel.Edit)
        val w0 = writerEntry(writerDevice, writerGrant, item)
        val w1 = writerEntry(writerDevice, writerGrant, item, prev = w0, replaces = setOf(w0))
        val cutOff = account.revoke(writerGrant, cuts = mapOf(w0.chain to setOf(w1.id)))
        val host = hostEntry(item)
        val held = onGuest(w0, host, also = listOf(writer, writerDevice, writerGrant, cutOff))
        val copy = fixedBy(held, account.revoke(grant, cuts = emptyMap())).copy
        val merged = mergedCopy(listOf(copy))

        assertEquals(Shown.Value(host.id), shownOf(merged, item))
        assertEquals(setOf(w0.id), merged.beside.getValue(fieldOf(item)).cannotTell)
    }

    @Test
    fun `a value current in one copy that the merged copy cannot tell stays hidden where the winner has seen it`() {
        // One device of the keeper held w0 alone: current there. Another held the host's h over
        // w0, and a cut-off of w0's chain that names w1, which no copy holds: the merged copy
        // cannot tell w0, and h, which wins, has seen it. The entry that gives the value replaced
        // it knowingly: w0 does not show.
        val writer = account.personAdd()
        val writerDevice = account.deviceAdd(writer.id)
        val writerGrant = account.grant(collection, writer.id, GrantLevel.Edit)
        val w0 = writerEntry(writerDevice, writerGrant, item)
        val w1 = writerEntry(writerDevice, writerGrant, item, prev = w0, replaces = setOf(w0))
        val cutOff = account.revoke(writerGrant, cuts = mapOf(w0.chain to setOf(w1.id)))
        val h = account.entry(hostDevice, collection, item, replaces = setOf(w0))
        val secondDevice = account.deviceAdd(guest.id)
        val writing = listOf(writer, writerDevice, writerGrant, secondDevice)
        val one = fixedBy(onGuest(w0, also = writing), account.revoke(grant, cuts = emptyMap())).copy
        val other = account.holdings(guest.id, secondDevice, guestStatements() + writing + cutOff, listOf(w0, h))
        val two = fixedBy(other, account.collectionDelete(collection)).copy

        assertEquals(w0.id, readCopy(one).current[fieldOf(item)])
        val merged = mergedCopy(listOf(one, two))
        assertEquals(Shown.Value(h.id), shownOf(merged, item))
        val beside = merged.beside.getValue(fieldOf(item))
        assertEquals(setOf(w0.id), beside.seen)
        assertEquals(emptySet(), beside.cannotTell)
        assertEquals(emptySet(), beside.withItem)
    }

    @Test
    fun `access that comes back and is lost again makes two copies of one collection read as one`() {
        val other = account.id()
        val first = hostEntry(item)
        val gone = hostEntry(other)
        val read = onGuest(first, gone)
        val lost = read.taking(account.revoke(grant, cuts = emptyMap()))
        val again = account.grant(collection, guest.id, GrantLevel.Edit)
        val back = lost.taking(again)
        val over = account.entry(hostDevice, collection, item, prev = gone, replaces = setOf(first))
        val reading = back.copy(headers = back.headers + (over.id to over), payloads = back.payloads + over.id)
            .taking(account.purge(collection, other))

        assertEquals(setOf(collection.id), stopped(read, account.revoke(grant, cuts = emptyMap())))
        assertEquals(emptySet(), stopped(lost, again), "the copy stays while the device reads again")
        val loseAgain = account.revoke(again, cuts = emptyMap())
        assertEquals(setOf(collection.id), stopped(reading, loseAgain), "the next loss is one more copy")
        val one = fixedBy(read, account.revoke(grant, cuts = emptyMap())).copy
        val two = fixedBy(reading, loseAgain, earlier = listOf(one)).copy
        val merged = mergedCopy(listOf(one, two))
        assertEquals(setOf(ItemKey(collection.id, item), ItemKey(collection.id, other)), merged.items.keys)
        assertEquals(Shown.Value(over.id), shownOf(merged, item))
        assertEquals(setOf(first.id), merged.beside.getValue(fieldOf(item)).seen, "replaced by what is current")
        assertEquals(Shown.Value(gone.id), shownOf(merged, other), "the first copy still has the item")
    }

    @Test
    fun `the payloads of an item deleted for good before the loss are not in the copy`() {
        val purged = hostEntry(item)
        val kept = hostEntry(account.id())
        val fixed = fixedBy(
            onGuest(purged, kept, also = listOf(account.purge(collection, item))),
            account.revoke(grant, cuts = emptyMap()),
        ) { payload -> setOf(blobOf(payload)) }

        assertEquals(setOf(kept.id), fixed.copy.payloads)
        assertEquals(setOf(purged.id), fixed.erased.erased)
        assertEquals(setOf(purged.id), fixed.erased.bytesGone, "in no copy")
        assertEquals(setOf(blobOf(kept.id)), fixed.copy.blobs)
        assertTrue(purged.id in fixed.copy.headers, "headers stay")
    }

    @Test
    fun `what a copy erases when it is fixed keeps its bytes where an earlier copy or the reading holds them`() {
        val value = hostEntry(item)
        val first = fixedBy(onGuest(value), account.revoke(grant, cuts = emptyMap()))
        val again = account.grant(collection, guest.id, GrantLevel.Edit)
        val reading = onGuest(value, also = listOf(account.revoke(grant, cuts = emptyMap()), again))
            .taking(account.purge(collection, item))
        val loseAgain = account.revoke(again, cuts = emptyMap())

        val second = fixedBy(reading, loseAgain, earlier = listOf(first.copy))
        assertEquals(setOf(value.id), second.erased.erased, "erased for the new copy")
        assertEquals(setOf(value.id), second.erased.bytesKept, "the first copy holds its bytes")
        assertEquals(emptySet(), second.erased.bytesGone)
        assertEquals(setOf(value.id), fixedBy(reading, loseAgain).erased.bytesGone, "with no earlier copy they go")

        // Lost and read again in one call: the collection as the device reads it holds them.
        val purged = onGuest(value, also = listOf(account.purge(collection, item)))
        val revoke = account.revoke(grant, cuts = emptyMap())
        val taken = takeStatements(MemoryGiveQuestions.of(purged), listOf(revoke, again))
        val fixed = fixCopy(taken.losses.single(), collection.id, purged.with(taken), emptyList()) { emptySet() }
        assertEquals(setOf(value.id), fixed.erased.bytesKept)
    }

    @Test
    fun `fixing every copy of one loss at once answers as fixing each alone`() {
        val other = account.create()
        val otherGrant = account.grant(other, guest.id, GrantLevel.View)
        val purged = hostEntry(item)
        val kept = hostEntry(account.id())
        val there = account.entry(hostDevice, other, account.id())
        val also = listOf(other.create, otherGrant, account.purge(collection, item))
        val read = onGuest(purged, kept, there, also = also)
        val remove = account.deviceRemove(guestDevice, lost = false)
        val loss = assertNotNull(loss(read, remove))
        val after = read.taking(remove)
        val blobsOf: (Id) -> Set<Id> = { payload -> setOf(blobOf(payload)) }
        // An earlier copy of the test's collection that holds the purged item's payload.
        val first = fixedBy(onGuest(purged), account.revoke(grant, cuts = emptyMap())).copy
        val earlier = mapOf(collection.id to listOf(first))

        val checked = mutableListOf<Id>()
        val all = fixCopies(loss, after, heldEarlier = { id ->
            checked += id
            id in first.payloads
        }, blobsOf = blobsOf)
        assertEquals(listOf(purged.id), checked)
        assertEquals(listOf(collection.id, other.id).sorted(), all.keys.toList())
        all.forEach { (id, fixed) ->
            assertEquals(fixCopy(loss, id, after, earlier[id].orEmpty(), blobsOf), fixed, "$id")
        }
        assertEquals(setOf(purged.id), all.getValue(collection.id).erased.bytesKept)
        assertEquals(setOf(blobOf(there.id)), all.getValue(other.id).copy.blobs)
    }

    @Test
    fun `the merged copy holds the checked form of a header or a statement whatever the order of the copies`() {
        val value = hostEntry(item)
        val checked = fixedBy(onGuest(value), account.revoke(grant, cuts = emptyMap())).copy
        val uncheckedHeader = checked.with(headers = checked.headers + (value.id to value.copy(signed = false)))
        val create = collection.create
        val uncheckedCreate = Create(create.base.copy(personSigned = false), KeysPart.Empty)
        val uncheckedStatement = checked.with(statements = checked.statements + (create.id to uncheckedCreate))

        for (unchecked in listOf(uncheckedHeader, uncheckedStatement)) {
            val one = mergedCopy(listOf(unchecked, checked))
            val other = mergedCopy(listOf(checked, unchecked))
            assertEquals(one, other)
            assertEquals(Shown.Value(value.id), shownOf(one, item))
        }
    }

    @Test
    fun `a copy read alone answers as the device did where a cut-off names a header of another collection`() {
        // A writer writes wB in another collection and wA here; the cut-off of wA's chain names
        // wB alone, which the keeper holds: the cut-off is complete, and wA is void.
        val other = account.create()
        val otherGrant = account.grant(other, guest.id, GrantLevel.View)
        val writer = account.personAdd()
        val writerDevice = account.deviceAdd(writer.id)
        val writerGrant = account.grant(collection, writer.id, GrantLevel.Edit)
        val writerOther = account.grant(other, writer.id, GrantLevel.Edit)
        val wB = account.entry(writerDevice, writerOther.id, KeyRef.OfCollection(other.key), account.id())
        val wA = writerEntry(writerDevice, writerGrant, item)
        val cutOff = account.revoke(writerGrant, cuts = mapOf(wA.chain to setOf(wB.id)))
        val writing = listOf(other.create, otherGrant, writer, writerDevice, writerGrant, writerOther, cutOff)
        val read = onGuest(wA, wB, also = writing)
        val revoke = account.revoke(grant, cuts = emptyMap())
        val atLoss = read.taking(revoke)

        assertEquals(EntryVerdict.Void, DeviceAnswers.of(atLoss).headers.verdicts[wA.id])
        val copy = fixedBy(read, revoke).copy
        assertEquals(EntryVerdict.Void, readCopy(copy).verdicts[wA.id])
        assertTrue(wB.id in copy.headers, "the header the cut-off names")
        assertTrue(wB.id !in copy.payloads, "not its payload")
    }

    // ---------------------------------------------------------------- erasing beside a copy

    @Test
    fun `a device that has stopped erases nothing`() {
        val first = hostEntry(item)
        val second = account.entry(hostDevice, collection, item, prev = first, replaces = setOf(first))
        val stopped = onGuest(first, second).taking(account.deviceRemove(guestDevice, lost = false))

        assertTrue(rebuild(stopped).items.values.all { it.payloads.values.all(Set<ErasingRow>::isEmpty) })
    }

    @Test
    fun `no device erases anything of a collection it no longer reads`() {
        val first = hostEntry(item)
        val second = account.entry(hostDevice, collection, item, prev = first, replaces = setOf(first))
        val reading = onGuest(first, second)
        val lost = reading.taking(account.revoke(grant, cuts = emptyMap()))

        assertEquals(setOf(ErasingRow.Replaced), payloadRows(reading, first), "due while it reads")
        assertEquals(emptySet(), payloadRows(lost, first))
    }

    @Test
    fun `a payload due for the collection as the device reads it again keeps its bytes while a copy holds it`() {
        val first = hostEntry(item)
        val read = onGuest(first)
        val lost = read.taking(account.revoke(grant, cuts = emptyMap()))
        val copy = fixedBy(read, account.revoke(grant, cuts = emptyMap())) { payload -> setOf(blobOf(payload)) }.copy
        val back = lost.taking(account.grant(collection, guest.id, GrantLevel.Edit))
        val second = account.entry(hostDevice, collection, item, prev = first, replaces = setOf(first))
        val reading = back.copy(headers = back.headers + (second.id to second), payloads = back.payloads + second.id)

        assertEquals(setOf(ErasingRow.Replaced), payloadRows(reading, first))
        val answers = DeviceAnswers.of(reading)
        val erased = erase(reading, answers.state, answers.headers, answers.fields)
        assertEquals(setOf(first.id), erased.answer, "erased for the collection as it reads it")
        val bytes = erasedBytes(erased.answer, copy.payloads::contains)
        assertEquals(setOf(first.id), bytes.bytesKept)
        assertEquals(emptySet(), bytes.bytesGone)
        assertEquals(setOf(first.id), erasedBytes(erased.answer) { false }.bytesGone, "with no copy they go")
        assertEquals(setOf(blobOf(first.id)), blobsKept(listOf(copy)))
    }

    // ---------------------------------------------------------------- discarding

    @Test
    fun `discarding frees what only the copies held`() {
        val first = hostEntry(item)
        val read = onGuest(first)
        val lost = read.taking(account.revoke(grant, cuts = emptyMap()))
        val copy = fixedBy(read, account.revoke(grant, cuts = emptyMap())) { payload -> setOf(blobOf(payload)) }.copy

        val all = CollectionParts(setOf(first.id), setOf(first.id), setOf(blobOf(first.id)))
        assertEquals(all, discard(listOf(copy), lost, emptyList()) { payload -> setOf(blobOf(payload)) })
    }

    @Test
    fun `discarding frees nothing the device's reading of the collection uses`() {
        val first = hostEntry(item)
        val kept = hostEntry(account.id())
        val read = onGuest(first, kept)
        val lost = read.taking(account.revoke(grant, cuts = emptyMap()))
        val copy = fixedBy(read, account.revoke(grant, cuts = emptyMap())) { payload -> setOf(blobOf(payload)) }.copy
        val back = lost.taking(account.grant(collection, guest.id, GrantLevel.Edit))
        // The device reads again, and erased the payload of `first` for that reading.
        val reading = back.copy(payloads = back.payloads - first.id, erased = back.erased + first.id)

        val freed = discard(listOf(copy), reading, emptyList()) { payload -> setOf(blobOf(payload)) }
        assertEquals(CollectionParts(emptySet(), setOf(first.id), setOf(blobOf(first.id))), freed)
    }

    @Test
    fun `discarding frees no blob another collection's reading or another copy uses`() {
        // A payload of each collection lists the same blob.
        val other = account.create()
        val otherGrant = account.grant(other, guest.id, GrantLevel.View)
        val here = hostEntry(item)
        val there = account.entry(hostDevice, other, account.id())
        val blob = blobOf(here.id)
        val blobsOf: (Id) -> Set<Id> = { setOf(blob) }
        val read = onGuest(here, there, also = listOf(other.create, otherGrant))
        val revoke = account.revoke(grant, cuts = emptyMap())
        val lost = read.taking(revoke)
        val copy = fixedBy(read, revoke, blobsOf = blobsOf).copy

        val alone = discard(listOf(copy), lost, emptyList(), blobsOf)
        assertEquals(emptySet(), alone.blobs, "the other collection reads it")
        val revokeOther = account.revoke(otherGrant, cuts = emptyMap())
        val lostBoth = lost.taking(revokeOther)
        val otherCopy = fixCopy(assertNotNull(loss(lost, revokeOther)), other.id, lostBoth, emptyList(), blobsOf).copy
        val beside = discard(listOf(copy), lostBoth, listOf(otherCopy), blobsOf)
        assertEquals(emptySet(), beside.blobs, "the other copy holds it")
        assertEquals(setOf(blob), discard(listOf(copy), lostBoth, emptyList(), blobsOf).blobs, "nothing else uses it")
    }

    @Test
    fun `discarding frees no header a cut-off the device holds names nor one another copy holds`() {
        val other = account.create()
        val otherGrant = account.grant(other, guest.id, GrantLevel.View)
        val writer = account.personAdd()
        val writerDevice = account.deviceAdd(writer.id)
        val writerGrant = account.grant(collection, writer.id, GrantLevel.Edit)
        val writerOther = account.grant(other, writer.id, GrantLevel.Edit)
        val wB = account.entry(writerDevice, writerOther.id, KeyRef.OfCollection(other.key), account.id())
        val wA = writerEntry(writerDevice, writerGrant, item)
        val cutOff = account.revoke(writerGrant, cuts = mapOf(wA.chain to setOf(wB.id)))
        val writing = listOf(other.create, otherGrant, writer, writerDevice, writerGrant, writerOther, cutOff)
        val read = onGuest(wA, wB, also = writing)
        val revoke = account.revoke(grant, cuts = emptyMap())
        val copy = fixedBy(read, revoke).copy
        val lost = read.taking(revoke)
        val revokeOther = account.revoke(otherGrant, cuts = emptyMap())
        val lostBoth = lost.taking(revokeOther)
        val otherLoss = assertNotNull(loss(lost, revokeOther))
        val otherCopy = fixCopy(otherLoss, other.id, lostBoth, emptyList()) { emptySet() }.copy

        assertEquals(emptySet(), discard(listOf(otherCopy), lostBoth, listOf(copy)) { emptySet() }.headers)
        // Neither collection is read and no other copy is kept: the cut-off still names wB.
        assertEquals(setOf(wA.id), discard(listOf(copy), lostBoth, emptyList()) { emptySet() }.headers)
    }

    // ---------------------------------------------------------------- helpers

    private fun guestStatements(): List<Statement> = listOf(hostDevice, collection.create, guest, guestDevice, grant)

    private fun onGuest(
        vararg headers: EntryHeader,
        also: List<Statement> = emptyList(),
    ): Holdings = account.holdings(guest.id, guestDevice, guestStatements() + also, headers.toList())

    private fun onHost(also: List<Statement> = emptyList()): Holdings =
        account.holdings(account.host, hostDevice, guestStatements() + also, emptyList())

    private fun hostEntry(item: Id): EntryHeader = account.entry(hostDevice, collection, item)

    private fun writerEntry(
        device: DeviceAdd,
        grant: Grant,
        item: Id,
        prev: EntryHeader? = null,
        replaces: Set<EntryHeader> = emptySet(),
    ): EntryHeader = account.entry(
        device = device,
        auth = grant.id,
        key = KeyRef.OfCollection(collection.key),
        item = item,
        prev = prev,
        replaces = replaces,
    )

    private fun fieldOf(item: Id) = FieldKey(ItemKey(collection.id, item), field)

    private fun shownOf(
        merged: MergedCopy,
        item: Id,
    ): Shown? = merged.items[ItemKey(collection.id, item)]?.fields?.get(field)?.shown

    /** The loss by [statement], taken by a device that holds [before]. */
    private fun loss(
        before: Holdings,
        statement: Statement,
    ): Loss? = lossBy(StatementsHeld.of(before), statement, StatementsHeld.of(before.taking(statement)))

    private fun stopped(
        before: Holdings,
        statement: Statement,
    ): Set<Id> = loss(before, statement)?.collections.orEmpty()

    /** The copy of the test's collection that taking [statement] on [before] fixes. */
    private fun fixedBy(
        before: Holdings,
        statement: Statement,
        earlier: List<KeptCopy> = emptyList(),
        blobsOf: (Id) -> Set<Id> = { emptySet() },
    ): FixedCopy {
        val loss = assertNotNull(loss(before, statement), "a loss")
        return fixCopy(loss, collection.id, before.taking(statement), earlier, blobsOf)
    }

    private fun payloadRows(
        holdings: Holdings,
        entry: EntryHeader,
    ): Set<ErasingRow> = rebuild(holdings).items.getValue(ItemKey(collection.id, entry.change.item))
        .payloads.getValue(entry.id)

    /** A blob of each payload, named after it. */
    private fun blobOf(payload: Id): Id = Id.of(byteArrayOf(BLOB) + payload.toByteArray())

    private companion object {
        const val BLOB: Byte = 0x7b
    }
}

/** What the device holds after it took [statement], which it must take. */
private fun Holdings.taking(statement: Statement): Holdings {
    val taken = takeStatement(this, statement)
    check(taken.answer == StatementAnswer.Take) {
        "The device does not take the ${statement::class.simpleName}: ${taken.answer}"
    }
    return taken.holdings
}

/** What the device holds after `takeStatements` gave [taken]: taking statements changes no header. */
private fun Holdings.with(taken: StatementsTaken): Holdings = copy(
    statements = taken.statements.statements,
    keptBeside = taken.statements.keptBeside,
    foundVoid = taken.statements.foundVoid,
)

/** Each loss, by its statement and the collections it stopped. */
private fun StatementsTaken.lossList(): List<Pair<Id, Set<Id>>> = losses.map { it.statement to it.collections }

/** [this] copy with [statements] and [headers] in place of its own. */
private fun KeptCopy.with(
    statements: Map<Id, Statement> = this.statements,
    headers: Map<Id, EntryHeader> = this.headers,
) = KeptCopy(account, person, device, collection, statements, keptBeside, headers, payloads, blobs)
