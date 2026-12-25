package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.EntryOffer
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryAnswer
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.takeEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a device takes of a bundle, by index. */
class TakingTest {
    private val account = TestAccount(AccountType.Private)
    private val collection = account.create()
    private val first = account.deviceAdd(account.host)
    private val second = account.deviceAdd(account.host)
    private val third = account.deviceAdd(account.host)
    private val item = account.id()

    private fun device(
        add: DeviceAdd,
        vararg extra: Statement,
    ): Holdings {
        val statements = listOf(collection.create, first, second, third) + extra
        return account.holdings(account.host, add, statements, emptyList())
    }

    @Test
    fun `both removal checks recognize a removed signer even before their personAdd arrives`() {
        val a = TestAccount()
        val me = a.deviceAdd(a.host)
        val peer = a.deviceAdd(a.host)
        val removed = a.id()
        val beside = a.deviceAdd(removed)
        val void = a.id()
        val held = a.holdings(a.host, me, listOf(me, peer, a.personRemove(removed)), emptyList())
            .copy(keptBeside = mapOf(beside.id to beside), foundVoid = setOf(void))
        val receiver = MemoryGiveQuestions.of(held)
        val unknown = a.id()
        val absent = a.id()
        val named = mapOf(
            removed to listOf(absent),
            a.host to listOf(me.id, beside.id, void, absent),
            unknown to listOf(absent),
        )
        val expected = mapOf(a.host to listOf(absent), unknown to listOf(absent))
        assertEquals(expected, missingRemovals(receiver, named))
        assertEquals(expected, takeObjects(receiver, peer.id, named, emptyList()).missing)
    }

    @Test
    fun `a bundle whose removals the device lacks waits and is taken once they arrive`() {
        val removal = account.deviceRemove(third, lost = false)
        val entry = account.entry(second, collection, item)
        val receiver = device(first)
        val bundle = ArrivedBundle(
            removals = mapOf(account.host to listOf(removal.id)),
            entries = listOf(ArrivedEntry(ArrivedHeader.Opened(entry), withPayload = true)),
        )
        val waits = takeBundle(MemoryGiveQuestions.of(receiver), second.id, bundle)
        assertEquals(mapOf(account.host to listOf(removal.id)), waits.missing)
        val waiting = waits.objects.single()
        assertEquals(IntakeAnswer.WaitsForRemovals, waiting.answer)
        assertEquals(setOf<WaitsFor>(WaitsFor.Removal(account.host, removal.id)), waiting.waitsFor)
        assertTrue(waits.change.headers.isEmpty())

        // The removal arrives; what waits is judged again by the state now.
        val statements = takeStatements(MemoryGiveQuestions.of(receiver), listOf(removal))
        assertEquals(StatementAnswer.Take, statements.answers[removal.id])
        val now = receiver.copy(statements = statements.statements.statements)
        val again = takeObjects(
            questions = MemoryGiveQuestions.of(now),
            giver = second.id,
            removals = bundle.removals,
            objects = listOf(ArrivedObject.entry(ArrivedHeader.Opened(entry), withPayload = true)),
        )
        val taken = again.objects.single()
        assertEquals(IntakeAnswer.Take, taken.answer)
        assertEquals(HeldAs.Entry, taken.heldAs)
        assertTrue(taken.payload)
        // The same as the whole-account rule.
        val whole = takeEntry(now, DeviceAnswers.of(now), EntryOffer(entry, withPayload = true, byId = false))
        assertEquals(EntryAnswer.Take, whole.answer)
    }

    @Test
    fun `entries of one chain in one bundle are taken in any order`() {
        val one = account.entry(second, collection, item)
        val two = account.entry(second, collection, item, prev = one, replaces = setOf(one))
        val three = account.entry(second, collection, item, prev = two, replaces = setOf(two))
        val bundle = ArrivedBundle(
            removals = mapOf(),
            entries = listOf(three, one, two).map { ArrivedEntry(ArrivedHeader.Opened(it), withPayload = true) },
        )
        val taken = takeBundle(MemoryGiveQuestions.of(device(first)), second.id, bundle)
        assertEquals(listOf(IntakeAnswer.Take, IntakeAnswer.Take, IntakeAnswer.Take), taken.objects.map { it.answer })
        assertEquals(setOf(one.id, two.id, three.id), taken.change.headers)
    }

