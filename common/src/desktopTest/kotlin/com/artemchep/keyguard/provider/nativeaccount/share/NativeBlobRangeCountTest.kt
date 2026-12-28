package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.mayHandBlob
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.intakeBytes
import com.artemchep.keyguard.provider.nativeaccount.sync.sessionOf
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver as EntryReads

/**
 * A range of a blob counts against the person who asks for it only
 * where it is handed. A range of a blob the peer may not be handed is answered "none" and counts
 * against nobody.
 */
class NativeBlobRangeCountTest {
    @Test
    fun `automatic downloads check a bounded number of listings per file`() = runBlocking {
        val host = firstDevice("H", type = AccountType.Shareable)
        val work = host.createCollection("Work")
        val reads = CountingDriver(openDriver())
        val guest = inviteGuest(host, "Ann", reads)
        host.grant(work, guest.person, GrantLevel.View)
        val count = 16
        host.addItemWithFiles("Files", work, *Array(count) { "$it.bin" to Random(it).nextBytes(64) })
        guest.blobsOn = false
        guest.restart()
        settle(listOf(host, guest))
        guest.blobsOn = true
        guest.restart()
        assertEquals(count, guest.blobs.wantedByRule(guest.accountId).size)
        val before = reads.blobListings.get()
        val running = recordedLink(host, guest, AtomicLong(), Wire())
        try {
            withTimeout(10_000) {
                while (guest.heldBlobs().size < count) delay(10)
            }
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertEquals(host.heldBlobs(), guest.heldBlobs())
        val listings = reads.blobListings.get() - before
        assertTrue(listings in count.toLong()..5L * count, "$listings listing reads for $count files")
    }

    @Test
    fun `requesting more ranges rechecks one listing without scanning the item again`() = runBlocking {
        val host = shareableHost()
        val work = host.createCollection("Work")
        val reads = EntryReads(openDriver())
        val guest = inviteGuest(host, "Ann", reads)
        host.grant(work, guest.person, GrantLevel.View)
        host.addItemWithFiles("File", work, "a.bin" to Random(7).nextBytes(5 * 1024 * 1024))
        val blob = Id.parseHex(host.heldBlobs().single())
        val counter = AtomicLong()
        val wire = Wire()
        val running = recordedLink(host, guest, counter, wire)
        try {
            awaitQuiet(counter, running)
            assertFalse(guest.blobs.isHeld(guest.accountId, blob))
            reads.itemLookups = 0
            assertTrue(guest.sessions.fetchOnDemand(guest.accountId, blob, 30_000) { _, _ -> })
            assertTrue(guest.blobs.isHeld(guest.accountId, blob))
            assertTrue(wire.given.count { it.message is SessionMessage.BlobAsk } > 2)
            assertEquals(1, reads.itemLookups)
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `each range reads one balance and each piece checks the listing without reloading statements`() = runBlocking {
        val reads = CountingDriver(openDriver())
        val host = firstDevice("H", reads, AccountType.Shareable)
        val work = host.createCollection("Work")
        val guest = inviteGuest(host, "Ann")
        host.grant(work, guest.person, GrantLevel.View)
        settle(listOf(host, guest))
        host.addItemWithFiles("File", work, "a.bin" to Random(6).nextBytes(3 * 1024 * 1024))
        val before = reads.statementLoads.get()
        val listings = reads.blobListings.get()
        val balances = reads.intakeBalanceReads.get()
        val counter = AtomicLong()
        val wire = Wire()
        val running = recordedLink(host, guest, counter, wire)
        try {
            awaitQuiet(counter, running)
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        val ranges = wire.given.map { it.message }.filterIsInstance<SessionMessage.BlobAsk>()
        val pieces = wire.given.count { it.message is SessionMessage.BlobData }
        val loads = reads.statementLoads.get() - before
        println("File transfer used $loads full statement reads for $pieces data messages and ${ranges.size} asks")
        assertTrue(ranges.size > 1 && pieces > ranges.size)
        assertEquals(host.heldBlobs().single(), guest.heldBlobs().single())
        assertEquals(ranges.sumOf { it.length.toLong() }, host.intakeOf(guest.person, IntakeKind.BlobRanges))
        assertTrue(reads.blobListings.get() - listings >= ranges.size + pieces)
        // The session also loads statements to exchange entries and plan its ordinary slices.
        assertTrue(loads < pieces, "$loads full statement reads for $pieces data messages and ${ranges.size} asks")
        assertEquals(ranges.size.toLong(), reads.intakeBalanceReads.get() - balances)
    }

    @Test
    fun `a session reuses statements only for the same device and state number`() {
        val reads = CountingDriver(openDriver())
        val host = firstDevice("H", reads, AccountType.Shareable)
        val work = host.createCollection("Work")
        val guest = inviteGuest(host, "Ann")
        host.hostGrant(work, guest.person, GrantLevel.View)
        host.addItemWithFiles("File", work, "a.bin" to Random(7).nextBytes(FILE_BYTES))
        val blob = Id.parseHex(host.heldBlobs().single())
        val snapshot = NativeAccountStore.BlobStatements(host.accountId)
        fun allowed() = host.locked { db ->
            db.transactionWithResult {
                val store = host.store()
                snapshot.load(store)
                mayHandBlob(store, guest.device, blob)
            }
        }
        val before = reads.statementLoads.get()
        repeat(3) { assertTrue(allowed()) }
        assertEquals(1L, reads.statementLoads.get() - before)
        host.hostRemove(RemovalTarget.Revoke(host.grantOf(work, guest.person)))
        val after = reads.statementLoads.get()
        repeat(2) { assertFalse(allowed()) }
        assertEquals(1L, reads.statementLoads.get() - after)
        host.locked { db ->
            db.transaction {
                val restored = NativeAccountStore(db, host.token.copy(device = null), host.primitives)
                snapshot.load(restored)
                assertNull(restored.statements().device)
            }
        }
    }

    @Test
    fun `a range of a blob the peer may not be handed is answered none and counts nothing`() {
        val host = shareableHost("H")
        val work = host.createCollection("Work")
        val guest = inviteGuest(host, "Ann")
        host.addItemWithFiles("With a file", work, "a.bin" to Random(5).nextBytes(FILE_BYTES))
        settle(listOf(host, guest))
        val blob = Id.parseHex(host.heldBlobs().single())
        val counted = host.intakeBytes()

        // The guest, who has no grant on Work, asks the host for a range of its blob.
        // The ask is made outside the guest's session, which then closes on the answer it did not
        // ask for: what matters is what the host counted.
        var done = false
        sessionOf(guest, host) { message ->
            if (done || message !is SessionMessage.Hello) return@sessionOf listOf(message)
            done = true
            val transfer = PublicBytes(testNativeCrypto.randomBytes(16))
            listOf(message, SessionMessage.BlobAsk(blob, transfer, 0uL, RANGE_BYTES.toULong()))
        }
        assertEquals(counted, host.intakeBytes(), "A range that was not handed was counted.")
    }

    private companion object {
        const val FILE_BYTES = 10_000
        const val RANGE_BYTES = 4_000
    }
}
