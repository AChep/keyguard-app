package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemRead
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.UnsignedItem
import com.artemchep.keyguard.feature.nativeaccount.give.WaitsFor
import com.artemchep.keyguard.feature.nativeaccount.give.leaveItems
import com.artemchep.keyguard.feature.nativeaccount.give.owedByEnds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueBatchLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.deleteEach
import com.artemchep.keyguard.provider.keyguard.transport.listEach
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * The receiving side of the mailbox: a round lists the slot of each giver on the tests'
 * relay, fetches, takes and deletes, with real stores on both sides. The items are made by
 * the module and put into the slot through the relay's client.
 */
@Suppress("TooManyFunctions") // One test for each way an item goes.
class NativeMailboxFetchTest {
    private val mail = TestMail()

    private fun fetchOf(
        device: SyncDevice,
        ends: NativeItemEndsListener = NativeItemEndsListener.None,
    ) = NativeMailboxFetch(device.manager, device.primitives, device.sessions, device.clock, ends)

    /** One round of [device]'s on the relay, then the device against a rebuild. */
    private fun round(
        device: SyncDevice,
        fetch: NativeMailboxFetch = fetchOf(device),
        queue: RelayMailboxQueue = mail.mailbox,
    ): NativeFetchRound = runBlocking { fetch.round(device.accountId, queue, mail.ticket, mail.limits) }
        .also { device.checkAgainstRebuild() }

