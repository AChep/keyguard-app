package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemRead
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.UnsignedItem
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.cast
import com.artemchep.keyguard.provider.nativeaccount.share.copiesOf
import com.artemchep.keyguard.provider.nativeaccount.share.grantOf
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.settleRecorded
import com.artemchep.keyguard.provider.nativeaccount.share.statementsIn
import com.artemchep.keyguard.provider.nativeaccount.store.StatementReadsDriver
import com.artemchep.keyguard.provider.nativeaccount.store.within
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeItemAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxLeave
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeReadItem
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.acct
import com.artemchep.keyguard.provider.nativeaccount.sync.addDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.sync.lockedTakingRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The link, the mailbox's leave and its fetch share the vault's statement snapshot with the
 * sessions, and a mailbox item taken on a snapshot keeps
 * the bytes its loss needs.
 */
class NativeLinkSnapshotsTest {
    /**
     * Ann holds Ben's B2 `deviceAdd` and [MORE_ADDS] more, which the host does not. In one
     * mailbox item the host revokes Ann's last grant, then removes Ben: the loss holds them,
     * which the removal makes void. Ann takes the item on a snapshot, which decoded none of the
     * statements' bytes; the copy still holds the bytes Ann held of each, read after a restart
     * by a store of its own.
     */
    @Test
    fun `a mailbox item taken on a snapshot keeps the bytes of what its loss needs`() {
        val cast = cast(firstDevice("H1", type = AccountType.Shareable))
        listOf("Bank", "Mail").forEach {
            cast.h1.saved(NativeChange.NewItem(noteRow(it, notes = "pin"), cast.family.toString()))
        }
        settleRecorded(cast.devices)
        val ann = cast.a1
        val b2 = pairDevice(cast.b1, "B2")
        val more = List(MORE_ADDS) { addDevice(cast.b1) }
        handOver(cast.b1, ann)
        val adds = ann.bytesOf(listOf(b2.device) + more)
        val revoke = cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        val remove = cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.ben))
        val bundle = handOverByHand(cast.h1, ann).bundles.first()
        assertTrue(ann.statementsIn(bundle).containsAll(listOf(revoke, remove)), "One item holds both.")
        val item = readItemOf(cast.h1, ann, Bundle(statements = bundle.statements))

        // Warm: a transaction before published the statements at the number the item finds.
        ann.locked { database ->
            database.transaction {
                ann.sessions.handing.viewAt(database, ann.accountId, cast.h1.device, ann.now, transaction = this)
            }
        }
        val hits = ann.snapshots.counts().hits
        val answer = ann.lockedTakingRemovals { database, removals ->
            ann.sessions.arrivals.takeItemIn(database, ann.accountId, item, ann.now, removals)
        }
        assertIs<NativeItemAnswer.Taken>(answer, "$answer")
        assertTrue(ann.snapshots.counts().hits > hits, "The item took no snapshot.")

        ann.restart()
        assertKeptAfterRestart(ann, cast.family, adds)
    }

    /** As the mailbox item above, through a session: Ann takes the bundle on a snapshot ([takeByHand]). */
    @Test
    fun `a bundle taken on a snapshot keeps the bytes of what its loss needs`() {
        val cast = cast(firstDevice("H1", type = AccountType.Shareable))
        listOf("Bank", "Mail").forEach {
            cast.h1.saved(NativeChange.NewItem(noteRow(it, notes = "pin"), cast.family.toString()))
        }
        settleRecorded(cast.devices)
        val ann = cast.a1
        val b2 = pairDevice(cast.b1, "B2")
        val more = List(MORE_ADDS) { addDevice(cast.b1) }
        handOver(cast.b1, ann)
        val adds = ann.bytesOf(listOf(b2.device) + more)
        val revoke = cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        val remove = cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.ben))
        val bundle = handOverByHand(cast.h1, ann).bundles.first()
        assertTrue(ann.statementsIn(bundle).containsAll(listOf(revoke, remove)), "One bundle holds both.")

        // Warm: a transaction before published the statements at the number the bundle finds.
        ann.locked { database ->
            database.transaction {
                ann.sessions.handing.viewAt(database, ann.accountId, cast.h1.device, ann.now, transaction = this)
            }
        }
        val hits = ann.snapshots.counts().hits
        takeByHand(ann, cast.h1, Bundle(statements = bundle.statements))
        assertTrue(ann.snapshots.counts().hits > hits, "The bundle took no snapshot.")

        ann.restart()
        assertKeptAfterRestart(ann, cast.family, adds)
    }

    @Test
    fun `a fetch round of ten items from five givers loads the statements once`() {
        val a = firstDevice("A")
        val r = pairDevice(a, "R", driver = CountingDriver(openDriver()))
        val givers = List(GIVERS) { pairDevice(a, "G$it") }
        // Every device holds every deviceAdd: each giver's items are read by R.
        (listOf(r) + givers).forEach { handOver(a, it) }
        val mail = TestMail()
        givers.forEachIndexed { index, giver ->
            repeat(ITEMS_EACH) { n ->
                giver.saved(NativeChange.NewItem(noteRow("G$index $n", notes = "n")))
                mail.put(giver, r, leftItems(giver, r, entries = { ids -> ids.takeLast(1) }))
            }
        }
        val items = givers.sumOf { mail.slot(it, r).size }
        r.restart()
        val loads = (r.driver as CountingDriver).statementLoads
        val before = loads.get()
        val fetch = NativeMailboxFetch(r.manager, r.primitives, r.sessions, r.clock)
        val round = runBlocking { fetch.round(r.accountId, mail.mailbox, mail.ticket, mail.limits) }
        val used = loads.get() - before
        println("Fetch round of $items items from $GIVERS givers: $used loads, ${r.snapshots.counts()}, $round")
        assertEquals(items, round.taken, "$round")
        if (!r.snapshots.verify) assertEquals(1, used, "Loads of the round.")
        r.checkAgainstRebuild()
    }

    @Test
    fun `a link refresh beside the sessions takes their snapshot`() {
        val reads = StatementReadsDriver(openDriver())
        val a = firstDevice("A", driver = reads)
        val b = pairDevice(a, "B")
        repeat(PEERS) { addDevice(a) }
        a.restart()
        // A session read the statements at this state.
        a.locked { database ->
            database.transaction {
                a.sessions.handing.viewAt(database, a.accountId, b.device, a.now, transaction = this)
            }
        }
        val before = reads.counts()
        val inputs = a.locked { database ->
            database.transactionWithResult {
                readLinkInputs(database, a.accountId, a.primitives, a.now, a.snapshots)
            }
        }
        val used = reads.counts() - before
        println("Link refresh beside ${PEERS + 1} peers: $used, ${a.snapshots.counts()}")
        assertTrue(inputs != null)
        assertEquals(if (a.snapshots.verify) 1 else 0, used.loads)
        // The peers' `deviceAdd`s, of B and of the devices added, in one read.
        assertEquals(0, used.pointReads, "$used")
        assertEquals(1, used.bulkReads, "$used")
    }

    /**
     * The mailbox's leave on the test scheduler, as `NativeMailboxDeliveryTest` runs it: each
     * notice of what B showed, and each end of a fetch round, makes a turn, all at one number.
     */
    @Test
    fun `leave turns at an unchanged number load nothing`() = runTest {
        val mail = TestMail()
        val counting = CountingDriver(openDriver())
        val a = firstDevice("A", driver = counting)
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val db = object : VaultDatabaseManager by a.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = { block(a.database) }
        }
        val leave = NativeMailboxLeave(db, a.primitives, a.sessions, a.clock, testNativeCrypto::sha256, graceMs = 0L)
        val state = MutableStateFlow<RelayHoldState>(
            RelayHoldState.Open(self = "giver", ticket = mail.ticket, limits = mail.relay.limits),
        )
        backgroundScope.launch { leave.run(a.accountId, state, mail.mailbox) }
        testScheduler.runCurrent()
        val turns = leave.turns.value
        val before = counting.statementLoads.get()
        repeat(LEAVE_TURNS) {
            a.locked { database ->
                database.transaction { leave.shown(database, a.accountId, b.device, Ends.None, emptyList(), this) }
            }
            testScheduler.runCurrent()
            leave.roundEnded(a.accountId)
            testScheduler.runCurrent()
        }
        val used = counting.statementLoads.get() - before
        val made = leave.turns.value - turns
        println("Leave: $made turns and $LEAVE_TURNS notices at one number, $used loads, ${a.snapshots.counts()}")
        assertTrue(made >= LEAVE_TURNS, "Turns: $made")
        if (!a.snapshots.verify) assertEquals(0, used, "Loads of $made turns.")
    }

    private companion object {
        const val GIVERS = 5
        const val ITEMS_EACH = 2
        const val PEERS = 15
        const val LEAVE_TURNS = 4

        /** Ben's `deviceAdd` statements beyond B2 that Ann holds and the host does not. */
        const val MORE_ADDS = 8
    }
}

