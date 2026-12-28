package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.Session
import com.artemchep.keyguard.feature.nativeaccount.session.SessionOut
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeSealedBlob
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.FAST_LINK_TIMINGS
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.keptPeers
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Sync between the devices of different people: a host with two devices, Ann with two and edit on
 * "Family", Ben with one and view on "Family", Cy with one and edit on "Work". After everything
 * settles each device holds what its person may read and nothing else, asserted on what each
 * store holds and on what was given to each stream.
 */
@Suppress("TooManyFunctions") // One test for each flow between people.
class NativeShareSyncTest {
    @Test
    fun `who gets what, each device holds what its person reads, and nothing else went to its stream`() {
        val cast = cast()
        val wire = Wire()
        settleRecorded(cast.devices, wire)
        // What each writes, once each holds its keys.
        cast.h1.saved(NativeChange.NewItem(noteRow("Family note", notes = "Of the family"), cast.family.toString()))
        cast.h1.addItemWithFiles("Family file", cast.family, "photo.jpg" to Random(1).nextBytes(FILE_BYTES))
        cast.h2.saved(NativeChange.NewItem(noteRow("Work note", notes = "Of work"), cast.work.toString()))
        cast.h1.addItemWithFiles("Work file", cast.work, "plan.pdf" to Random(2).nextBytes(FILE_BYTES))
        cast.a1.saved(NativeChange.NewItem(noteRow("From Ann", notes = "Ann's"), cast.family.toString()))
        cast.c1.saved(NativeChange.NewItem(noteRow("From Cy", notes = "Cy's"), cast.work.toString()))
        // Each person's private part.
        cast.a1.saved(NativeChange.NewFolder(folder("Ann's folder")))
        cast.h1.saved(NativeChange.NewFolder(folder("The host's folder")))
        cast.c1.saved(NativeChange.NewFolder(folder("Cy's folder")))
        settleRecorded(cast.devices, wire)

        // Every device holds every statement.
        val statements = cast.devices.map { device -> device.locked { device.store().statements().statements.keys } }
        statements.drop(1).forEach { assertEquals(statements.first(), it) }

        val family = cast.h1.factsOf(cast.family)
        val work = cast.h1.factsOf(cast.work)
        assertTrue(family.entries.isNotEmpty() && family.payloads.isNotEmpty() && family.blobs.isNotEmpty())
        assertTrue(work.entries.isNotEmpty() && work.payloads.isNotEmpty() && work.blobs.isNotEmpty())
        // The readers hold the chains, payloads and files, the others nothing of them.
        listOf(cast.h2, cast.a1, cast.a2, cast.b1).forEach { it.assertHoldsAllOf(family) }
        listOf(cast.h2, cast.c1).forEach { it.assertHoldsAllOf(work) }
        listOf(cast.a1, cast.a2, cast.b1).forEach { device ->
            assertEquals(family.blobs, device.heldBlobs() intersect family.blobs, "$device lacks a file of Family.")
        }
        assertEquals(work.blobs, cast.c1.heldBlobs() intersect work.blobs, "Cy's device lacks a file of Work.")
        cast.c1.assertHoldsNothingOf(family)
        listOf(cast.a1, cast.a2, cast.b1).forEach { it.assertHoldsNothingOf(work) }
        wire.assertNothingOf(family, listOf(cast.c1))
        wire.assertNothingOf(work, listOf(cast.a1, cast.a2, cast.b1))
        // What the recording saw go to the readers: it sees what it is to see.
        assertTrue(wire.headersOf(family, listOf(cast.a1, cast.a2, cast.b1)) > 0)
        assertTrue(wire.headersOf(work, listOf(cast.c1)) > 0)
        // The keys: each reader's devices hold the collection's, nobody else.
        listOf(cast.a1, cast.a2, cast.b1).forEach { assertEquals(setOf(cast.family), it.keyCollections()) }
        assertEquals(setOf(cast.work), cast.c1.keyCollections())
        assertEquals(setOf(cast.family, cast.work), cast.h2.keyCollections())

        assertPrivatePartsAtHome(cast, wire)
        assertNamesWhereTheyMayBe(cast, wire)
    }

