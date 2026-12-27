package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemMade
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemRead
import com.artemchep.keyguard.feature.nativeaccount.codec.MAILBOX_SIGNED_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItem
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.codec.TableNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.endsOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.VaultIconChange
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.write.REMOVAL_LIMIT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What a giver leaves a device not online, and for whom; what a receiver takes of an item. */
@Suppress("TooManyFunctions") // One test for each way an item is left or taken.
class MailboxTest {
    private val account = TestAccount(AccountType.Shareable, idSize = 32)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val giver = account.deviceAdd(account.host)
    private val hostB = account.deviceAdd(account.host)
    private val hostC = account.deviceAdd(account.host)
    private val hostD = account.deviceAdd(account.host)
    private val guestA = account.deviceAdd(guest.id)
    private val guestB = account.deviceAdd(guest.id)
    private val guestC = account.deviceAdd(guest.id)
    private val guestGone = account.deviceAdd(guest.id)
    private val gone = account.deviceRemove(guestGone, lost = false)
    private val statements: List<Statement> = listOf(collection.create, guest, grant) +
        listOf(giver, hostB, hostC, hostD, guestA, guestB, guestC, guestGone, gone)

    /**
     * Statements of 1,890 bytes or of [statementSize], headers of 413, payloads of 300 or of
     * [payloadSize], each starting with its id; none of [gone], whose bytes the app no longer has.
     */
    private class Objects(
        private val payloadSize: Map<Id, Int> = emptyMap(),
        private val statementSize: Map<Id, Int> = emptyMap(),
        private val gone: Set<Id> = emptySet(),
    ) : ObjectBytes {
        private fun of(
            id: Id,
            size: Int,
        ) = PublicBytes(id.toByteArray() + ByteArray(size - id.toByteArray().size)).takeIf { id !in gone }

        override fun statement(id: Id) = of(id, statementSize[id] ?: 1_890)

        override fun header(id: Id) = of(id, 413)

        override fun payload(id: Id) = of(id, payloadSize[id] ?: 300)
    }

    /** The questions of [inner], counting the headers read, one by one or as lists. */
    private class Counting(private val inner: GiveQuestions) : GiveQuestions by inner {
        var reads = 0

        override fun header(id: Id): HeldHeader? = inner.header(id).also { reads++ }

        override fun chain(chain: ChainId): List<HeldHeader> = inner.chain(chain).also { reads += it.size }

        override fun links(chain: ChainId): Map<Id, Id?>? = inner.links(chain)?.also { reads += it.size }

        override fun following(id: Id): List<HeldHeader> = inner.following(id).also { reads += it.size }

        override fun naming(id: Id): List<HeldHeader> = inner.naming(id).also { reads += it.size }
    }

    /** A second guest, with a grant, a device that writes, and one it removed. */
    private inner class Other {
        val person = account.personAdd()
        val grant = account.grant(collection, person.id, GrantLevel.Edit)
        val device = account.deviceAdd(person.id)
        val goneDevice = account.deviceAdd(person.id)
        val removal = account.deviceRemove(goneDevice, lost = false)
        val statements: List<Statement> = listOf(person, grant, device, goneDevice, removal)
    }

    /** What [holdings] hold after taking [statements] (`takeStatements`), as the app writes it. */
    private fun after(
        holdings: Holdings,
        statements: List<Statement>,
    ): Holdings {
        val taken = takeStatements(MemoryGiveQuestions.of(holdings), statements).statements
        return holdings.copy(
            statements = taken.statements,
            keptBeside = taken.keptBeside,
            foundVoid = taken.foundVoid,
        )
    }

    private fun holdings(
        device: DeviceAdd = giver,
        headers: List<EntryHeader> = emptyList(),
        extra: List<Statement> = emptyList(),
    ): Holdings = account.holdings(
        person = if (device.by == guest.id) guest.id else account.host,
        device = device,
        statements = statements + extra,
        headers = headers,
    )

    private fun PublicBytes.id(): Id = Id.of(toByteArray().copyOf(32))

    /** Every bundle made into an item, sealed and opened again: it is within the limits and reads back. */
    private fun assertItems(
        leaving: Leaving,
        to: Id,
    ) {
        val fixture = CodecFixture()
        val keys = SealingKeys.of(fixture.primitives, bytes(30, 32))
        leaving.items.forEach { left ->
            // The objects here are not the format's bytes: each header names the deviceAdd it comes with.
            val items = MailboxItems(fixture.primitives, TableNaming(fixture.primitives).with(left.bundle))
            val made = items.make(account.host, giver.id, to, left.bundle, fixture.deviceKey, keys.publicKey)
            val bytes = assertIs<ItemMade.Made>(made, "${left.entries.size} entries").bytes
            assertTrue(bytes.size <= OBJECT_LIMIT)
            val opened = items.openItem(bytes, keys, account.host, giver.id, to, fixture.devicePublicKey)
            assertEquals(MailboxItem(account.host, giver.id, to, left.bundle), (opened as ItemRead.Ok).value)
        }
    }