    /** Two devices that hold the same. */
    private fun twoDevices(): Pair<SyncDevice, SyncDevice> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        return a to b
    }

    @Test
    fun `off during a listing stops the fetch and later rounds until on`() {
        val (a, b) = twoDevices()
        a.saved(NativeChange.NewItem(noteRow("Later")))
        mail.put(a, b, leftItems(a, b))
        val storage = NativeRelayStorage(b.manager)
        val queue = ChangingQueue(mail.mailbox) { method, _ ->
            if (method == "LIST") runBlocking { storage.set(b.accountId, false) }
            null
        }
        round(b, queue = queue)
        round(b)
        assertEquals(1, mail.requests("LIST"))
        assertEquals(0, mail.requests("GET"))
        runBlocking { storage.set(b.accountId, true) }
        assertTrue(round(b).changed)
    }

    @Test
    fun `off during a fetch leaves the item on the relay`() {
        val (a, b) = twoDevices()
        a.saved(NativeChange.NewItem(noteRow("In flight")))
        mail.put(a, b, leftItems(a, b))
        val queue = ChangingQueue(mail.mailbox) { method, _ ->
            if (method == "GET") runBlocking { NativeRelayStorage(b.manager).set(b.accountId, false) }
            null
        }
        round(b, queue = queue)
        assertEquals(1, mail.requests("GET"))
        assertEquals(0, mail.requests("DELETE"))
        assertTrue(mail.slot(a, b).isNotEmpty())
    }

    /** One item for each entry [giver] owes [receiver], with nothing else. */
    private fun oneItemEach(
        giver: SyncDevice,
        receiver: SyncDevice,
    ): List<ByteArray> = giver.locked {
        val ends = receiver.locked {
            NativeHanding(receiver.primitives).view(it, receiver.accountId, giver.device, receiver.now)
        }?.ends ?: Ends.None
        val store = giver.store()
        val owed = owedByEnds(store, receiver.device, ends, limit = Int.MAX_VALUE, statementLimit = Int.MAX_VALUE)
        owed.entries.map { entry ->
            leaveItems(store, StoreBytes(store), receiver.device, emptyList(), listOf(entry), withEnds = false)
                .items.single().bundle
        }
    }.map { makeItem(giver, receiver, it) }

    // ------------------------------------------------------------------------ taken

    @Test
    fun `a change committed at cancellation is counted once even after redelivery`() = runBlocking {
        val (a, b) = twoDevices()
        pairDevice(a, "C")
        mail.put(a, b, leftItems(a, b))
        val committed = CompletableDeferred<Unit>()
        val manager = object : VaultDatabaseManager by b.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ) = ioEffect {
                val value = b.manager.mutate(tag, block).bind()
                if (value is NativeItemAnswer.Taken && value.changed && committed.complete(Unit)) {
                    awaitCancellation()
                }
                value
            }
        }
        val fetch = NativeMailboxFetch(manager, b.primitives, b.sessions, b.clock)
        var changes = 0
        suspend fun read() = fetch.round(b.accountId, mail.mailbox, mail.ticket, mail.limits) { changes++ }
        val job = launch { read() }
        withTimeout(5_000L) { committed.await() }
        job.cancelAndJoin()
        assertEquals(1, changes)
        assertSynced(a, b)
        assertFalse(read().changed)
        assertTrue(mail.slot(a, b).isEmpty())
        assertEquals(1, changes)
        b.checkAgainstRebuild()
    }

    @Test
    fun `an item of statements is taken as after a session, and is gone from the relay`() {
        val (a, b) = twoDevices()
        // A device that B has not heard of.
        pairDevice(a, "C")
        val leaving = leaving(a, b)
        assertTrue(leaving.items.single().bundle.entries.isEmpty())
        mail.put(a, b, leftItems(a, b))

        assertEquals(NativeFetchRound(taken = 1, changed = true), round(b))
        assertSynced(a, b)
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `the giver of an item taken counts as met, as in a session`() {
        val (a, b) = twoDevices()
        pairDevice(a, "C")
        mail.put(a, b, leftItems(a, b))
        val metInSession = b.locked { NativePeers(it, b.accountId).lastMet(a.device) }
        assertNotNull(metInSession)
        b.now += 1.days

        assertEquals(NativeFetchRound(taken = 1, changed = true), round(b))
        val metByItem = b.locked { NativePeers(it, b.accountId).lastMet(a.device) }
        assertNotNull(metByItem)
        assertTrue(metByItem >= metInSession + 1.days.inWholeMilliseconds, "The item did not count as met.")

        // A round that takes nothing of a giver changes nothing.
        b.now += 1.days
        assertEquals(NativeFetchRound(), round(b))
        assertEquals(metByItem, b.locked { NativePeers(it, b.accountId).lastMet(a.device) })
    }

    @Test
    fun `an item of an entry with its payload is taken as after a session`() {
        val (a, b) = twoDevices()
        val item = noteRow("One", notes = "Its notes")
        a.saved(NativeChange.NewItem(item))
        val row = leaving(a, b).items.single().bundle.entries.single()
        assertNotNull(row.payload)
        mail.put(a, b, leftItems(a, b))

        assertEquals(NativeFetchRound(taken = 1, changed = true), round(b))
        assertEquals("Its notes", assertNotNull(b.cipher(item.cipherId)).data_.notes)
        assertSynced(a, b)
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `items of several entries are taken in one round`() {
        val (a, b) = twoDevices()
        val items = (1..3).map { noteRow("Item $it") }
        items.forEach { a.saved(NativeChange.NewItem(it)) }
        a.saved(NativeChange.Parts(items[0].cipherId, listOf(NativePartChange.Set("/name", text("Edited")))))
        val left = oneItemEach(a, b)
        assertTrue(left.size >= 4)
        mail.put(a, b, left)

        assertEquals(NativeFetchRound(taken = left.size, changed = true), round(b))
        assertEquals("Edited", b.cipher(items[0].cipherId)?.data_?.name)
        assertEquals("Item 3", b.cipher(items[2].cipherId)?.data_?.name)
        assertSynced(a, b)
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `an entry waits for the removal its item names, until a later item brings it`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(c.device) })
        val item = noteRow("After the removal")
        a.saved(NativeChange.NewItem(item))
        val entries = leaving(a, b, statements = { emptyList() })
        assertTrue(entries.items.single().bundle.removals.isNotEmpty())
        mail.put(a, b, entries.items.map { makeItem(a, b, it.bundle) })

        // Taken: the entry waits in the inbox for the removal, with its giver; nothing to show yet.
        assertEquals(NativeFetchRound(taken = 1), round(b))
        assertNull(b.cipher(item.cipherId))
        assertTrue(b.inboxCount() > 0)
        assertTrue(mail.slot(a, b).isEmpty())

        mail.put(a, b, leftItems(a, b, entries = { emptyList() }))
        assertEquals(NativeFetchRound(taken = 1, changed = true), round(b))
        assertEquals("After the removal", b.cipher(item.cipherId)?.data_?.name)
        assertEquals(0L, b.inboxCount())
        assertSynced(a, b)
    }

    @Test
    fun `an item that removes the receiving device stops it, and closes its sessions in its transaction`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        runBlocking {
            val counter = AtomicLong()
            val bc = link(b, c, counter)
            awaitQuiet(counter, bc)
            assertTrue(b.sessions.isOpen(b.accountId, c.device))

            assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
            // B is not active: it is left its removal, and nothing else.
            mail.put(a, b, leftItems(a, b, shown = Ends.None))
            val round = fetchOf(b).round(b.accountId, mail.mailbox, mail.ticket, mail.limits)
            assertEquals(NativeFetchRound(taken = 1, changed = true), round)
            assertFalse(b.sessions.isOpen(b.accountId, c.device))
            bc.jobs.forEach { it.cancelAndJoin() }
        }
        b.checkAgainstRebuild()
        assertFalse(b.device in b.locked { activeDevices(b.store()) })
        assertTrue(b.locked { keptPeers(it, b.store(), b.now) }.isEmpty())
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `an item of a device removed after it left it is judged by what it holds, and its private part is refused`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // A makes a device B has not heard of, an item, and a folder of the person's private part.
        pairDevice(a, "D")
        val item = noteRow("Of a removed device")
        a.saved(NativeChange.NewItem(item))
        val folderId = newCipherId()
        a.saved(NativeChange.NewFolder(folder(folderId, "Private")))
        val left = leftItems(a, b)
        // Then B removes A.
        assertIs<NativeHostAnswer.Signed>(runBlocking { b.removeDevice(a.device) })
        val statementsBefore = b.synced().getValue("statements").size
        mail.put(a, b, left)

        val round = round(b)
        assertEquals(left.size, round.taken)
        assertTrue(round.refused > 0, "$round")
        // The statement and the item are taken; the folder is not.
        assertTrue(b.synced().getValue("statements").size > statementsBefore)
        assertEquals("Of a removed device", b.cipher(item.cipherId)?.data_?.name)
        assertNull(b.database.folderQueries.getByFolderId(folderId).executeAsOneOrNull())
        assertTrue(mail.slot(a, b).isEmpty())
    }

    // ------------------------------------------------------------------------ not taken

    @Test
    fun `an item not for this device, of another account, signed by another or unreadable is deleted, nothing taken`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val item = noteRow("Good")
        a.saved(NativeChange.NewItem(item))
        val bundle = leaving(a, b).items.single().bundle
        val good = makeItem(a, b, bundle)
        val bad = listOf(
            makeItem(a, b, bundle, sealedTo = a.sessionKeyOf(c.device)),
            makeItem(a, b, bundle, acct = Id.of(ByteArray(32) { 9 })),
            makeItem(a, b, bundle, signer = c.mailboxSigner()),
            byteArrayOf(1) + ByteArray(2_000) { it.toByte() },
        )
        val before = b.synced()
        mail.put(a, b, bad)
        assertEquals(NativeFetchRound(deleted = 4, refused = 4), round(b))
        assertEquals(before, b.synced())
        assertTrue(mail.slot(a, b).isEmpty())

        mail.put(a, b, listOf(good))
        assertEquals(NativeFetchRound(taken = 1, changed = true), round(b))
        assertEquals("Good", b.cipher(item.cipherId)?.data_?.name)
    }

    @Test
    fun `an item of a giver whose deviceAdd the device does not hold is not read`() {
        val (_, b) = twoDevices()
        val other = firstDevice("Other")
        val bytes = makeItem(other, b, Bundle(), acct = b.acct, sealedTo = b.sessionKeyOf(b.device))
        val items = MailboxItems(b.primitives)
        val secret = Base64.decode((b.token.deviceKeys as NativeAccountToken.DeviceKeys.InVault).sessionSecret)
        val keys = SealingKeys.of(b.primitives, secret)
        val unsigned = try {
            items.open(bytes, keys, b.acct, other.device, b.device)
        } finally {
            keys.wipe()
            secret.fill(0)
        }
        val read = NativeReadItem(
            other.device,
            assertIs<ItemRead.Ok<UnsignedItem>>(unsigned).value,
            b.sessions.arrivals.read(Bundle()),
        )
        val before = b.synced()
        val answer = b.lockedTakingRemovals { database, removals ->
            b.sessions.arrivals.takeItemIn(database, b.accountId, read, b.now, removals)
        }
        assertEquals(NativeItemAnswer.NotRead, answer)
        assertEquals(before, b.synced())
    }

    @Test
    fun `an item's giver is authenticated before its statements, not by its own deviceAdd in the item`() {
        val (a, b) = twoDevices()
        // C is a device B has not heard of; the item C leaves B carries C's deviceAdd and an entry.
        val c = pairDevice(a, "C")
        settle(listOf(a, c))
        c.saved(NativeChange.NewItem(noteRow("From an unknown device")))
        val bundle = leaving(c, b, shown = Ends.None).items.single().bundle
        assertTrue(bundle.statements.isNotEmpty() && bundle.entries.isNotEmpty())
        val bytes = makeItem(c, b, bundle)
        val items = MailboxItems(b.primitives)
        val secret = Base64.decode((b.token.deviceKeys as NativeAccountToken.DeviceKeys.InVault).sessionSecret)
        val keys = SealingKeys.of(b.primitives, secret)
        val unsigned = try {
            items.open(bytes, keys, b.acct, c.device, b.device)
        } finally {
            keys.wipe()
            secret.fill(0)
        }
        val read = NativeReadItem(
            c.device,
            assertIs<ItemRead.Ok<UnsignedItem>>(unsigned).value,
            b.sessions.arrivals.read(bundle),
        )
        val before = b.synced()
        val answer = b.lockedTakingRemovals { database, removals ->
            b.sessions.arrivals.takeItemIn(database, b.accountId, read, b.now, removals)
        }
        assertEquals(NativeItemAnswer.NotRead, answer)
        assertEquals(before, b.synced())
    }

    @Test
    fun `an item of another format is left on the relay, and not fetched again`() {
        val (a, b) = twoDevices()
        a.saved(NativeChange.NewItem(noteRow("Later format")))
        val item = leftItems(a, b).single()
        val later = byteArrayOf(2) + item.copyOfRange(1, item.size)
        mail.put(a, b, listOf(later))
        val fetch = fetchOf(b)
        val before = b.synced()

        assertEquals(NativeFetchRound(left = 1), round(b, fetch))
        assertEquals(1, mail.requests("GET"))
        assertEquals(NativeFetchRound(), round(b, fetch))
        assertEquals(1, mail.requests("GET"))
        assertEquals(2, mail.requests("LIST"))
        assertEquals(1, mail.slot(a, b).size)
        assertEquals(before, b.synced())
    }

    // ------------------------------------------------------------------------ rounds

    @Test
    fun `an item taken twice changes nothing and counts for nothing`() {
        val (a, b) = twoDevices()
        a.saved(NativeChange.NewItem(noteRow("Twice")))
        val item = leftItems(a, b).single()
        mail.put(a, b, listOf(item))
        assertEquals(NativeFetchRound(taken = 1, changed = true), round(b))
        val state = b.stateNumber()
        val held = b.synced()

        // Its delete was lost: it is there again.
        mail.put(a, b, listOf(item))
        assertEquals(NativeFetchRound(taken = 1), round(b))
        assertEquals(state, b.stateNumber())
        assertEquals(held, b.synced())
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `a slot of 64 items is read in one round`() {
        val (a, b) = twoDevices()
        b.checkArrivals = false
        a.saved(*Array(64) { NativeChange.NewItem(noteRow("Item $it")) })
        val items = oneItemEach(a, b)
        assertEquals(64, items.size)
        mail.put(a, b, items)
        assertEquals(64, mail.slot(a, b).size)

        assertEquals(NativeFetchRound(taken = 64, changed = true), round(b))
        assertEquals(1, mail.requests("LIST"))
        assertEquals(64, mail.requests("GET"))
        assertEquals(64, mail.requests("DELETE"))
        assertSynced(a, b)
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `a request that fails is passed over, and the round goes on`() {
        val (a, b) = twoDevices()
        a.saved(*Array(3) { NativeChange.NewItem(noteRow("Item $it")) })
        mail.put(a, b, oneItemEach(a, b))
        val failing = ChangingQueue(mail.mailbox) { method, index ->
            RelayQueueResult.Failed(RelayMailboxError.NETWORK).takeIf { method == "GET" && index == 1 }
        }

        assertEquals(NativeFetchRound(taken = 2, failed = 1, changed = true), round(b, queue = failing))
        assertEquals(1, mail.slot(a, b).size)
        assertEquals(NativeFetchRound(taken = 1, changed = true), round(b))
        assertSynced(a, b)
    }

    /**
     * The round takes all three items and records the giver's state before deleting any of them.
     * The relay refuses the first delete and supplies a retry delay. The next round can safely
     * replay the items and delete them.
     */
    @Test
    fun `a full relay ends the round, and the next takes up again`() {
        val (a, b) = twoDevices()
        a.saved(*Array(3) { NativeChange.NewItem(noteRow("Item $it")) })
        mail.put(a, b, oneItemEach(a, b))
        val full = ChangingQueue(mail.mailbox) { method, index ->
            RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_FULL, 60L).takeIf { method == "DELETE" && index == 0 }
        }

        val first = round(b, queue = full)
        // With when the relay said to try again.
        assertEquals(
            NativeFetchRound(taken = 3, changed = true, end = NativeFetchEnd.RetryLater, retryAfterSeconds = 60L),
            first,
        )
        assertEquals(3, mail.slot(a, b).size)
        assertEquals(3, mail.requests("GET"))
        // The three again, which changes nothing.
        assertEquals(NativeFetchRound(taken = 3), round(b))
        assertSynced(a, b)
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `with the relay's batches, slots are listed and items deleted many to a request`() {
        val (a, b) = twoDevices()
        a.saved(*Array(3) { NativeChange.NewItem(noteRow("Item $it")) })
        mail.put(a, b, oneItemEach(a, b))
        val batches = mutableListOf<String>()
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
                batches += "LIST ${refs.size}"
                return listEach(refs)
            }

            override suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
                batches += "DELETE ${items.size}"
                return deleteEach(items)
            }
        }
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits())
        val round = runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, limits) }
        b.checkAgainstRebuild()
        assertEquals(NativeFetchRound(taken = 3, changed = true), round)
        // One list of every slot, and the deletes once the round read them all.
        assertEquals(listOf("LIST 1", "DELETE 3"), batches)
        assertSynced(a, b)
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `a relay that refuses a batch is asked one by one`() {
        val (a, b) = twoDevices()
        a.saved(NativeChange.NewItem(noteRow("Item")))
        mail.put(a, b, oneItemEach(a, b))
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun listMany(refs: List<RelayQueueRef>) = RelayQueueResult.Unsupported

            override suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>) =
                error("The batch was refused: no delete batch goes out")
        }
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits())
        val round = runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, limits) }
        assertEquals(NativeFetchRound(taken = 1, changed = true), round)
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `a slot past the refused objects a round allows is read no more in that round`() {
        val (a, b) = twoDevices()
        a.saved(NativeChange.NewItem(noteRow("Good")))
        val good = leftItems(a, b).single()
        mail.put(a, b, List(3) { byteArrayOf(1) + ByteArray(100) { index -> (index + it).toByte() } } + good)
        val fetch = NativeMailboxFetch(b.manager, b.primitives, b.sessions, b.clock, refusedLimit = 1)

        assertEquals(NativeFetchRound(deleted = 2, refused = 2), round(b, fetch))
        assertEquals(2, mail.slot(a, b).size)
        assertEquals(NativeFetchRound(deleted = 1, taken = 1, refused = 1, changed = true), round(b, fetch))
    }

    // ------------------------------------------------------------------------ the listener and the secret

    @Test
    fun `the listener is told once a round the ends of the giver's newest item taken`() {
        val (a, b) = twoDevices()
        val one = noteRow("One")
        a.saved(NativeChange.NewItem(one))
        val first = leaving(a, b).items.single().bundle
        val two = noteRow("Two")
        a.saved(NativeChange.NewItem(two))
        val second = leaving(a, b).items.single().bundle
        assertFalse(first.ends.isEmpty)
        assertTrue(first.ends.digest(a.primitives) != second.ends.digest(a.primitives))
        // The second item carries no ends: the newest that does is the first's... until the third.
        val third = second.copy(ends = Ends.None)
        mail.put(a, b, listOf(makeItem(a, b, first), makeItem(a, b, second), makeItem(a, b, third)))

        val told = mutableListOf<Triple<String, Id, PublicBytes>>()
        var heldThen = false
        val listening = fetchOf(b) { database, accountId, giver, ends, _, _ ->
            told += Triple(accountId, giver, ends.digest(b.primitives))
            heldThen = listOf(one, two).all {
                database.cipherQueries.getByCipherId(it.cipherId).executeAsOneOrNull() != null
            }
        }
        assertEquals(NativeFetchRound(taken = 3, changed = true), round(b, listening))
        assertEquals(listOf(Triple(b.accountId, a.device, second.ends.digest(b.primitives))), told)
        assertTrue(heldThen)

        // A round that took nothing of a giver tells nothing of it.
        told.clear()
        assertEquals(NativeFetchRound(), round(b, listening))
        assertTrue(told.isEmpty())
    }

    @Test
    fun `an item whose bytes are not the item named is deleted`() {
        val (a, b) = twoDevices()
        a.saved(NativeChange.NewItem(noteRow("Named wrongly")))
        mail.put(a, b, leftItems(a, b))
        val mismatched = ChangingQueue(mail.mailbox) { method, _ ->
            RelayQueueResult.Mismatch.takeIf { method == "GET" }
        }

        assertEquals(NativeFetchRound(deleted = 1, refused = 1), round(b, queue = mismatched))
        assertTrue(mail.slot(a, b).isEmpty())
    }

    @Test
    fun `an item reads the statements that wait only where it offers one, and no other kind`() {
        val driver = InboxReads(openDriver())
        val a = firstDevice("A")
        val b = pairDevice(a, "B", driver = driver)
        settle(listOf(a, b))
        // Something that waits for a statement and is not one.
        b.locked { database ->
            database.transaction {
                val waiting = NativeWaiting(
                    giver = a.device,
                    kind = NativeInboxKind.Entry,
                    id = Id.of(ByteArray(32) { 7 }),
                    bytes = ByteArray(4_096),
                    payload = null,
                    deviceAdd = null,
                    removals = emptyMap(),
                    asked = false,
                )
                NativeInboxStore(database, b.accountId).put(waiting, setOf(WaitsFor.Statement), b.now)
            }
        }
        // An item of ends alone: no statement offered, none read.
        a.saved(NativeChange.NewItem(noteRow("Ends")))
        mail.put(a, b, listOf(makeItem(a, b, Bundle(ends = leaving(a, b).items.first().bundle.ends))))
        driver.rows = 0
        driver.queries = 0
        assertEquals(1, round(b).taken)
        assertEquals(0, driver.queries)

        // An item of statements: the statements that wait are read, and nothing else.
        pairDevice(a, "C")
        mail.put(a, b, leftItems(a, b, entries = { emptyList() }))
        driver.rows = 0
        assertEquals(NativeFetchRound(taken = 1, changed = true), round(b))
        assertTrue(driver.queries > 0)
        assertEquals(0, driver.rows)
    }

    /** TEST ONLY: a driver that counts the queries that read `nativeInbox` with its bytes, and the rows they read. */
    private class InboxReads(private val inner: SqlDriver) : SqlDriver by inner {
        @Volatile
        var queries = 0

        @Volatile
        var rows = 0

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            // The ordered statement scan, excluding individual objects read after a wake.
            val counts = "nativeInbox.bytes" in sql && "ORDER BY giver, objectId" in sql
            if (!counts) return inner.executeQuery(identifier, sql, mapper, parameters, binders)
            queries++
            return inner.executeQuery(identifier, sql, { cursor -> mapper(Counted(cursor)) }, parameters, binders)
        }

        private inner class Counted(private val cursor: SqlCursor) : SqlCursor by cursor {
            override fun next(): QueryResult<Boolean> = cursor.next().also { if (it.value) rows++ }
        }
    }

    @Test
    fun `the secret and the keys of a round are wiped, also where it fails or is cancelled`() {
        val (a, b) = twoDevices()
        a.saved(NativeChange.NewItem(noteRow("Secret")))
        val item = leftItems(a, b).single()
        mail.put(a, b, listOf(item))
        val items = MailboxItems(b.primitives)

        fun assertWiped(made: Pair<ByteArray, SealingKeys>?) {
            val (secret, keys) = assertNotNull(made)
            assertTrue(secret.all { it == 0.toByte() })
            // Wiped keys open nothing: the seal does not open, or the native library refuses a zero key.
            val opened = runCatching {
                items.open(item, keys, b.acct, a.device, b.device)
            }.getOrNull()
            assertTrue(opened == null || opened == ItemRead.SealDoesNotOpen, "$opened")
        }

        // A round that fails, by its listener.
        var made: Pair<ByteArray, SealingKeys>? = null
        val failing = fetchOf(b, ends = { _, _, _, _, _, _ -> error("The listener fails.") })
        failing.onSecrets = { secret, keys -> made = secret to keys }
        val failure = assertFailsWith<IllegalStateException> { round(b, failing) }
        assertWiped(made)
        assertFalse(mail.ticket in failure.toString())
        // The listener is told before the item is deleted: it stays, for the next round.
        assertEquals(1, mail.slot(a, b).size)

        // A round cancelled while it waits for the relay.
        made = null
        val listing = CompletableDeferred<Unit>()
        val stuck = ChangingQueue(mail.mailbox) { _, _ -> null }
        val waiting = object : RelayMailboxQueue by stuck {
            override suspend fun list(ref: com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef): Nothing {
                listing.complete(Unit)
                awaitCancellation()
            }
        }
        val cancelled = fetchOf(b)
        cancelled.onSecrets = { secret, keys -> made = secret to keys }
        runBlocking {
            val running = async(Dispatchers.Default) {
                cancelled.round(b.accountId, waiting, mail.ticket, mail.limits)
            }
            listing.await()
            running.cancelAndJoin()
        }
        assertWiped(made)

        // A round that ends.
        made = null
        val ending = fetchOf(b)
        ending.onSecrets = { secret, keys -> made = secret to keys }
        val round = round(b, ending)
        // Taken before: it changes nothing.
        assertEquals(NativeFetchRound(taken = 1), round)
        assertWiped(made)
        listOf(round.toString(), ending.toString()).forEach { text ->
            assertFalse(mail.ticket in text)
            assertFalse(slotOf(a, b) in text)
        }
    }

    private fun folder(
        folderId: String,
        name: String,
    ) = BitwardenFolder(
        accountId = "",
        folderId = folderId,
        revisionDate = Instant.fromEpochMilliseconds(0),
        service = BitwardenService(),
        name = name,
    )
}