    @Test
    fun `guests of one collection sync it among themselves with the host offline`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val row = noteRow("While the host is away")
        cast.a1.saved(NativeChange.NewItem(row, cast.family.toString()))
        val wire = Wire()
        settleRecorded(listOf(cast.a1, cast.a2, cast.b1, cast.c1), wire)
        assertEquals("While the host is away", assertNotNull(cast.b1.cipher(row.cipherId)).data_.name)
        assertNotNull(cast.a2.cipher(row.cipherId))
        assertNull(cast.c1.cipher(row.cipherId))
        wire.assertNothingOf(cast.a1.factsOf(cast.family), listOf(cast.c1))
    }

    @Test
    fun `entries offered before their key wait, and are taken when the grant with its keybox arrives`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val row = noteRow("Before the key")
        cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
        cast.h1.hostGrant(cast.family, cast.cy, GrantLevel.View)
        // What H1 hands Cy's device now: the grant, and the entries of Family. The entries come first.
        val bundles = handOverByHand(cast.h1, cast.c1).bundles
        assertTrue(bundles.any { it.entries.isNotEmpty() })
        bundles.forEach { takeByHand(cast.c1, cast.h1, it.copy(statements = emptyList(), removals = emptyMap())) }
        assertNull(cast.c1.cipher(row.cipherId), "An entry was taken before its key.")
        assertTrue(cast.c1.inboxCount() > 0, "The entries wait.")
        assertEquals(emptySet(), cast.c1.keyCollections() - cast.work)
        // Then the grant, with Cy's keybox: what waited is taken, and the rows appear.
        bundles.forEach { takeByHand(cast.c1, cast.h1, it) }
        assertEquals("Before the key", assertNotNull(cast.c1.cipher(row.cipherId)).data_.name)
        assertEquals(setOf(cast.family, cast.work), cast.c1.keyCollections())
    }

    @Test
    fun `a blob ask from a device that may not read the item is answered that it is not given`() = runBlocking {
        val cast = cast()
        settleRecorded(cast.devices)
        val item = cast.h1.addItemWithFiles("Family file", cast.family, "photo.jpg" to Random(3).nextBytes(FILE_BYTES))
        val blob = checkNotNull(nativeBlobIdOf((item.attachments.single() as BitwardenCipher.Attachment.Remote).url))
        // Cy's device, by hand: its session with H1, and an ask for the blob of Family.
        val link = MemoryLink(counter = AtomicLong())
        val running = async { cast.h1.sessions.run(cast.h1.accountId, cast.c1.device, link.b) }
        try {
            val peer = Session(primitives = cast.c1.primitives)
            val view = checkNotNull(
                cast.c1.locked {
                    NativeHanding(cast.c1.primitives).view(it, cast.c1.accountId, cast.h1.device, cast.c1.now)
                },
            )
            suspend fun give(outs: List<SessionOut>) =
                outs.filterIsInstance<SessionOut.Send>().flatMap { it.frames }.forEach { link.a.write(it) }
            give(peer.open(view, now = 0))
            val transfer = PublicBytes(testNativeCrypto.randomBytes(16))
            var asked = false
            var answer: SessionOut? = null
            withTimeout(WAIT_MILLIS) {
                while (answer == null) {
                    val frame = checkNotNull(link.a.read()) { "H1 closed the stream." }
                    val outs = peer.receiveFrame(frame, now = 1)
                    answer = outs.firstOrNull { it is SessionOut.BlobUnavailable || it is SessionOut.BlobPiece }
                    if (!asked && peer.transport != null) {
                        asked = true
                        give(peer.askBlob(blob, transfer, 0uL, ASKED_BYTES))
                    }
                }
            }
            assertTrue(answer is SessionOut.BlobUnavailable, "H1 gave Cy's device bytes of a blob of Family: $answer")
        } finally {
            running.cancelAndJoin()
        }
    }

    @Test
    fun `a guest's second device comes to be kept by the host's devices and the other readers'`() {
        val cast = cast()
        settleRecorded(cast.devices)
        listOf(cast.h1, cast.h2, cast.a1, cast.b1).forEach { device ->
            assertTrue(cast.a2.device in device.kept(), "$device keeps no room with Ann's second device.")
        }
        assertTrue(cast.a2.device !in cast.c1.kept(), "Cy's device keeps a room with Ann's second device.")
        assertTrue(listOf(cast.h1, cast.h2, cast.a1, cast.b1).all { it.device in cast.a2.kept() })
        // And it is handed Family by the other reader's device, the host's away.
        val row = noteRow("From Ben's side")
        cast.a1.saved(NativeChange.NewItem(row, cast.family.toString()))
        settleRecorded(listOf(cast.a1, cast.b1))
        settleRecorded(listOf(cast.b1, cast.a2))
        assertNotNull(cast.a2.cipher(row.cipherId))
    }

    @Test
    fun `the mailbox between people, a grant for a guest offline, a guest's entry for the host and a reader`() =
        realTime { mailboxBetweenPeople() }

    @Suppress("LongMethod") // One flow between people, step by step, with what each step left.
    private suspend fun mailboxBetweenPeople() {
        val mail = TestMail()
        val cast = cast()
        settleRecorded(cast.devices)
        // The host's first device is online alone: what it signs and writes is left for the others.
        val familyRow = noteRow("Family, left")
        val workRow = noteRow("Work, left")
        val grant = LinkedVault(cast.h1, mail.relay, timings = QUICK).use { vault ->
            vault.hold()
            // Under the lock, straight after the grant is signed: the row to leave it for Cy's device is there.
            var rowWritten = false
            val signed = cast.h1.command { db, seed, now, after ->
                grant(db, cast.h1.accountId, cast.family, cast.cy, GrantLevel.View, seed, now) { store ->
                    after(store)
                    val grants = store.statements().statements.values
                        .filterIsInstance<com.artemchep.keyguard.feature.nativeaccount.model.Grant>()
                        .filter { it.collection == cast.family && it.person == cast.cy }
                        .map { it.id }
                    val rows = com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox(db, cast.h1.accountId)
                        .rows(cast.c1.device)
                    rowWritten = grants.isNotEmpty() && grants.all { it in rows.statements }
                }
            }
            val grant = assertIs<NativeHostAnswer.Signed>(signed, "$signed").statements.first()
            assertTrue(rowWritten, "No row leaves the grant for Cy's device in the transaction that signed it.")
            cast.h1.saved(NativeChange.NewItem(familyRow, cast.family.toString()))
            cast.h1.saved(NativeChange.NewItem(workRow, cast.work.toString()))
            // What is left for Cy's device holds the grant, opened as it opens it; Ben's is left something.
            eventually {
                cast.h1.outbox(cast.c1.device).isEmpty() &&
                    mail.opened(cast.h1, cast.c1).any { bundle ->
                        bundle.statements.any { statementId(cast.h1, it.toByteArray()) == grant }
                    }
            }
            eventually { mail.slot(cast.h1, cast.b1).isNotEmpty() && cast.h1.outbox(cast.b1.device).isEmpty() }
            grant
        }
        val work = cast.h1.factsOf(cast.work)
        val toCy = mail.opened(cast.h1, cast.c1)
        val leftCy = toCy.map { bundle -> bundle.statements.map { statementId(cast.h1, it.toByteArray()) } }
        assertTrue(leftCy.any { grant in it }, "grant $grant; items $leftCy; outbox ${cast.h1.outbox(cast.c1.device)}")
        // Ben's device reads Family only: nothing of Work is in what is left for it.
        assertItemsHoldNothingOf(cast.h1, mail.opened(cast.h1, cast.b1), work, "An item for Ben's device")
        LinkedVault(cast.c1, mail.relay, timings = QUICK).use { vault ->
            assertTrue(vault.links.exchange(cast.c1.accountId))
        }
        // Cy's device took the grant and its keybox, and the new entries; the Family entry waits
        // for the entries before it in its chain, which were written before the grant and so were
        // never to be left for Cy's device. It told its ends in an item of its own.
        assertTrue(grant in cast.c1.locked { cast.c1.store().statements().statements.keys })
        assertEquals(setOf(cast.family, cast.work), cast.c1.keyCollections())
        assertNotNull(cast.c1.cipher(workRow.cipherId))
        assertTrue(mail.slot(cast.c1, cast.h1).isNotEmpty(), "Cy's device told the host's its ends.")
        // The host's device reads them, and leaves what Cy's device lacks; then Cy's takes it.
        LinkedVault(cast.h1, mail.relay, timings = QUICK).use { vault -> vault.links.exchange(cast.h1.accountId) }
        LinkedVault(cast.c1, mail.relay, timings = QUICK).use { vault ->
            vault.links.exchange(cast.c1.accountId)
            eventually { cast.c1.cipher(familyRow.cipherId) != null }
        }

        // Ann's first device is online alone: her entry is left for the host's two devices, her
        // other device and Ben's; Cy's device, which reads Family now, may be left it too.
        val annRow = noteRow("From Ann, left")
        LinkedVault(cast.a1, mail.relay, timings = QUICK).use { vault ->
            vault.hold()
            cast.a1.saved(NativeChange.NewItem(annRow, cast.family.toString()))
            eventually {
                listOf(cast.h1, cast.h2, cast.a2, cast.b1).all {
                    mail.slot(cast.a1, it).isNotEmpty() && cast.a1.outbox(it.device).isEmpty()
                }
            }
        }
        // Nothing of Work, which Ann does not read, is in any item her device made.
        listOf(cast.h1, cast.h2, cast.a2, cast.b1).forEach { receiver ->
            assertItemsHoldNothingOf(cast.a1, mail.opened(cast.a1, receiver), work, "An item for $receiver")
        }
        LinkedVault(cast.b1, mail.relay, timings = QUICK).use { vault ->
            vault.links.exchange(cast.b1.accountId)
            eventually { cast.b1.cipher(annRow.cipherId) != null }
        }
        LinkedVault(cast.h2, mail.relay, timings = QUICK).use { vault ->
            vault.links.exchange(cast.h2.accountId)
            eventually { cast.h2.cipher(annRow.cipherId) != null }
        }
    }

    @Test
    fun `a file above the rule's size is fetched on demand by a reader, and by nobody else`() = realTime {
        val cast = cast()
        settleRecorded(cast.devices)
        val item = cast.h1.addItemWithFiles("Large", cast.family, "large.bin" to Random(4).nextBytes(LARGE_FILE_BYTES))
        settleRecorded(cast.devices)
        val blob = checkNotNull(nativeBlobIdOf((item.attachments.single() as BitwardenCipher.Attachment.Remote).url))
        assertTrue(blob.toString().uppercase() !in cast.a1.heldBlobs(), "A file above 4 MiB was fetched by the rule.")
        val counter = AtomicLong()
        val ha = link(cast.h1, cast.a1, counter)
        val hc = link(cast.h1, cast.c1, counter)
        try {
            awaitQuiet(counter, ha, hc)
            assertTrue(cast.a1.sessions.fetchOnDemand(cast.a1.accountId, blob, WAIT_MILLIS) { _, _ -> })
            assertTrue(blob.toString().uppercase() in cast.a1.heldBlobs())
            // Cy's device holds no payload that lists it: it may not even ask.
            assertFalse(cast.c1.sessions.fetchOnDemand(cast.c1.accountId, blob, ON_DEMAND_MILLIS) { _, _ -> })
            assertTrue(blob.toString().uppercase() !in cast.c1.heldBlobs())
        } finally {
            (ha.jobs + hc.jobs).forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `a device that would fetch a file asks no peer that may not read its item`() = realTime {
        val cast = cast()
        settleRecorded(cast.devices)
        // A file of Work above the rule's size: H1 holds the item, and so a reason to ask for it.
        val file = "large.bin" to Random(7).nextBytes(LARGE_FILE_BYTES)
        val item = cast.h2.addItemWithFiles("Work, large", cast.work, file)
        settleRecorded(cast.devices)
        val blob = checkNotNull(nativeBlobIdOf((item.attachments.single() as BitwardenCipher.Attachment.Remote).url))
        assertTrue(blob.toString().uppercase() !in cast.h1.heldBlobs())
        // H1's one session is with Ann's device, which H1 keeps and which does not read Work.
        val wire = Wire()
        val counter = AtomicLong()
        val ha = recordedLink(cast.h1, cast.a1, counter, wire)
        try {
            awaitQuiet(counter, ha)
            assertTrue(cast.h1.sessions.isOpen(cast.h1.accountId, cast.a1.device))
            assertFalse(cast.h1.sessions.fetchOnDemand(cast.h1.accountId, blob, ON_DEMAND_MILLIS) { _, _ -> })
            val asked = wire.toward(listOf(cast.a1)).map { it.message }.filterIsInstance<SessionMessage.BlobAsk>()
            assertEquals(emptyList(), asked.filter { it.blob == blob }, "H1 asked Ann's device for a file of Work.")
        } finally {
            ha.jobs.forEach { it.cancelAndJoin() }
        }
    }

    /** A private part is on its person's devices and nowhere else. */
    private fun assertPrivatePartsAtHome(
        cast: Cast,
        wire: Wire,
    ) {
        listOf(cast.ann to listOf(cast.a1, cast.a2), cast.host to listOf(cast.h1, cast.h2), cast.cy to listOf(cast.c1))
            .forEach { (person, own) ->
                val part = own.first().privatePartFacts(person)
                assertTrue(part.entries.isNotEmpty(), "$person wrote to their private part.")
                own.forEach { it.assertHoldsAllOf(part) }
                val others = cast.devices - own.toSet()
                others.forEach { it.assertHoldsNothingOf(part) }
                wire.assertNothingOf(part, others)
                if (own.size > 1) assertTrue(wire.headersOf(part, own) > 0)
            }
    }

    /**
     * A name record only where the recipient is allowed to see it: the host's to all, a guest's to the host's
     * devices, their own, and those who share a collection with them.
     */
    private fun assertNamesWhereTheyMayBe(
        cast: Cast,
        wire: Wire,
    ) {
        val names = cast.h1.nameRecords()
        val allowed = mapOf(
            cast.a1 to setOf(cast.host, cast.ann, cast.ben),
            cast.a2 to setOf(cast.host, cast.ann, cast.ben),
            cast.b1 to setOf(cast.host, cast.ann, cast.ben),
            cast.c1 to setOf(cast.host, cast.cy),
        )
        allowed.forEach { (device, persons) ->
            assertEquals(persons, device.namesHeld(), "$device holds the name records of others.")
            val given = wire.namesToward(device).mapTo(HashSet()) { names[it] }
            assertTrue(persons.containsAll(given), "$device was given the name records of $given.")
        }
        assertEquals(setOf(cast.host, cast.ann, cast.ben, cast.cy), cast.h2.namesHeld())
    }

    // ------------------------------------------------------------------------ support

    private fun statementId(
        device: SyncDevice,
        bytes: ByteArray,
    ): Id = assertIs<Read.Ok<StatementObject>>(Statements(device.primitives).read(bytes)).value.id

    private fun folder(name: String) = BitwardenFolder(
        accountId = "",
        folderId = newCipherId(),
        revisionDate = Instant.fromEpochMilliseconds(0),
        service = BitwardenService(),
        name = name,
    )

    private companion object {
        const val FILE_BYTES = 2_000
        const val WAIT_MILLIS = 30_000L
        const val ASKED_BYTES = 1_024uL
        const val LARGE_FILE_BYTES = 5 * 1024 * 1024
        const val ON_DEMAND_MILLIS = 1_000L
        val QUICK = FAST_LINK_TIMINGS.copy(leaveGraceMs = 200L)
    }
}

/** TEST ONLY: the collections whose keys [this] device stores. */
internal fun SyncDevice.keyCollections(): Set<Id> = storedKeys().mapTo(HashSet()) { it.collection }

/** TEST ONLY: the blobs [this] device holds, by id. */
internal fun SyncDevice.heldBlobs(): Set<String> =
    rows("SELECT hex(blobId) FROM nativeBlob WHERE accountId = ? AND state = 'held'", 1).toSet()

/** TEST ONLY: the peers [this] device keeps a room with now. */
internal fun SyncDevice.kept(): Set<Id> = locked { database -> keptPeers(database, store(), now) }

/** TEST ONLY: what there is of [person]'s private part, as [this] device, one of theirs, holds it. */
internal fun SyncDevice.privatePartFacts(person: Id): CollectionFacts {
    val auth = person.toString().uppercase()
    return CollectionFacts(
        collection = person,
        entries = entriesOf(setOf(auth)),
        auths = setOf(auth),
        payloads = rows(
            "SELECT hex(p.bytes) FROM nativePayload p JOIN nativeEntry e " +
                "ON e.accountId = p.accountId AND e.entryId = p.entryId " +
                "WHERE p.accountId = ? AND e.auth = x'$auth' AND p.bytes IS NOT NULL",
            1,
        ).toSet(),
        blobs = emptySet(),
        keys = emptySet(),
    )
}

/** TEST ONLY: seals each of [files] on [this] device and saves a new item of [collection] that lists them. */
internal fun SyncDevice.addItemWithFiles(
    name: String,
    collection: Id,
    vararg files: Pair<String, ByteArray>,
): BitwardenCipher {
    val sealed: List<NativeSealedBlob> = files.map { (_, bytes) ->
        runBlocking { blobs.seal(accountId, Buffer().apply { write(bytes) }) }
    }
    val row = noteRow(name).copy(
        attachments = files.zip(sealed).map { (file, blob) ->
            BitwardenCipher.Attachment.Remote(
                id = newCipherId(),
                url = blob.url,
                fileName = file.first,
                keyBase64 = blob.keyBase64,
                size = blob.fileSize,
            )
        },
    )
    saved(NativeChange.NewItem(row, collection.toString()))
    blobs.release(sealed)
    sealed.forEach { it.fileKey.fill(0) }
    return row
}
