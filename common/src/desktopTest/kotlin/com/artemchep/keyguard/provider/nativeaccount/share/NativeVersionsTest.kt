package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceShower
import com.artemchep.keyguard.feature.nativeaccount.pair.InviteShower
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.pair.RecoverShower
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeleteMark
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeletePreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeClockPass
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TamperingStream
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.collectionReadOnly
import com.artemchep.keyguard.provider.nativeaccount.sync.entryWithWaitingPayload
import com.artemchep.keyguard.provider.nativeaccount.sync.handsAlso
import com.artemchep.keyguard.provider.nativeaccount.sync.intakeBytes
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.laterFormatObject
import com.artemchep.keyguard.provider.nativeaccount.sync.leaving
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.sessionOf
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * Living with other builds in the app: a later build raises the account's minimum, and a device
 * of this build then shows what it holds read-only, writes nothing and hands nothing; what a
 * later build sends that this build cannot read waits, counted against nobody. A later build is
 * played as `NativeVersionsTestSupport` says: its bytes made with the module's public codec and
 * the test's own keys.
 */
@Suppress("TooManyFunctions") // One test for each thing a later build does to this one.
class NativeVersionsTest {
    // ------------------------------------------------------------------------ below the minimum

    @Test
    fun `a later build's settings taken in a session makes this build read-only, and a restart keeps it so`() {
        val h1 = shareableHost("H1")
        val family = h1.createCollection("Family")
        val h2 = pairDevice(h1, "H2")
        val row = noteRow("Before", notes = "Kept")
        h1.saved(NativeChange.NewItem(row, family.toString()))
        settle(listOf(h1, h2))
        assertFalse(h2.collectionReadOnly(family))
        assertFalse(h2.tooOld())

        // H1's later build raises the minimum to 2, and hands its `settings` in a session.
        val settings = h1.laterBuildSettings(2uL)
        val run = sessionOf(h1, h2, tamper = handsAlso(Bundle(statements = listOf(settings))))
        assertEquals(emptyMap(), run.ends, "The session ended.")
        // H2 settles. H1, played by this build, lacks the `settings` H2's ends now name, and H2
        // hands it nothing: H1 does not settle with it.
        assertEquals(setOf(h2.name), run.settled)
        assertEquals(2uL, h2.state().minimumVersion)
        assertTrue(h2.state().belowMinimum)

        // Every row shows, and every collection's row says read-only.
        assertTrue(h2.collectionReadOnly(family))
        assertEquals("Kept", assertNotNull(h2.cipher(row.cipherId)).data_.notes)
        assertTrue(h2.tooOld(), "The notice's state is not set.")
        h2.assertWritesNothing(family, row.cipherId, other = h1)

        // After a restart, all of it still holds: it is read off the statements.
        h2.restart()
        assertTrue(h2.collectionReadOnly(family))
        assertTrue(h2.tooOld())
        h2.assertWritesNothing(family, row.cipherId, other = h1)

        // What makes no object still works: erasing by the clock.
        h2.locked { database ->
            database.transaction { NativeClockPass(h2.primitives).run(database, h2.store(), h2.now) }
        }
        h2.checkAgainstRebuild()
    }

    @Test
    fun `below the minimum the clock still erases what is due`() {
        val h1 = shareableHost("H1")
        val family = h1.createCollection("Family")
        val row = noteRow("Before", notes = "Old")
        h1.saved(NativeChange.NewItem(row, family.toString()))
        // A value of an entry of its own, replaced whole by the next: due from then on.
        h1.saved(NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/notes", text("First")))))
        h1.saved(NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/notes", text("New")))))
        // Its own later build raises the minimum.
        takeByHand(h1, h1, Bundle(statements = listOf(h1.laterBuildSettings(2uL))))
        assertTrue(h1.state().belowMinimum)

        // Due on two days in a row, thirty days after it was replaced: erased.
        val clock = NativeClockPass(h1.primitives)
        val first = h1.locked { db -> db.transactionWithResult { clock.run(db, h1.store(), h1.now + 31.days) } }
        val second = h1.locked { db -> db.transactionWithResult { clock.run(db, h1.store(), h1.now + 32.days) } }
        val erased = (first + second).singleOrNull()
        assertNotNull(erased, "The clock erased nothing below the minimum.")
        assertEquals(PayloadState.Erased, h1.locked { h1.store().payload(erased) })
        assertEquals("New", assertNotNull(h1.cipher(row.cipherId)).data_.notes)
        h1.checkAgainstRebuild()
    }

    /**
     * [this] device, below the minimum, refuses a save of each kind and every command that signs,
     * and signs nothing.
     */
    private fun SyncDevice.assertWritesNothing(
        collection: Id,
        cipherId: String,
        other: SyncDevice,
    ) {
        val before = synced()
        val refused = NativeSaveAnswer.Refused(NativeRefusal.BelowMinimum)
        // A new item, a change to an item, a folder.
        assertEquals(refused, save(NativeChange.NewItem(noteRow("New"), collection.toString())))
        assertEquals(
            refused,
            save(NativeChange.Parts(cipherId, listOf(NativePartChange.Set("/name", text("Changed"))))),
        )
        assertEquals(refused, save(NativeChange.NewFolder(folder("A folder"))))
        // The host's commands, a device of its own, and the previews of the removals.
        val tooOld = NativeHostAnswer.Refused(StatementRefusal.BelowMinimum)
        val id = accountId
        assertEquals(tooOld, signed { signer, db, seed, now -> signer.createCollection(db, id, "Work", seed, now) })
        assertEquals(tooOld, signed { signer, db, seed, now -> signer.rename(db, id, person, "Name", seed, now) })
        val delete = NativeCollectionDeleteMark(collection, name = null, items = emptyMap(), readers = emptyList())
        assertEquals(
            tooOld,
            signed { signer, db, seed, now -> signer.deleteCollection(db, id, collection, delete, seed, now) },
        )
        assertEquals(
            NativeCollectionDeletePreviewAnswer.Refused(StatementRefusal.BelowMinimum),
            deletePreviewAnswer(collection),
        )
        assertEquals(
            NativeAccessPreviewAnswer.Refused(StatementRefusal.BelowMinimum),
            accessPreviewAnswer(NativeAccessChange(collection, person, GrantLevel.View)),
        )
        assertEquals(tooOld, signed { signer, db, seed, now -> signer.rekey(db, accountId, seed, now) })
        assertEquals(tooOld, purge(listOf(read(cipherId))))
        assertEquals(tooOld, runBlocking { removeDevice(other.device) })
        assertEquals(tooOld, runBlocking { removeDevice(device) })
        assertEquals(tooOld, runBlocking { removeDevice(other.device, lost = true) })
        assertEquals(
            NativeRemovalPreviewAnswer.Refused(StatementRefusal.BelowMinimum),
            runBlocking { host().previewRemoval(accountId, RemovalTarget.DeviceCut(other.device)).bind() },
        )
        assertEquals(
            NativeRemovalPreviewAnswer.Refused(StatementRefusal.BelowMinimum),
            runBlocking { host().previewLost(accountId, other.device).bind() },
        )
        assertFalse(runBlocking { host().isRekeyNeeded(accountId).bind() })
        // Each pairing it would help: refused before a code is shown.
        val inputs = checkNotNull(locked { testEnrolment.showerInputs(it, accountId) })
        assertEquals(PairingFailure.BelowMinimum, AddDeviceShower.refusal(inputs.held))
        assertEquals(
            PairingFailure.BelowMinimum,
            InviteShower.refusal(primitives, inputs.held, inputs.statements, inputs.handshakeKey),
        )
        assertEquals(
            PairingFailure.BelowMinimum,
            RecoverShower.refusal(primitives, inputs.held, inputs.statements, inputs.handshakeKey),
        )
        // Nothing was signed, nothing written.
        assertEquals(before, synced(), "$this signed or wrote something.")
    }

    /** The notice of [this] device: this version of the app is too old for the account. */
    private fun SyncDevice.tooOld(): Boolean = locked { database ->
        database.transactionWithResult {
            val people = NativeAccountPeople(manager, testNativeCrypto)
            checkNotNull(people.readThisDevice(database, accountId)).belowMinimum
        }
    }

    @Test
    fun `below the minimum a device hands nothing, leaves nothing, and still takes what it is handed`() = realTime {
        val h1 = shareableHost("H1")
        val family = h1.createCollection("Family")
        val h2 = pairDevice(h1, "H2")
        val h3 = pairDevice(h1, "H3")
        settle(listOf(h1, h2, h3))
        // An entry and a file H2 and H1 hold, and H3 lacks.
        val row = h1.addItemWithFiles("With a file", family, "a.bin" to Random(3).nextBytes(FILE_BYTES))
        settle(listOf(h1, h2))
        assertNull(h3.cipher(row.cipherId))
        takeByHand(h2, h1, Bundle(statements = listOf(h1.laterBuildSettings(2uL))))
        assertTrue(h2.state().belowMinimum)
        val outbox = h2.outbox(h3.device)
        assertTrue(outbox.isNotEmpty(), "H2 has nothing to leave H3.")

        // H2 hands H3 nothing: not the entry, not the file, not even the `settings`.
        assertEquals(emptyMap(), sessionOf(h2, h3).ends)
        assertNull(h3.cipher(row.cipherId))
        assertTrue(h3.heldBlobs().isEmpty())
        assertFalse(h3.state().belowMinimum)

        // H2 leaves nothing in a mailbox: H3 is not online. What it had to leave stays to leave.
        val mail = TestMail()
        LinkedVault(h2, mail.relay).use { vault -> vault.links.exchange(h2.accountId) }
        assertTrue(
            mail.opened(h2, h3).all { it.statements.isEmpty() && it.entries.isEmpty() && it.payloads.isEmpty() },
            "A device below the minimum left something.",
        )
        assertEquals(outbox, h2.outbox(h3.device))

        // H3 gets both from another device.
        assertEquals(emptyMap(), sessionOf(h1, h3).ends)
        assertNotNull(h3.cipher(row.cipherId))
        assertEquals(h1.heldBlobs(), h3.heldBlobs())

        // H2 still takes an entry of format 1 it is handed.
        val later = noteRow("Later")
        h1.saved(NativeChange.NewItem(later, family.toString()))
        assertEquals(emptyMap(), sessionOf(h1, h2).ends)
        assertEquals("Later", assertNotNull(h2.cipher(later.cipherId)).data_.name)
        assertTrue(h2.collectionReadOnly(family))
    }

    @Test
    fun `below the minimum a header ask and a blob ask in a session go unanswered`() = runBlocking {
        val h1 = shareableHost("H1")
        val family = h1.createCollection("Family")
        val h2 = pairDevice(h1, "H2")
        val h3 = pairDevice(h1, "H3")
        settle(listOf(h1, h2, h3))
        // An entry and a file H2 holds, and H3 lacks.
        val row = h1.addItemWithFiles("With a file", family, "a.bin" to Random(4).nextBytes(FILE_BYTES))
        settle(listOf(h1, h2))
        val sql = "SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?"
        val entries = { device: SyncDevice -> device.rows(sql, 1) }
        val entry = Id.parseHex((entries(h2) - entries(h3).toSet()).first())
        val blob = Id.parseHex(h2.heldBlobs().single())
        takeByHand(h2, h1, Bundle(statements = listOf(h1.laterBuildSettings(2uL))))
        assertTrue(h2.state().belowMinimum)

        // H3 asks H2 for the header and for a range of the blob, right after its Hello.
        val transfer = PublicBytes(testNativeCrypto.randomBytes(16))
        var asked = false
        val ask: (SessionMessage) -> List<SessionMessage> = { message ->
            if (asked || message !is SessionMessage.Hello) {
                listOf(message)
            } else {
                asked = true
                val header = Bundle(asks = listOf(Ask(AskKind.Header, entry)))
                val range = SessionMessage.BlobAsk(blob, transfer, 0uL, RANGE_BYTES)
                listOf(message, SessionMessage.BundlePart(header, more = false), range)
            }
        }
        // What H2 sends H3, read as it goes.
        val sent = java.util.concurrent.ConcurrentLinkedQueue<SessionMessage>()
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val running = RunningLink(h3, h2, link)
        running.jobs += launch {
            running.ends[h3.name] = h3.sessions.run(h3.accountId, h2.device, TamperingStream(link.a, ask))
        }
        running.jobs += launch {
            val recording = TamperingStream(link.b) { message -> listOf(message).also { sent += message } }
            running.ends[h2.name] = h2.sessions.run(h2.accountId, h3.device, recording)
        }
        try {
            awaitQuiet(counter, running)
        } finally {
            link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertTrue(asked)
        assertTrue(sent.any { it is SessionMessage.Hello }, "H2 said nothing at all.")
        assertTrue(sent.none { it is SessionMessage.BlobData }, "H2 handed bytes of the blob.")
        val handed = sent.filterIsInstance<SessionMessage.BundlePart>().map { it.bundle }
        assertTrue(handed.all { it.entries.isEmpty() && it.statements.isEmpty() && it.payloads.isEmpty() }, "$handed")
        assertNull(h3.cipher(row.cipherId))
        assertTrue(h3.heldBlobs().isEmpty())
    }

    // ------------------------------------------------------------------------ what waits

    /** A host and a guest with edit on Family, synced, and an item of the host's there. */
    private class Shared(
        val host: SyncDevice,
        val guest: SyncDevice,
        val family: Id,
        val cipherId: String,
    )

    private fun shared(): Shared {
        val host = shareableHost("H")
        val family = host.createCollection("Family")
        val guest = inviteGuest(host, "Ann")
        assertIs<NativeHostAnswer.Signed>(host.grant(family, guest.person, GrantLevel.Edit))
        val row = noteRow("Shared", notes = "Before")
        host.saved(NativeChange.NewItem(row, family.toString()))
        settle(listOf(host, guest))
        assertEquals("Before", assertNotNull(guest.cipher(row.cipherId)).data_.notes)
        return Shared(host, guest, family, row.cipherId)
    }

    /**
     * What a later build of [Shared.host] hands beside what this build makes: a statement of a
     * later format, an entry whose header is of a later format, and an entry whose payload has a
     * field this build does not know that is needed; each object of [size] bytes or so.
     */
    private class Later(
        val statement: PublicBytes,
        val header: PublicBytes,
        val entry: Pair<PublicBytes, PublicBytes>,
    ) {
        val rows: List<BundleEntry>
            get() = listOf(BundleEntry(header), BundleEntry(entry.first, payload = entry.second))
    }

    private fun Shared.later(size: Int) = Later(
        statement = laterFormatObject(size, seed = 1),
        header = laterFormatObject(size, seed = 2),
        entry = host.entryWithWaitingPayload(family, cipherId, size),
    )

    /** None of [later] is stored on [this] device, in the inbox either; the entry's header alone is. */
    private fun SyncDevice.assertWaits(later: Later) {
        val statements = Statements(primitives)
        val entries = Entries(primitives)
        val entry = entries.idOf(later.entry.first.toByteArray())
        locked {
            val store = store()
            assertNull(store.statementBytes(statements.idOf(later.statement.toByteArray())))
            assertNull(store.headerBytes(entries.idOf(later.header.toByteArray())))
            // The header of the entry whose payload waits is taken, its payload is not held.
            assertNotNull(store.headerBytes(entry))
            assertEquals(PayloadState.Absent, store.payload(entry))
        }
        assertEquals(0L, inboxCount(), "$this keeps what waits in its inbox.")
    }

    @Test
    fun `what a later build hands in a session waits, counted against nobody, and the session settles`() {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        // What this build makes too: taken with the rest.
        val fresh = noteRow("Fresh")
        host.saved(NativeChange.NewItem(fresh, shared.family.toString()))
        val later = shared.later(size = WAITING_BYTES)
        val counted = guest.intakeBytes()

        // The later build's ends name its statement of the later format, as it holds it.
        val statementId = Statements(host.primitives).idOf(later.statement.toByteArray())
        val run = sessionOf(
            host,
            guest,
            tamper = handsAlso(
                Bundle(statements = listOf(later.statement), entries = later.rows),
                shows = mapOf(host.person to listOf(statementId)),
            ),
        )
        // Nobody closed the session, for what was refused or for anything else; and what the
        // later build shows that waits here keeps the guest's side from settling no more.
        assertEquals(emptyMap(), run.ends)
        assertTrue(guest.name in run.settled, "The guest's side of the session did not settle.")
        guest.assertWaits(later)
        assertEquals("Fresh", assertNotNull(guest.cipher(fresh.cipherId)).data_.name)
        // The fields under the payload that waits show as not received.
        assertEquals(null, assertNotNull(guest.cipher(shared.cipherId)).data_.notes)
        // What waits counts against nobody: what was counted is what was taken, far less than it.
        assertTrue(guest.intakeBytes() - counted < WAITING_BYTES, "${guest.intakeBytes() - counted} bytes counted.")
        assertFalse(guest.sessions.isSpent(guest.accountId, host.device))
    }

    @Test
    fun `what a later build leaves in an item of format 1 waits in the item, which stays and is not fetched again`() {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        val fresh = noteRow("Fresh")
        host.saved(NativeChange.NewItem(fresh, shared.family.toString()))
        val later = shared.later(size = ITEM_WAITING_BYTES)
        val left = leaving(host, guest).items.single().bundle
        val bundle = left.copy(statements = left.statements + later.statement, entries = left.entries + later.rows)
        val mail = TestMail()
        mail.put(host, guest, listOf(makeItem(host, guest, bundle)))
        val counted = guest.intakeBytes()

        val fetch = NativeMailboxFetch(guest.manager, guest.primitives, guest.sessions, guest.clock)
        val round = runBlocking { fetch.round(guest.accountId, mail.mailbox, mail.ticket, mail.limits) }
        guest.checkAgainstRebuild()
        assertEquals(NativeFetchRound(taken = 1, left = 1, changed = true), round)
        // What waits waits in the item it came in: it stays on the relay.
        assertEquals(1, mail.slot(host, guest).size, "The item that holds what waits is deleted.")
        guest.assertWaits(later)
        assertEquals("Fresh", assertNotNull(guest.cipher(fresh.cipherId)).data_.name)
        val more = guest.intakeBytes() - counted
        assertTrue(more < ITEM_WAITING_BYTES, "$more bytes counted.")
        // The next rounds neither fetch it nor take it again, nor count it against its giver.
        val fetched = mail.requests("GET")
        val again = runBlocking { fetch.round(guest.accountId, mail.mailbox, mail.ticket, mail.limits) }
        assertEquals(NativeFetchRound(), again)
        assertEquals(fetched, mail.requests("GET"))
        assertEquals(0, mail.requests("DELETE"))
        assertEquals(1, mail.slot(host, guest).size)
        assertEquals(counted + more, guest.intakeBytes())
    }

    /**
     * An older sender may put `settings` before the removal. The receiver still takes both.
     * A format 1 letter made here holds only the removal (`NativeMailboxDeliveryTest`, b).
     */
    @Test
    fun `a device that is not active takes an item ordered settings first, and takes both`() {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        settle(listOf(h1, h2))
        val removal = assertIs<NativeHostAnswer.Signed>(runBlocking { h1.removeDevice(h2.device) }).statements.single()
        val settings = h1.laterBuildSettings(2uL)
        val removalBytes = PublicBytes(checkNotNull(h1.locked { h1.store().statementBytes(removal) }))
        val mail = TestMail()
        mail.put(h1, h2, listOf(makeItem(h1, h2, Bundle(statements = listOf(settings, removalBytes)))))

        val fetch = NativeMailboxFetch(h2.manager, h2.primitives, h2.sessions, h2.clock)
        val round = runBlocking { fetch.round(h2.accountId, mail.mailbox, mail.ticket, mail.limits) }
        h2.checkAgainstRebuild()
        assertEquals(NativeFetchRound(taken = 1, changed = true), round)
        assertTrue(h2.locked { h2.store().isStopped() })
        assertEquals(2uL, h2.state().minimumVersion)
    }

    private fun folder(name: String) = BitwardenFolder(
        accountId = "",
        folderId = newCipherId(),
        revisionDate = Instant.fromEpochMilliseconds(0),
        service = BitwardenService(),
        name = name,
    )

    private companion object {
        const val FILE_BYTES = 10_000

        /** The range of a blob asked for below the minimum. */
        const val RANGE_BYTES = 100uL

        /** Each object that waits in a session: more than all that is taken beside it. */
        const val WAITING_BYTES = 100_000

        /** Each object that waits in an item, which holds at most 229,372 bytes. */
        const val ITEM_WAITING_BYTES = 40_000
    }
}