    @Test
    fun `items go to the two devices of each person met most recently and to devices no longer active`() {
        val met = mapOf(hostB.id to 100L, hostC.id to 300L, hostD.id to 200L, guestB.id to 50L, guestC.id to 10L)
        val receivers = mailboxReceivers(StatementsHeld.of(holdings()), met::get, now = 300L)
        val host = listOf(hostC.id, hostD.id)
        val guests = listOf(guestB.id, guestC.id)
        assertEquals(if (account.host < guest.id) host + guests else guests + host, receivers.active)
        assertEquals(listOf(guestGone.id), receivers.notActive)
        // Never met: the lower id goes first, and alone, since the second was not met lately.
        val never = mailboxReceivers(StatementsHeld.of(holdings()), { null }, now = 300L)
        assertTrue(giver.id !in never.all)
        assertEquals(listOf(hostB.id), never.active.filter { it in listOf(hostB.id, hostC.id, hostD.id) })
    }

    @Test
    fun `a person's second device is left items only if met within three days`() {
        val day = 24L * 60 * 60 * 1000
        val now = 30 * day
        // C in regular use, D met a week ago: C alone. A guest device met today still goes first.
        val met = mapOf(hostC.id to now - day, hostD.id to now - 7 * day, guestB.id to now - 10 * day, guestC.id to now)
        val receivers = mailboxReceivers(StatementsHeld.of(holdings()), met::get, now)
        assertEquals(listOf(hostC.id), receivers.active.filter { it in listOf(hostB.id, hostC.id, hostD.id) })
        // The first device goes however long ago it was met.
        assertEquals(listOf(guestC.id), receivers.active.filter { it in listOf(guestB.id, guestC.id) })
        // Met exactly three days ago: still the second.
        val edge = met + (hostD.id to now - MAILBOX_LATER_DEVICE_MET_MILLIS)
        val both = mailboxReceivers(StatementsHeld.of(holdings()), edge::get, now)
        assertEquals(listOf(hostC.id, hostD.id), both.active.filter { it in listOf(hostB.id, hostC.id, hostD.id) })
    }

    /**
     * Whether one device is left items is the rule of [mailboxActiveReceivers], asked of its
     * person's active devices alone ([GiverState.activeOf]): when each of them was met is all it
     * reads, by any recency, and no other device costs anything.
     */
    @Test
    fun `whether one device is left items is asked of its person's active devices alone`() {
        val state = GiverState.of(StatementsHeld.of(holdings()), TEST_ENDS_PRIMITIVES)
        val devices = state.state.devices
        val active = devices.filterValues { it.active }.keys
        val byPerson = active.groupBy { devices.getValue(it).person }.mapValues { it.value.sorted() }
        assertEquals(byPerson, state.activeByPerson)
        val day = 24L * 60 * 60 * 1000
        val now = 30 * day
        val met = mapOf(hostB.id to now - day, hostC.id to now, hostD.id to now - 7 * day, guestB.id to now - 2 * day)
        listOf(met, emptyMap(), met.mapValues { now }).forEach { lastMet ->
            val chosen = mailboxActiveReceivers(state, lastMet::get, now).toSet()
            devices.keys.forEach { device ->
                val asked = mutableSetOf<Id>()
                val answer = isMailboxActiveReceiver(state, device, {
                    asked += it
                    lastMet[it]
                }, now)
                assertEquals(device in chosen, answer, "$device")
                val person = devices.getValue(device).person
                assertTrue(asked.all { it in state.activeOf(person) }, "$device asked $asked")
            }
        }
    }