/** The item [giver] leaves [receiver] with [bundle], opened and checked as [receiver]'s round reads it. */
private fun readItemOf(
    giver: SyncDevice,
    receiver: SyncDevice,
    bundle: Bundle,
): NativeReadItem {
    val bytes = makeItem(giver, receiver, bundle)
    val secret = Base64.decode((receiver.token.deviceKeys as NativeAccountToken.DeviceKeys.InVault).sessionSecret)
    val keys = SealingKeys.of(receiver.primitives, secret)
    val unsigned = try {
        MailboxItems(receiver.primitives).open(bytes, keys, receiver.acct, giver.device, receiver.device)
    } finally {
        keys.wipe()
        secret.fill(0)
    }
    return NativeReadItem(
        giver.device,
        assertIs<ItemRead.Ok<UnsignedItem>>(unsigned).value,
        receiver.sessions.arrivals.read(bundle),
    )
}

/** The bytes [this] device holds of each of [ids], as it holds them now. */
private fun SyncDevice.bytesOf(ids: List<Id>): Map<Id, ByteArray> = locked {
    val store = store()
    ids.associateWith { checkNotNull(store.statementBytes(it)) { "$this holds no bytes of $it." } }
}

/**
 * [device], restarted, keeps one copy of [collection] that holds each of [adds] with the bytes it
 * held of it, saved beside the copy, while the statement's own row keeps none; and its rows are
 * those a rebuild makes.
 */
private fun assertKeptAfterRestart(
    device: SyncDevice,
    collection: Id,
    adds: Map<Id, ByteArray>,
) {
    val copy = device.copiesOf(collection).single()
    adds.forEach { (id, bytes) ->
        assertTrue(id in copy.statements, "The copy lacks $id.")
        val of = "WHERE accountId = ? AND statementId = x'$id'"
        assertEquals(listOf(bytes.toHex()), device.rows("SELECT hex(bytes) FROM nativeCopyBytes $of", 1))
        assertEquals(listOf("NULL"), device.rows("SELECT length(bytes) FROM nativeStatement $of", 1))
    }
    device.checkAgainstRebuild()
}

private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }
