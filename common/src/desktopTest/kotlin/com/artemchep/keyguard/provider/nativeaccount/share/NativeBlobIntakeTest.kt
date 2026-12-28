package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.BlobIntake
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.BLOB_ASKS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.session.Session
import com.artemchep.keyguard.feature.nativeaccount.session.SessionView
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeBlobFetches
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionBlobs
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncObserver
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.TimeSource

/** A real session first fetches a short listing, then retries at the actual sealed size. */
class NativeBlobIntakeTest {
    private val host = shareableHost()
    private val collection = host.hostCreate("Family")
    private val reader = inviteGuest(host, "Reader")
    private val bytes = Random(14).nextBytes(100_000)
    private val size = nativeBlobStoredSize(bytes.size.toLong())
    private val short = size - 16
    private val item = host.addItemWithFiles("File", collection, "scan.pdf" to bytes)
    private val attachment = item.attachments.single() as BitwardenCipher.Attachment.Remote
    private val blob = checkNotNull(nativeBlobIdOf(attachment.url))

    private fun automaticFetch(
        stopped: () -> Unit,
        mayAsk: suspend (List<Id>) -> Set<Id> = { it.toSet() },
        decide: suspend () -> BlobIntake,
    ): NativeSessionBlobs {
        host.hostGrant(collection, reader.person, GrantLevel.View)
        handOver(host, reader)
        val session = Session(primitives = reader.primitives)
        val digest = Ends.None.digest(reader.primitives)
        session.open(SessionView(true, Ends.None, digest), 0L)
        session.receive(SessionMessage.Hello(listOf(1uL), listOf(1uL), digest))
        return NativeSessionBlobs(
            accountId = reader.accountId,
            peer = host.device,
            session = session,
            store = reader.blobs,
            fetches = NativeBlobFetches(reader.clock),
            crypto = testNativeCrypto,
            observer = NativeSyncObserver.None,
            handable = { _, _ -> error("No incoming requests") },
            stopped = stopped,
            mayAsk = mayAsk,
            stallMillis = 10_000L,
            rangeHandable = { _, _, _ -> error("No incoming requests") },
            byRule = { _, _ -> decide() },
            asking = { _, _ -> error("The decision never finished") },
            timeSource = TimeSource.Monotonic,
        )
    }

    @Test
    fun `a denied first file and batch do not hide a later candidate`() = runBlocking {
        // The fixture already has one wanted file. Make one full batch and one more.
        val extra = Array(BLOB_ASKS_LIMIT + 1) { "file-$it" to Random(it).nextBytes(64) }
        host.addItemWithFiles("More", collection, *extra)
        val batches = mutableListOf<List<Id>>()
        var starts = 0
        val transfers = automaticFetch(
            stopped = {},
            mayAsk = { batch ->
                batches += batch
                if (batches.size == 3) batch.toSet() else emptySet()
            },
        ) {
            starts++
            BlobIntake.NotListed
        }
        try {
            transfers.fetchNext(byRule = true)
            assertEquals(listOf(1, BLOB_ASKS_LIMIT, 1), batches.map { it.size })
            assertEquals(BLOB_ASKS_LIMIT + 2, batches.flatten().toSet().size)
            assertEquals(1, starts)
        } finally {
            transfers.close()
        }
    }

    @Test
    fun `writer events skip denied automatic files until the session learns of a change`() = runBlocking {
        var checks = 0
        var starts = 0
        var allowed = false
        val transfers = automaticFetch(
            stopped = {},
            mayAsk = {
                checks++
                if (allowed) it.toSet() else emptySet()
            },
        ) {
            starts++
            BlobIntake.NotListed
        }
        try {
            repeat(100) { transfers.fetchNext(byRule = true) }
            assertEquals(1, checks)
            assertEquals(0, starts)
            allowed = true
            transfers.wantsAgain()
            transfers.fetchNext(byRule = false)
            assertEquals(2, checks)
            assertEquals(1, starts)
        } finally {
            transfers.close()
        }
    }

    @Test
    fun `cancelling the intake check releases the claim for another session`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var stops = 0
        val transfers = automaticFetch({ stops++ }) {
            entered.complete(Unit)
            awaitCancellation()
        }
        val job = launch {
            try {
                transfers.fetchNext(byRule = true)
            } finally {
                transfers.close()
            }
        }
        withTimeout(5_000L) { entered.await() }
        job.cancelAndJoin()
        assertEquals(1, stops)
        reader.blobs.pauseFetch(assertNotNull(reader.blobs.beginFetch(reader.accountId, blob)))
    }

    @Test
    fun `a failed intake check releases the claim exactly once`() = runBlocking {
        var stops = 0
        val transfers = automaticFetch({ stops++ }) { error("Intake failed") }
        assertFailsWith<IllegalStateException> { transfers.fetchNext(byRule = true) }
        transfers.close()
        transfers.close()
        assertEquals(1, stops)
        reader.blobs.pauseFetch(assertNotNull(reader.blobs.beginFetch(reader.accountId, blob)))
    }

    private fun prepare(limit: Long) {
        host.hostGrant(collection, reader.person, GrantLevel.View)
        host.locked { database ->
            val store = host.store()
            val key = store.blobItems(blob).single()
            val value = store.listing(blob).flatMap { store.payloadValues(it.header.id).orEmpty() }
                .first { it.path.startsWith("/attachments/") }
            checkNotNull(host.testAccount).write(
                WritePlace.Collection(collection),
                key.item,
                host.now.toEpochMilliseconds().toULong(),
                listOf(value),
                blobs = mapOf(value.path to listOf(BlobRef(blob, short.toULong()))),
            )
            database.transaction { NativeAccountRows(database, host.store(), host.primitives).rebuild(host.now) }
        }
        handOver(host, reader)
        reader.locked { db ->
            assertEquals(setOf(short.toULong(), size.toULong()), reader.store().listedBlobSizes(blob).toSet())
            db.nativeBlobQueries.updateSize(short, reader.accountId, blob.toByteArray())
        }
        reader.now += 1.days
        reader.intakeLimits = IntakeLimits(entries = limit)
        reader.restart()
    }

    private fun fetch() = runBlocking {
        val counter = AtomicLong()
        val running = link(host, reader, counter)
        try {
            awaitQuiet(counter, running)
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `a listing hint falls back after erasure and ignores bytes kept only for a copy`() {
        prepare(size)
        reader.locked { database ->
            database.transaction {
                val store = reader.store()
                NativeAccountStore.BlobStatements(reader.accountId).load(store)
                val first = store.listing(blob, short.toULong()).single().header.id
                val other = store.listing(blob, size.toULong()).single().header.id
                assertEquals(first, store.firstListing(blob, first) { true })
                assertEquals(null, store.firstListing(blob, first) { false })
                store.erasePayload(first, reader.now, keepBytes = true)
                assertEquals(other, store.firstListing(blob, first) { true })
                store.erasePayload(other, reader.now)
                assertEquals(null, store.firstListing(blob, other) { true })
            }
        }
    }

    @Test
    fun `a void listing at the preferred size cannot hide a counting alternative`() = runBlocking {
        prepare(size)
        reader.locked {
            val entry = reader.store().listing(blob, short.toULong()).single().header.id
            reader.driver.execute(
                null,
                "UPDATE nativeEntry SET verdict = 'Void' WHERE accountId = ? AND entryId = ?",
                2,
            ) {
                bindString(0, reader.accountId)
                bindBytes(1, entry.toByteArray())
            }
        }
        val fetch = assertNotNull(reader.blobs.beginFetch(reader.accountId, blob))
        try {
            assertEquals(size, fetch.size)
        } finally {
            reader.blobs.pauseFetch(fetch)
        }
    }

    @Test
    fun `a larger retry fitting exactly pays the difference`() {
        prepare(size)
        fetch()
        assertTrue(blob.toString().uppercase() in reader.heldBlobs())
        assertEquals(size, reader.intakeOf(host.person, IntakeKind.Entries))
    }

    @Test
    fun `a larger retry one byte over waits through restart until tomorrow`() {
        prepare(size)
        reader.useUp(host.person, IntakeKind.Entries, 1)
        fetch()
        assertFalse(blob.toString().uppercase() in reader.heldBlobs())
        assertEquals(short + 1, reader.intakeOf(host.person, IntakeKind.Entries))
        reader.restart()
        fetch()
        assertFalse(blob.toString().uppercase() in reader.heldBlobs())
        assertEquals(short + 1, reader.intakeOf(host.person, IntakeKind.Entries))
        reader.now += 1.days
        fetch()
        assertTrue(blob.toString().uppercase() in reader.heldBlobs())
        assertEquals(size, reader.intakeOf(host.person, IntakeKind.Entries))
    }
}