    @Test
    fun `an item holds the statements first then each entry with what comes with it and the removals it names`() {
        val other = Other()
        // Two writers: the header that comes with the entry is the other guest's.
        val first = account.entry(other.device, collection, account.id(), auth = other.grant.id)
        val second = account.entry(guestA, collection, account.id(), replaces = setOf(first), auth = grant.id)
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(first, second), extra = other.statements))
        val leaving = leaveItems(questions, Objects(), hostB.id, listOf(grant.id, gone.id), listOf(second.id))
        assertEquals(1, leaving.items.size)
        val item = leaving.items.single()
        // The host's first, then the guest's removal before the rest.
        assertEquals(listOf(grant.id, gone.id), item.statements)
        assertEquals(listOf(second.id), item.entries)
        val row = item.bundle.entries.single()
        assertEquals(second.id, row.header.id())
        assertEquals(guestA.id, row.deviceAdd?.id())
        assertTrue(row.payload != null)
        assertEquals(listOf(first.id), row.named.map { it.header.id() })
        assertEquals(listOf(other.device.id), row.named.map { it.deviceAdd?.id() })
        val removals = mapOf(guest.id to listOf(gone.id), other.person.id to listOf(other.removal.id))
        assertEquals(removals, item.bundle.removals)
        assertEquals(endsToward(questions, hostB.id), item.bundle.ends)
        assertTrue(leaving.endsLeft)
        assertItems(leaving, hostB.id)
    }

    @Test
    fun `a device that is not active is left its removal alone and nothing of a collection`() {
        val entry = account.entry(guestA, collection, account.id(), auth = grant.id)
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(entry)))
        val leaving = leaveItems(questions, Objects(), guestGone.id, listOf(grant.id, gone.id), listOf(entry.id))
        assertEquals(listOf(gone.id), leaving.items.single().statements)
        assertEquals(Bundle(statements = listOfNotNull(Objects().statement(gone.id))), leaving.items.single().bundle)
        assertEquals(listOf(grant.id, entry.id), leaving.notLeft)
        assertTrue(!leaving.endsLeft)
    }

    @Test
    fun `a private part is left only for an active device of its person`() {
        val part = account.entry(giver, account.host, KeyRef.OfPrivatePart(account.host), account.id())
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(part)))
        val toGuest = leaveItems(questions, Objects(), guestA.id, emptyList(), listOf(part.id), withEnds = false)
        assertEquals(listOf(part.id), toGuest.notLeft)
        assertTrue(toGuest.items.isEmpty())
        val toOwn = leaveItems(questions, Objects(), hostB.id, emptyList(), listOf(part.id), withEnds = false)
        assertEquals(listOf(part.id), toOwn.items.single().entries)
    }

    @Test
    fun `a shared image only goes in the same item as its decision when it fits`() {
        val icon = PublicBytes(ByteArray(2_064))
        val change = account.settings(1uL).copy(icon = VaultIconChange(account.id()))
        val after = account.settings(1uL)
        val questions = MemoryGiveQuestions.of(holdings(extra = listOf(change, after)))
        val objects = Objects(statementSize = mapOf(change.id to 24_000))
        val bytes = object : ObjectBytes by objects {
            override fun vaultIcon() = icon
        }
        val owed = listOf(giver.id, change.id, after.id)
        val budget = MailboxBudget(32_768, 100_000)
        val items = leaveItems(questions, bytes, hostB.id, owed, emptyList(), withEnds = false, budget = budget).items
        assertEquals(owed.map { listOf(it) }, items.map { it.statements })
        assertTrue(items.all { it.bundle.icons.isEmpty() })

        val decision = listOf(change.id)
        val tight = leaveItems(questions, bytes, hostB.id, decision, emptyList(), false, budget = budget)
        val alone = tight.items.single()
        assertEquals(decision, alone.statements)
        assertTrue(alone.bundle.icons.isEmpty())
        val roomy = leaveItems(questions, bytes, hostB.id, decision, emptyList(), withEnds = false)
        assertEquals(alone.bundle.copy(icons = listOf(icon)), roomy.items.single().bundle)
    }

    @Test
    fun `a later decision is not anticipated by a page of older changes or an unfitted decision`() {
        val old = account.settings(1uL).copy(icon = VaultIconChange(null))
        val latest = account.settings(1uL).let {
            it.copy(base = it.base.copy(n = old.base.n + 1uL), icon = VaultIconChange(account.id()))
        }
        val questions = MemoryGiveQuestions.of(holdings(extra = listOf(old, latest)))
        val objects = Objects(statementSize = mapOf(latest.id to 40_000))
        val bytes = object : ObjectBytes by objects {
            override fun vaultIcon(): PublicBytes = error("The current decision has not gone yet")
        }
        val budget = MailboxBudget(32_768, 100_000)
        for (ids in listOf(emptyList(), listOf(old.id), listOf(latest.id))) {
            val page = leaveItems(questions, bytes, hostB.id, ids, emptyList(), budget = budget)
            assertTrue(page.endsLeft)
            assertTrue(page.items.all { it.bundle.icons.isEmpty() })
        }
    }

    @Test
    fun `smaller item and slot limits account for padding and whole dependencies`() {
        assertEquals(28_668, MailboxBudget(32_768, 100_000).signedLimit)
        assertEquals(28_668, MailboxBudget(100_000, 32_768).signedLimit)
        assertEquals(28_668, MailboxBudget(100_000, 100_000, 34_384).signedLimit)
        assertEquals(MAILBOX_SIGNED_LIMIT, MailboxBudget.Full.signedLimit)
        val entries = List(10) { account.entry(guestA, collection, account.id(), auth = grant.id) }
        val questions = MemoryGiveQuestions.of(holdings(headers = entries))
        val bytes = Objects(entries.associate { it.id to 7_000 })
        val owed = entries.map { it.id }
        val small = MailboxBudget(32_768, 100_000)
        val split = leaveItems(questions, bytes, hostB.id, emptyList(), owed, budget = small)
        assertTrue(split.items.size > 1)
        assertEquals(owed, split.items.flatMap { it.entries })
        split.items.forEach {
            val size = MailboxItems.signedSize(account.host, giver.id, hostB.id, it.bundle)
            assertTrue(MailboxItems.sealedSize(size) <= small.wireLimit)
        }
        val tiny = MailboxBudget(1_024, 100_000)
        val none = leaveItems(questions, bytes, hostB.id, emptyList(), owed, asks = owed, budget = tiny)
        assertTrue(none.items.isEmpty() && none.asksLeft.isEmpty() && !none.endsLeft)
        assertEquals(owed, none.bySession)
        val letter = letterItems(questions, bytes, guestGone.id, budget = tiny)
        assertTrue(letter.items.isEmpty())
        assertEquals(listOf(gone.id), letter.blockedBySize)
    }

    @Test
    fun `a removal exceeding the protocol limit cannot be delivered on any queue`() {
        val questions = MemoryGiveQuestions.of(holdings())
        val bytes = Objects(statementSize = mapOf(gone.id to MAILBOX_SIGNED_LIMIT))
        for (budget in listOf(MailboxBudget.Full, MailboxBudget(1_024, 1_024))) {
            val letter = letterItems(questions, bytes, guestGone.id, budget = budget)
            assertTrue(letter.items.isEmpty())
            assertTrue(letter.blockedBySize.isEmpty())
            assertEquals(listOf(gone.id), letter.notLeft)
        }
    }

    @Test
    fun `only removals that shut someone out are advertised under their signer`() {
        val cut = account.deviceCut(guestA)
        val revoke = account.revoke(grant, emptyMap())
        val remove = account.personRemove(guest.id)
        val other = listOf(
            account.settings(2uL),
            account.purge(collection, account.id()),
            account.collectionDelete(collection),
        )
        val state = MemoryGiveQuestions.of(holdings(extra = listOf(cut, revoke, remove) + other)).giverState()

        assertEquals(
            mapOf(account.host to listOf(cut.id, revoke.id, remove.id), guest.id to listOf(gone.id)),
            state.removalsOf(setOf(guest.id)),
        )
    }

    @Test
    fun `upgrade notices travel alone in order and stay owed when the relay cannot fit them`() {
        val to3 = account.settings(3uL)
        val to2 = account.settings(2uL)
        val unchanged = account.settings(1uL)
        val questions = MemoryGiveQuestions.of(holdings(extra = listOf(to3, unchanged, to2)))
        val state = GiverState(questions.giverState().statements, TEST_ENDS_PRIMITIVES, implemented = 3uL)
        val ids = listOf(to3.id, guest.id, unchanged.id, to2.id)
        val changes = listOf(to2.id, to3.id)
        val mail = leaveItems(questions, Objects(), hostB.id, ids, emptyList(), giverState = state)
        assertEquals(changes, mail.items.take(2).map { it.bundle.statements.single().id() })
        assertTrue(mail.items.take(2).all { it.bundle.ends.isEmpty })
        val ordinary = setOf(guest.id, unchanged.id)
        assertTrue(mail.items.any { it.statements.toSet() == ordinary })
        val blocked = leaveItems(
            questions,
            Objects(),
            hostB.id,
            ids,
            emptyList(),
            giverState = state,
            budget = MailboxBudget(1_024, 1_024),
        )
        assertEquals(changes, blocked.blockedBySize)
        assertEquals(ordinary, blocked.bySession.toSet())
        val page = owedByEnds(questions, hostB.id, Ends.None, 0, 1, giverState = state, place = RepairPlace())
        assertEquals(listOf(to2.id), page.statements)
        val plan = planHandOver(questions, hostB.id, Ends.None, giverState = state)
        val slice = plan.slice(questions, giverState = state)
        assertEquals(changes.toSet(), slice.transitions)
        val bundles = slice.toBundles(Objects())
        val notices = bundles.filter { item -> item.statements.any { it.id() in changes } }
        assertEquals(changes, notices.map { it.statements.single().id() })
        assertTrue(notices.all { it == Bundle(statements = it.statements) })
    }

    @Test
    fun `a statement on the padding boundary gets its exact signed size checked`() {
        val budget = MailboxBudget(32_768, 32_768)
        val questions = MemoryGiveQuestions.of(holdings())
        fun leave(length: Int) = leaveItems(
            questions,
            Objects(statementSize = mapOf(guest.id to length)),
            hostB.id,
            listOf(guest.id),
            emptyList(),
            withEnds = false,
            budget = budget,
        )
        val sample = leave(10_000).items.single().bundle
        val overhead = MailboxItems.signedSize(account.host, giver.id, hostB.id, sample) - 10_000
        val length = budget.signedLimit - overhead
        assertEquals(listOf(guest.id), leave(length).items.single().statements)
        assertEquals(listOf(guest.id), leave(length + 1).bySession)
    }

    @Test
    fun `entries fill as few items as hold them and one that does not fit goes by session`() {
        var prev: EntryHeader? = null
        val entries = (0 until 300).map {
            account.entry(guestA, collection, account.id(), prev = prev, auth = grant.id).also { prev = it }
        }
        val big = account.entry(hostB, collection, account.id())
        val sizes = entries.associate { it.id to 1_500 } + (big.id to 229_000)
        val questions = MemoryGiveQuestions.of(holdings(headers = entries + big))
        val owed = listOf(big.id) + entries.map { it.id }
        val leaving = leaveItems(questions, Objects(sizes), hostB.id, emptyList(), owed)
        assertEquals(listOf(big.id), leaving.bySession)
        assertEquals(entries.map { it.id }, leaving.items.flatMap { it.entries })
        // Each row is about 1,960 bytes, and their writer's deviceAdd goes once in each item:
        // 114 fit an item with that deviceAdd and the removal they name.
        assertEquals(3, leaving.items.size)
        assertEquals(listOf(114, 114, 72), leaving.items.map { it.entries.size })
        leaving.items.forEach { item ->
            assertEquals(mapOf(guest.id to listOf(gone.id)), item.bundle.removals)
            val size = MailboxItems.signedSize(account.host, giver.id, hostB.id, item.bundle)
            assertTrue(size <= MAILBOX_SIGNED_LIMIT)
        }
        assertItems(leaving, hostB.id)
    }

    @Test
    fun `an item of ends alone shows what the giver holds`() {
        val entry = account.entry(guestA, collection, account.id(), auth = grant.id)
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(entry)))
        val leaving = leaveItems(questions, Objects(), hostB.id, emptyList(), emptyList())
        val ends = endsToward(questions, hostB.id)
        assertTrue(!ends.isEmpty)
        assertEquals(listOf(LeftItem(Bundle(ends = ends), emptyList(), emptyList())), leaving.items)
        assertItems(leaving, hostB.id)
    }

    @Test
    fun `what a device is owed is what the ends it showed lack the entries at most a limit`() {
        val first = account.entry(guestA, collection, account.id(), auth = grant.id)
        val second = account.entry(guestA, collection, account.id(), prev = first, auth = grant.id)
        val third = account.entry(guestA, collection, account.id(), prev = second, auth = grant.id)
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(first, second, third)))
        // The receiver holds the first entry, and neither the guest's removal nor the third device of the host.
        val lacking = account.holdings(
            person = account.host,
            device = hostB,
            statements = statements - gone - hostD,
            headers = listOf(first),
        )
        val shown = endsToward(MemoryGiveQuestions.of(lacking), giver.id)
        val owed = owedByEnds(questions, hostB.id, shown, limit = 2, statementLimit = 10)
        assertEquals(listOf(second.id, third.id), owed.entries)
        assertTrue(!owed.more && !owed.moreStatements && owed.behind.isEmpty())
        assertTrue(gone.id in owed.statements && hostD.id in owed.statements, "${owed.statements}")
        assertTrue(grant.id !in owed.statements)
        // Two entries behind with a limit of one: the chain goes by session.
        val behind = owedByEnds(questions, hostB.id, shown, limit = 1, statementLimit = 1)
        assertEquals(emptyList(), behind.entries)
        assertEquals(listOf(third.chain), behind.behind)
        assertEquals(1, behind.statements.size)
        assertTrue(behind.moreStatements)
        // A device that is not active is owed its removal, and no entry.
        val removed = owedByEnds(questions, guestGone.id, Ends.None, limit = 10, statementLimit = 10)
        assertEquals(Owed(listOf(gone.id), emptyList()), removed)
    }

    @Test
    fun `what a device is owed is found by a walk no longer than the limit a chain further behind going by session`() {
        var prev: EntryHeader? = null
        val long = (0 until 200).map { account.entry(hostC, collection, account.id(), prev = prev).also { prev = it } }
        prev = null
        val short = (0 until 5).map { account.entry(hostD, collection, account.id(), prev = prev).also { prev = it } }
        val questions = Counting(MemoryGiveQuestions.of(holdings(headers = long + short)))
        val owed = owedByEnds(questions, hostB.id, Ends.None, limit = 10, statementLimit = 3)
        assertEquals(short.map { it.id }, owed.entries)
        assertEquals(listOf(long.first().chain), owed.behind)
        assertTrue(!owed.more)
        assertEquals(3, owed.statements.size)
        assertTrue(owed.moreStatements)
        // Ten of the long chain, the five of the short one, and the five again for their writers.
        assertTrue(questions.reads <= 20, "${questions.reads} headers read")
    }

    @Test
    fun `an owed entry is owed the removals of the writer of a header that comes with it`() {
        val other = Other()
        // A later statement of the other guest names its removal in `prev`: ends that show it hide the removal.
        val laterId = account.id()
        val later = DeviceAdd(
            account.base(laterId, by = other.person.id).copy(prev = setOf(other.removal.id)),
            deviceSigned = true,
            signKey = null,
            label = null,
            platform = null,
        )
        val first = account.entry(other.device, collection, account.id(), auth = other.grant.id)
        val second = account.entry(guestA, collection, account.id(), replaces = setOf(first), auth = grant.id)
        val giverHolds = holdings(headers = listOf(first, second), extra = other.statements + later)
        val receiverHolds = account.holdings(
            person = account.host,
            device = hostB,
            statements = statements + other.statements - other.removal + later,
            headers = listOf(first),
        )
        val shown = endsToward(MemoryGiveQuestions.of(receiverHolds), giver.id)
        val owed = owedByEnds(MemoryGiveQuestions.of(giverHolds), hostB.id, shown, limit = 10, statementLimit = 10)
        assertEquals(listOf(second.id), owed.entries)
        assertEquals(listOf(other.removal.id), owed.statements)
    }

    @Test
    fun `an item is taken from a giver no longer active and a private part only from an own active device`() {
        val own = TestAccount(AccountType.Private, idSize = 32)
        val keys = own.create()
        val first = own.deviceAdd(own.host)
        val second = own.deviceAdd(own.host)
        val third = own.deviceAdd(own.host)
        val removal = own.deviceRemove(second, lost = false)
        val item = own.id()
        val entry = own.entry(third, keys, item)
        val part = own.entry(third, own.host, KeyRef.OfPrivatePart(own.host), own.id())
        val receiver = own.holdings(own.host, first, listOf(keys.create, first, second, third, removal), emptyList())
        val questions = MemoryGiveQuestions.of(receiver)
        val bundle = ArrivedBundle(
            entries = listOf(entry, part).map { ArrivedEntry(ArrivedHeader.Opened(it), withPayload = true) },
        )
        val statementEnds = mapOf(own.host to listOf(removal.id))
        val ends = endsOf(statementEnds, mapOf(entry.chain to listOf(entry.id), part.chain to listOf(part.id)))
        // The removed device left it: what it holds of a collection is taken, the private part is
        // refused, and so are its ends.
        val fromRemoved = takeItem(questions, second.id, bundle, ends)
        assertEquals(listOf(IntakeAnswer.Take, IntakeAnswer.NotOwn), fromRemoved.taken.objects.map { it.answer })
        assertEquals(endsOf(statementEnds, mapOf(entry.chain to listOf(entry.id))), fromRemoved.shown)
        // From an active device of the person, both are taken: as a session's bundle is.
        val fromOwn = takeItem(questions, third.id, bundle, ends)
        assertEquals(listOf(IntakeAnswer.Take, IntakeAnswer.Take), fromOwn.taken.objects.map { it.answer })
        assertEquals(takeBundle(questions, third.id, bundle).objects, fromOwn.taken.objects)
        assertEquals(ends, fromOwn.shown)
        // A giver whose deviceAdd the device does not hold: not read at all.
        assertEquals(null, mailboxGiver(questions.statements(), own.id()))
        assertEquals(third, mailboxGiver(questions.statements(), third.id))
    }

    @Test
    fun `an item is judged by what it holds when its own statement makes its giver's deviceAdd void`() {
        // A guest's device the host had not heard of when it removed the guest: its deviceAdd is not in `last`.
        val unheard = account.deviceAdd(guest.id)
        val remove = PersonRemove(
            account.base(account.id()),
            guest.id,
            setOf(guestA.id, guestB.id, guestC.id, guestGone.id),
            emptyMap(),
            KeysPart.Empty,
        )
        val entry = account.entry(hostC, collection, account.id())
        val receiver = holdings(device = hostB, extra = listOf(unheard))
        // Read: the giver is authenticated before any statement of the item is taken.
        assertEquals(unheard, mailboxGiver(StatementsHeld.of(receiver), unheard.id))
        val taken = after(receiver, listOf(remove))
        assertEquals(null, mailboxGiver(StatementsHeld.of(taken), unheard.id))
        assertTrue(unheard.id in taken.foundVoid)
        val bundle = ArrivedBundle(
            removals = mapOf(account.host to listOf(remove.id)),
            entries = listOf(ArrivedEntry(ArrivedHeader.Opened(entry), withPayload = true)),
        )
        val item = takeItem(MemoryGiveQuestions.of(taken), unheard.id, bundle)
        // The host's entry is taken: the item is not thrown away for what it holds.
        assertEquals(listOf(IntakeAnswer.Take), item.taken.objects.map { it.answer })
        assertEquals(setOf(entry.id), item.taken.change.headers)
    }

    @Test
    fun `a header that is itself owed comes with the entry that names it where the item does not carry it`() {
        val first = account.entry(guestA, collection, account.id(), auth = grant.id)
        val second =
            account.entry(guestA, collection, account.id(), prev = first, replaces = setOf(first), auth = grant.id)
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(first, second)))
        val owed = listOf(first.id, second.id)
        // Both in one item: the first is an entry of it, and does not come again with the second.
        val together = leaveItems(questions, Objects(), hostB.id, emptyList(), owed, withEnds = false)
        val rows = together.items.single().bundle.entries
        assertEquals(listOf(first.id, second.id), rows.map { it.header.id() })
        assertTrue(rows.all { it.named.isEmpty() })
        // The first goes by session: the second's item carries it.
        val large = Objects(mapOf(first.id to 229_000))
        val apart = leaveItems(questions, large, hostB.id, emptyList(), owed, withEnds = false)
        assertEquals(listOf(first.id), apart.bySession)
        val row = apart.items.single().bundle.entries.single()
        assertEquals(second.id, row.header.id())
        assertEquals(listOf(first.id), row.named.map { it.header.id() })
        assertItems(apart, hostB.id)
    }

    @Test
    fun `a header two entries of an item name comes with each`() {
        val named = account.entry(guestC, collection, account.id(), auth = grant.id)
        val one = account.entry(guestA, collection, account.id(), replaces = setOf(named), auth = grant.id)
        val two = account.entry(guestB, collection, account.id(), replaces = setOf(named), auth = grant.id)
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(named, one, two)))
        val leaving = leaveItems(questions, Objects(), hostB.id, emptyList(), listOf(one.id, two.id), withEnds = false)
        val rows = leaving.items.single().bundle.entries
        assertEquals(listOf(listOf(named.id), listOf(named.id)), rows.map { row -> row.named.map { it.header.id() } })
        assertItems(leaving, hostB.id)
    }

    @Test
    fun `an entry whose headers that come with it do not all fit an item goes by session whole`() {
        // About 430 bytes each with its row, and their writer's deviceAdd once: 600 do not fit.
        val named = (0 until 600).map { account.entry(guestB, collection, account.id(), auth = grant.id) }
        val wide = account.entry(guestA, collection, account.id(), replaces = named.toSet(), auth = grant.id)
        val small = account.entry(hostC, collection, account.id())
        val questions = MemoryGiveQuestions.of(holdings(headers = named + wide + small))
        val owed = listOf(wide.id, small.id)
        val leaving = leaveItems(questions, Objects(), hostB.id, emptyList(), owed, withEnds = false)
        assertEquals(listOf(wide.id), leaving.bySession)
        assertEquals(listOf(listOf(small.id)), leaving.items.map { it.entries })
        assertTrue(leaving.items.single().bundle.entries.none { it.header.id() == wide.id })
    }

    @Test
    fun `a statement of another kind held under a header's dev is not its deviceAdd`() {
        // A header whose `dev` is the id of the grant, which only a modified app writes.
        val named = account.entry(guestA, collection, account.id(), auth = grant.id)
            .copy(device = grant.id, signed = false)
        val entry = account.entry(guestA, collection, account.id(), replaces = setOf(named), auth = grant.id)
            .copy(device = grant.id, signed = false)
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(named, entry)))
        val leaving = leaveItems(questions, Objects(), hostB.id, emptyList(), listOf(entry.id), withEnds = false)
        val row = leaving.items.single().bundle.entries.single()
        assertEquals(null, row.deviceAdd)
        // The header that comes with it has no deviceAdd on the giver: it is left out.
        assertTrue(row.named.isEmpty())
    }

    @Test
    fun `a peer whose id is a statement of another kind has no person by it`() {
        // The grant is signed by the host: its signer is not the person of a device of its id.
        val held = MemoryGiveQuestions.of(holdings()).statements()
        assertEquals(null, PeerView(held, grant.id).person)
        assertEquals(guest.id, PeerView(held, grant.id, recordedPerson = guest.id).person)
        assertEquals(guest.id, PeerView(held, guestA.id).person)
    }

    @Test
    fun `a header whose dev is a statement of another kind is counted against no writer`() {
        // On a device of the host, from a device of the guest: the grant's signer is the host,
        // whose share admits nothing more today. The header counts against the sender's person.
        val entry = account.entry(guestA, collection, account.id(), auth = grant.id)
            .copy(device = grant.id, signed = false)
        val bundle = ArrivedBundle(
            removals = emptyMap(),
            entries = listOf(ArrivedEntry(ArrivedHeader.Opened(entry), withPayload = true)),
        )
        val questions = MemoryGiveQuestions.of(holdings())
        val used = IntakeUsed(listOf(IntakeCharge(account.host, IntakeKind.Entries, ENTRIES_PER_DAY)))
        val sizes = ArrivedSizes(headers = mapOf(entry.id to 100L), payloads = mapOf(entry.id to 1_000L))
        val intake = Intake(questions, guestA.id, bundle, sizes, used)
        val taken = takeBundle(questions, guestA.id, bundle, intake)
        assertTrue(taken.objects.single().answer != IntakeAnswer.Deferred, "${taken.objects.single().answer}")
        assertEquals(listOf(IntakeCharge(guest.id, IntakeKind.Entries, 1_100L)), intake.charges)
    }

    @Test
    fun `a payload of a held header whose dev is a statement of another kind is not taken`() {
        val entry = account.entry(guestA, collection, account.id(), auth = grant.id)
            .copy(device = grant.id, signed = false)
        // The header is held without its payload.
        val held = holdings(headers = listOf(entry)).copy(payloads = emptySet())
        val bundle = ArrivedBundle(
            removals = emptyMap(),
            entries = listOf(ArrivedEntry(ArrivedHeader.Opened(entry), withPayload = true)),
        )
        val taken = takeBundle(MemoryGiveQuestions.of(held), hostB.id, bundle)
        assertEquals(IntakeAnswer.Have, taken.objects.single().answer)
        // Its dev a held `deviceAdd`, it is.
        val proper = account.entry(guestA, collection, account.id(), auth = grant.id)
        val properBundle = ArrivedBundle(
            removals = emptyMap(),
            entries = listOf(ArrivedEntry(ArrivedHeader.Opened(proper), withPayload = true)),
        )
        val withProper = holdings(headers = listOf(proper)).copy(payloads = emptySet())
        val properTaken = takeBundle(MemoryGiveQuestions.of(withProper), hostB.id, properBundle)
        assertEquals(IntakeAnswer.Payload, properTaken.objects.single().answer)
    }

    @Test
    fun `every owed id is in an item goes by session or is not left once`() {
        val stGone = hostD.id
        val unknown = account.id()
        val entry = account.entry(guestA, collection, account.id(), auth = grant.id)
        val entryGone = account.entry(guestB, collection, account.id(), auth = grant.id)
        val big = account.entry(hostC, collection, account.id())
        val questions = MemoryGiveQuestions.of(holdings(headers = listOf(entry, entryGone, big)))
        val objects = Objects(payloadSize = mapOf(big.id to 229_000), gone = setOf(stGone, entryGone.id))
        val statementsOwed = listOf(grant.id, stGone, unknown)
        val entriesOwed = listOf(entry.id, entryGone.id, big.id, account.id())
        val leaving = leaveItems(questions, objects, hostB.id, statementsOwed, entriesOwed, withEnds = false)
        val inItems = leaving.items.flatMap { it.statements + it.entries }
        val all = inItems + leaving.bySession + leaving.notLeft
        assertEquals((statementsOwed + entriesOwed).toSet(), all.toSet())
        assertEquals(all.size, all.toSet().size, "$leaving")
        assertEquals(listOf(grant.id, entry.id), inItems)
        assertEquals(listOf(big.id), leaving.bySession)
        assertEquals(setOf(stGone, unknown, entryGone.id, entriesOwed.last()), leaving.notLeft.toSet())
    }

    @Test
    fun `a removal of the largest size a device signs fits an item`() {
        val objects = Objects(statementSize = mapOf(gone.id to REMOVAL_LIMIT))
        val questions = MemoryGiveQuestions.of(holdings())
        val leaving = leaveItems(questions, objects, guestGone.id, listOf(gone.id), emptyList())
        assertEquals(listOf(listOf(gone.id)), leaving.items.map { it.statements })
        assertTrue(leaving.bySession.isEmpty() && leaving.notLeft.isEmpty())
        assertItems(leaving, guestGone.id)
    }
}