    @Test
    fun `an object woken twice is judged again once and a header taken is told to be stored`() {
        val one = account.entry(second, collection, item)
        val two = account.entry(second, collection, item, prev = one, replaces = setOf(one))
        // Two's row comes first and waits for its `prev`; one comes with it by id, then as an entry
        // with its payload: each of the two wakes two.
        val bundle = ArrivedBundle(
            entries = listOf(
                ArrivedEntry(
                    ArrivedHeader.Opened(two),
                    withPayload = true,
                    named = listOf(ArrivedNamed(ArrivedHeader.Opened(one))),
                ),
                ArrivedEntry(ArrivedHeader.Opened(one), withPayload = true),
            ),
        )
        val taken = takeBundle(MemoryGiveQuestions.of(device(first)), second.id, bundle)
        val stored = taken.objects.filter { it.heldAs != null }.map { it.id }.toSet()
        assertEquals(taken.change.headers, stored, "every header the pass is told of is stored")
        val row = taken.objects.first { it.id == two.id && it.kind == ObjectKind.Entry }
        assertEquals(IntakeAnswer.Take, row.answer)
        assertEquals(HeldAs.Entry, row.heldAs)
    }

    @Test
    fun `a header comes with an entry only where the entry names it and anything else is refused`() {
        val one = account.entry(third, collection, item)
        val two = account.entry(third, collection, item, prev = one, replaces = setOf(one))
        val unrelated = account.entry(third, collection, account.id(), prev = two)
        val entry = account.entry(second, collection, item, replaces = setOf(two))
        val row = ArrivedEntry(
            ArrivedHeader.Opened(entry),
            withPayload = true,
            named = listOf(two, one, unrelated).map { ArrivedNamed(ArrivedHeader.Opened(it)) },
        )
        val taken = takeBundle(MemoryGiveQuestions.of(device(first)), second.id, ArrivedBundle(entries = listOf(row)))
        val answers = taken.objects.associate { (it.id to it.kind) to it.answer }
        assertEquals(IntakeAnswer.Take, answers[entry.id to ObjectKind.Entry])
        // Two is named in `replaces`, and one by two: both come with the entry.
        assertEquals(IntakeAnswer.Take, answers[two.id to ObjectKind.Named])
        assertEquals(IntakeAnswer.Take, answers[one.id to ObjectKind.Named])
        assertEquals(IntakeAnswer.Refuse, answers[unrelated.id to ObjectKind.Named])
        assertTrue(unrelated.id !in taken.change.headers)
        assertEquals(4, taken.objects.size)
        // Asked for, it is an answer, and comes its own way in.
        val asked = takeBundle(
            MemoryGiveQuestions.of(device(first)),
            second.id,
            ArrivedBundle(entries = listOf(row)),
            asked = setOf(unrelated.id),
        )
        assertEquals(HeldAs.ById, asked.objects.single { it.id == unrelated.id }.heldAs)
    }

    @Test
    fun `the rows of one entry in a bundle bring together what it names`() {
        val one = account.entry(third, collection, item)
        val two = account.entry(third, collection, item, prev = one, replaces = setOf(one))
        val entry = account.entry(second, collection, item, replaces = setOf(two))
        // Two rows of the entry: the second brings a header named by one of the first.
        val rows = listOf(
            ArrivedEntry(ArrivedHeader.Opened(entry), true, named = listOf(ArrivedNamed(ArrivedHeader.Opened(two)))),
            ArrivedEntry(ArrivedHeader.Opened(entry), false, named = listOf(ArrivedNamed(ArrivedHeader.Opened(one)))),
        )
        val taken = takeBundle(MemoryGiveQuestions.of(device(first)), second.id, ArrivedBundle(entries = rows))
        assertEquals(HeldAs.ById, taken.objects.single { it.id == one.id }.heldAs)
        assertEquals(setOf(entry.id, one.id, two.id), taken.change.headers)
    }

    @Test
    fun `an erased payload offered with a header taken waits for the pass`() {
        val erased = account.entry(second, collection, item)
        val held = device(first).let {
            it.copy(headers = mapOf(erased.id to erased), payloads = emptySet(), erased = setOf(erased.id))
        }
        // Alone, the erased payload of a winning entry is taken again.
        val alone = takeBundle(MemoryGiveQuestions.of(held), second.id, ArrivedBundle(payloads = listOf(erased.id)))
        assertEquals(IntakeAnswer.Refetch, alone.objects.single().answer)
        // With a header of another item taken in the same bundle, it waits for the pass.
        val other = account.entry(second, collection, account.id())
        val bundle = ArrivedBundle(
            entries = listOf(ArrivedEntry(ArrivedHeader.Opened(other), withPayload = true)),
            payloads = listOf(erased.id),
        )
        val taken = takeBundle(MemoryGiveQuestions.of(held), second.id, bundle)
        val payload = taken.objects.single { it.kind == ObjectKind.Payload }
        assertEquals(IntakeAnswer.Wait, payload.answer)
        assertEquals(setOf<WaitsFor>(WaitsFor.Pass), payload.waitsFor)
        assertTrue(erased.id !in taken.change.payloads)
        // And in the other order, the payload judged before the header.
        val reversed = takeObjects(
            MemoryGiveQuestions.of(held),
            second.id,
            emptyMap(),
            listOf(ArrivedObject.payload(erased.id), ArrivedObject.entry(ArrivedHeader.Opened(other), true)),
        )
        assertEquals(IntakeAnswer.Wait, reversed.objects.first().answer)
        assertTrue(erased.id !in reversed.change.payloads)
    }

    @Test
    fun `a private part is taken only from an active device of the person and never by id`() {
        val part = account.entry(second, account.host, KeyRef.OfPrivatePart(account.host), item)
        val removal = account.deviceRemove(third, lost = false)
        val receiver = device(first, removal)
        val row = ArrivedEntry(ArrivedHeader.Opened(part), withPayload = true)
        val fromOwn = takeBundle(MemoryGiveQuestions.of(receiver), second.id, ArrivedBundle(entries = listOf(row)))
        assertEquals(IntakeAnswer.Take, fromOwn.objects.single().answer)
        val fromRemoved = takeBundle(MemoryGiveQuestions.of(receiver), third.id, ArrivedBundle(entries = listOf(row)))
        assertEquals(IntakeAnswer.NotOwn, fromRemoved.objects.single().answer)
        val byId = takeObjects(
            MemoryGiveQuestions.of(receiver),
            second.id,
            emptyMap(),
            listOf(ArrivedObject.named(ArrivedHeader.Opened(part))),
        )
        assertEquals(IntakeAnswer.Refuse, byId.objects.single().answer)

        val held = receiver.copy(headers = mapOf(part.id to part))
        val questions = MemoryGiveQuestions.of(held)
        assertTrue(isPayloadNotOwn(questions, third.id, part.id))
        val objects = listOf(ArrivedObject.named(ArrivedHeader.Opened(part)), ArrivedObject.payload(part.id))
        val missing = mapOf(account.host to listOf(account.id()))
        for (removals in listOf(emptyMap(), missing)) {
            val taken = takeObjects(questions, third.id, removals, objects)
            assertEquals(listOf(IntakeAnswer.NotOwn, IntakeAnswer.NotOwn), taken.objects.map { it.answer })
        }
    }

    @Test
    fun `a header whose key the device lacks is answered without its what`() {
        val shared = TestAccount(AccountType.Shareable)
        val other = shared.create()
        val guest = shared.personAdd()
        val grant = shared.grant(other, guest.id, GrantLevel.View)
        val host = shared.deviceAdd(shared.host)
        val guestDevice = shared.deviceAdd(guest.id)
        val secret = shared.create()
        val entry = shared.entry(host, secret, shared.id())
        val held = listOf(other.create, secret.create, guest, grant, host, guestDevice)
        val receiver = shared.holdings(guest.id, guestDevice, held, emptyList())
        val sealed = ArrivedHeader.Unopened(entry.id, entry.device, entry.auth, entry.prev, entry.key, entry.signed)
        val objects = listOf(ArrivedObject.named(sealed))
        val taken = takeObjects(MemoryGiveQuestions.of(receiver), host.id, emptyMap(), objects)
        assertEquals(IntakeAnswer.NoKey, taken.objects.single().answer)
        assertEquals(setOf<WaitsFor>(WaitsFor.Statement), taken.objects.single().waitsFor)
    }
}
