package com.artemchep.keyguard.provider.keyguard.applink

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.CipherId
import com.artemchep.keyguard.common.model.DAppLinkSyncCategory
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.service.watchtower.WatchtowerSyncToken
import com.artemchep.keyguard.feature.p2psync.model.EntryKind
import com.artemchep.keyguard.feature.p2psync.model.SyncEntry
import com.artemchep.keyguard.provider.bitwarden.usecase.MarkWatchtowerAlertAsReadImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

// One function per scenario.
@Suppress("TooManyFunctions")
class AppLinkWatchtowerReadTest {
    companion object {
        private val WEAK_PASSWORD = DWatchtowerAlertType.WEAK_PASSWORD.value

        private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

        private fun AppLinkTestDevice.tokenOf(
            remoteId: String,
            value: String = "password",
        ): String = WatchtowerSyncToken(membership().groupKeyBase64, crypto).of(remoteId, WEAK_PASSWORD, value)
    }

    @Test
    fun `an alert read on one device is read on the other`() = runTest {
        val (a, b) = linkedPair()
        putAlerts(a, b, items = 2)

        a.readAlertsOf("a-1")
        a.exchangeWith(b)

        assertTrue(b.isAlertRead("b-1"))
        assertFalse(b.isAlertRead("b-2"))
        assertEquals(mapOf(a.tokenOf("item-1") to setOf(a.deviceId)), b.receivedAlertReads())
        // Each device writes its own entry.
        assertEquals(setOf(a.deviceId), a.watchtowerReadEntries().map { it.device }.toSet())
    }

    @Test
    fun `reading all alerts reads them on the other device`() = runTest {
        val (a, b) = linkedPair()
        putAlerts(a, b, items = 20)

        a.readAllAlerts()
        a.exchangeWith(b)

        assertTrue((1..20).all { b.isAlertRead("b-$it") })
    }

    @Test
    fun `reading the alerts of some items reads them on the other device`() = runTest {
        val (a, b) = linkedPair()
        putAlerts(a, b, items = 3)

        b.readAlertsOf(setOf("b-1", "b-3"))
        b.exchangeWith(a)

        assertTrue(a.isAlertRead("a-1"))
        assertFalse(a.isAlertRead("a-2"))
        assertTrue(a.isAlertRead("a-3"))
    }

    @Test
    fun `an alert whose value changed is unread again`() = runTest {
        val (a, b) = linkedPair()
        a.putAlert("a-1", remoteId = "item-1")
        a.readAlertsOf("a-1")
        a.exchangeWith(b)

        // The other device has a newer password on the item.
        b.putAlert("b-1", remoteId = "item-1", value = "another password")

        assertFalse(b.isAlertRead("b-1"))
    }

    @Test
    fun `a resolved alert returning unchanged during the grace period stays read`() = runTest {
        val (a, b) = linkedPair()
        a.putAlert("a", "same")
        b.putAlert("b", "same")
        a.readAlertsOf("a")
        b.receive(a)
        b.putAlert("b", "same", threat = false)
        b.putAlert("b", "same")
        assertTrue(b.isAlertRead("b"))
        b.putAlert("b", "same", value = "changed")
        assertFalse(b.isAlertRead("b"))
    }

    @Test
    fun `an alert read elsewhere is read once it shows up`() = runTest {
        val (a, b) = linkedPair()
        a.putAlert("a-1", remoteId = "item-1")
        a.readAlertsOf("a-1")
        a.exchangeWith(b)

        // The other device gets the item later.
        b.putAlert("b-1", remoteId = "item-1")
        assertTrue(b.isAlertRead("b-1"))

        // Its password changes, so it is a new alert.
        b.time += 1_000
        b.putAlert("b-1", remoteId = "item-1", value = "another password")
        assertFalse(b.isAlertRead("b-1"))
    }

    @Test
    fun `an alert that only now gets its token is read if a linked app read it`() = runTest {
        val (a, b) = linkedPair()
        a.putAlert("a-1", remoteId = "item-1")
        // The item has no remote id on the other device yet.
        b.putAlert("b-1", remoteId = null)
        a.readAlertsOf("a-1")
        a.exchangeWith(b)
        assertFalse(b.isAlertRead("b-1"))

        b.putAlert("b-1", remoteId = "item-1")

        assertTrue(b.isAlertRead("b-1"))
    }

    @Test
    fun `reads on two devices both arrive`() = runTest {
        val (a, b) = linkedPair()
        putAlerts(a, b, items = 2)

        a.readAlertsOf("a-1")
        b.readAlertsOf("b-2")
        a.exchangeWith(b)
        b.exchangeWith(a)

        assertTrue(a.isAlertRead("a-2"))
        assertTrue(b.isAlertRead("b-1"))
        assertEquals(setOf(a.deviceId, b.deviceId), a.watchtowerReadEntries().map { it.device }.toSet())
        assertEquals(a.entries(), b.entries())
    }

    @Test
    fun `alerts read before linking reach both devices`() = runTest {
        val a = AppLinkTestDevice("A")
        val b = AppLinkTestDevice("B")
        listOf(a, b).forEach { device ->
            device.putAlert("${device.name}-1", remoteId = "item-1")
            device.putAlert("${device.name}-2", remoteId = "item-2")
            device.putAlert("${device.name}-3", remoteId = "item-3")
        }
        a.readAlertsOf("A-1")
        b.readAlertsOf("B-2")
        b.readAlertsOf("B-3")

        a.link()
        b.time = a.time + 1
        b.join(a)
        a.exchangeWith(b)

        assertTrue(a.isAlertRead("A-2"))
        assertTrue(a.isAlertRead("A-3"))
        assertTrue(b.isAlertRead("B-1"))
    }

    @Test
    fun `an alert read on two devices is shared by one`() = runTest {
        val a = AppLinkTestDevice("A")
        val b = AppLinkTestDevice("B")
        listOf(a, b).forEach { device ->
            device.putAlert("${device.name}-1", remoteId = "item-1")
            device.readAlertsOf("${device.name}-1")
        }
        a.link()
        b.time = a.time + 1
        b.join(a)

        repeat(2) {
            a.exchangeWith(b)
            b.exchangeWith(a)
        }

        val sharers = a.watchtowerReadEntries().filter { a.tokenOf("item-1") in it.tokens }
        assertEquals(listOf(minOf(a.deviceId, b.deviceId)), sharers.map { it.device })
        assertTrue(a.isAlertRead("A-1"))
        assertTrue(b.isAlertRead("B-1"))
    }

    @Test
    fun `an alert of an item without a remote id stays on its device`() = runTest {
        val (a, b) = linkedPair()
        a.putAlert("a-1", remoteId = null)

        a.readAlertsOf("a-1")
        a.exchangeWith(b)

        assertTrue(a.watchtowerReadEntries().isEmpty())
        assertTrue(b.receivedAlertReads().isEmpty())
    }

    @Test
    fun `leaving the link forgets the reads it shared`() = runTest {
        val (a, b) = linkedPair()
        putAlerts(a, b)
        b.putAlert("b-2", remoteId = "item-2")
        a.readAlertsOf("a-1")
        b.readAlertsOf("b-2")
        a.exchangeWith(b)
        assertTrue(b.receivedAlertReads().isNotEmpty())
        assertTrue(b.ownAlertReads().isNotEmpty())

        b.service.dissolve()

        assertTrue(b.receivedAlertReads().isEmpty())
        assertTrue(b.ownAlertReads().isEmpty())
        // The alerts stay read.
        assertTrue(b.isAlertRead("b-1"))
        assertTrue(b.isAlertRead("b-2"))
    }

    @Test
    fun `an alert marked as unread stays so when other reads arrive`() = runTest {
        val (a, b) = linkedPair()
        putAlerts(a, b, items = 2)
        a.readAlertsOf("a-1")
        a.exchangeWith(b)
        b.db.watchtowerThreatQueries.markAllAsNotRead()

        a.time += 1_000
        a.readAlertsOf("a-2")
        a.exchangeWith(b)

        assertFalse(b.isAlertRead("b-1"))
        assertTrue(b.isAlertRead("b-2"))
    }

    @Test
    fun `an item added again keeps its read alerts`() = runTest {
        val (a, _) = linkedPair()
        a.putAlert("a-1", remoteId = "item-1")
        a.readAlertsOf("a-1")

        // Its account is removed, and added again: the item gets a new local id.
        a.removeItem("a-1")
        a.putAlert("a-1-again", remoteId = "item-1")

        assertTrue(a.isAlertRead("a-1-again"))
    }

    @Test
    fun `a device stops sharing an alert that changed while its item stayed`() = runTest {
        val (a, b) = linkedPair()
        putAlerts(a, b)
        a.readAlertsOf("a-1")
        a.exchangeWith(b)

        // The daily check first observes the absence.
        a.time += 1.days.inWholeMilliseconds
        a.putAlert("a-1", remoteId = "item-1", value = "another password")
        a.materialize()
        // Not before the grace period ends: a check may come back.
        assertTrue(a.tokenOf("item-1") in a.ownAlertReads())

        a.time += (WatchtowerReadSyncCategory.ABSENT_GRACE + 1.days).inWholeMilliseconds
        a.materialize()
        assertFalse(a.tokenOf("item-1") in a.ownAlertReads())

        b.time = a.time + 1
        a.exchangeWith(b)
        assertTrue(a.watchtowerReadEntries().none { it.device == a.deviceId })
        // The other device still has the old alert, read: it shares it now.
        assertTrue(b.isAlertRead("b-1"))
        assertTrue(a.tokenOf("item-1") in b.ownAlertReads())
    }

    @Test
    fun `a device keeps sharing an alert whose item is gone, for a while`() = runTest {
        val (a, _) = linkedPair()
        a.putAlert("a-1", remoteId = "item-1")
        a.readAlertsOf("a-1")

        a.removeItem("a-1")
        a.time += (WatchtowerReadSyncCategory.ABSENT_GRACE + 1.days).inWholeMilliseconds
        a.materialize()
        assertTrue(a.tokenOf("item-1") in a.ownAlertReads())

        a.time += WatchtowerReadSyncCategory.UNSEEN_TTL.inWholeMilliseconds
        a.materialize()
        assertTrue(a.ownAlertReads().isEmpty())
    }

    @Test
    fun `the device with the lowest id takes over the reads of a removed device`() = runTest {
        val (a, b) = linkedPair()
        val c = AppLinkTestDevice("C")
        c.time = a.time + 1
        c.join(a)
        listOf(a, b, c).forEach { device -> device.putAlert("${device.name}-1", remoteId = "item-1") }
        c.readAlertsOf("C-1")
        c.exchangeWith(a)
        b.exchangeWith(a)
        assertTrue(a.isAlertRead("A-1"))
        assertTrue(b.isAlertRead("B-1"))

        a.time += 1_000
        a.revoke(c)
        b.time = a.time + 1
        repeat(2) {
            b.exchangeWith(a)
            a.exchangeWith(b)
        }

        val entries = a.watchtowerReadEntries()
        assertTrue(entries.none { it.device == c.deviceId })
        val sharers = entries.filter { a.tokenOf("item-1") in it.tokens }.map { it.device }
        assertEquals(listOf(minOf(a.deviceId, b.deviceId)), sharers)
        assertTrue(a.isAlertRead("A-1"))
        assertTrue(b.isAlertRead("B-1"))
        assertEquals(a.entries(), b.entries())
    }

    @Test
    fun `a takeover replaces a recent entry and reads previously unapplied tokens immediately`() = runTest {
        val (a, b) = linkedPair().toList().sortedBy { it.deviceId }
        val c = AppLinkTestDevice("C")
        c.time = a.time + 1
        c.join(a)
        a.putAlert("mine", "mine")
        a.readAlertsOf("mine")
        c.putAlert("theirs", "theirs")
        c.readAlertsOf("theirs")
        a.receive(c)
        // A joining device has stored the signed entry before applying its tokens.
        val entry = a.entriesOf(EntryKind.WATCHTOWER_READ).single { readEntryOf(it).device == c.deviceId }
        a.db.watchtowerThreatReadQueries.deleteByEntryId(entryId = entry.id)
        a.putAlert("new", "theirs")
        assertFalse(a.isAlertRead("new"))
        a.time += 1000
        a.revoke(c)
        a.materialize()
        assertTrue(a.isAlertRead("new"))
        val saved = a.watchtowerReadEntries().single()
        assertEquals(a.deviceId, saved.device)
        assertEquals(setOf(a.tokenOf("mine"), a.tokenOf("theirs")), saved.tokens)
        b.putAlert("later", "theirs")
        b.receive(a)
        assertTrue(b.isAlertRead("later"))
    }

    @Test
    fun `revocation during a large receive also publishes a simultaneous user read`() = runTest {
        val (a, c) = linkedPair()
        val tokens = (1..2050).map { c.tokenOf("item-$it") }
        c.adoptAlertReads(tokens)
        c.materialize()
        val last = tokens.max()
        a.putAlert("last", "item-${tokens.indexOf(last) + 1}")
        assertTrue(a.receive(c))
        assertFalse(a.isAlertRead("last"))
        a.putAlert("mine", "mine")
        MarkWatchtowerAlertAsReadImpl(a.dbManager)(CipherId("mine")).bind()
        a.time += 1000
        a.revoke(c)
        assertTrue(a.materialize())
        assertFalse(a.materialize())
        assertTrue(a.isAlertRead("last"))
        val saved = a.watchtowerReadEntries().single()
        assertEquals(a.deviceId, saved.device)
        assertEquals(tokens.toSet() + a.tokenOf("mine"), saved.tokens)
        assertFalse(a.db.watchtowerThreatOwnReadQueries.hasPending().executeAsOne())
    }

    @Test
    fun `a device takes over the reads of a device that wrote nothing for a year`() = runTest {
        val (a, b) = linkedPair()
        putAlerts(a, b)
        b.readAlertsOf("b-1")
        b.exchangeWith(a)

        a.time += (WatchtowerReadSyncCategory.ABANDONED_AFTER + 1.days).inWholeMilliseconds
        a.materialize()

        val entries = a.watchtowerReadEntries()
        assertTrue(entries.none { it.device == b.deviceId })
        assertTrue(a.tokenOf("item-1") in a.ownAlertReads())
        assertTrue(entries.any { it.device == a.deviceId && a.tokenOf("item-1") in it.tokens })
    }

    @Test
    fun `a device writes its entry again every few months`() = runTest {
        val (a, _) = linkedPair()
        a.putAlert("a-1", remoteId = "item-1")
        a.readAlertsOf("a-1")
        val before = a.watchtowerReadEntries().single()

        a.time += (WatchtowerReadSyncCategory.REFRESH_AFTER - 1.days).inWholeMilliseconds
        a.materialize()
        assertEquals(before.stamp, a.watchtowerReadEntries().single().stamp)

        a.time += 2.days.inWholeMilliseconds
        a.materialize()
        val after = a.watchtowerReadEntries().single()
        assertTrue(after.stamp > before.stamp)
        assertEquals(before.tokens, after.tokens)
    }

    @Test
    fun `a device rewrites an entry on its own at most once an hour`() = runTest {
        val (a, _) = linkedPair()
        a.putAlert("a-1", remoteId = "item-1")
        a.readAlertsOf("a-1")
        // Something else than its user changed what it shares.
        a.putAlert("a-2", remoteId = "item-2")
        a.adoptAlertReads(listOf(a.tokenOf("item-2")))

        suspend fun rewritten(after: Duration): Boolean {
            a.time += after.inWholeMilliseconds
            a.materialize()
            return a.tokenOf("item-2") in a.watchtowerReadEntries().single().tokens
        }
        assertFalse(rewritten(Duration.ZERO))
        assertFalse(rewritten(30.minutes))
        assertTrue(rewritten(31.minutes))
    }

    @Test
    fun `a body that is not the read alerts of its device is not written`() = runTest {
        val (a, b) = linkedPair()
        val category = WatchtowerReadSyncCategory(sha256 = ::sha256, now = { Instant.fromEpochMilliseconds(b.time) })
        val token = a.tokenOf("item-1")
        val id = WatchtowerReadShards.entryIdOf(a.deviceId, 0, ::sha256)

        suspend fun write(
            id: String,
            body: JsonObject,
        ) = b.dbManager.mutate("test") { database ->
            category.write(database, id, body, Instant.fromEpochMilliseconds(b.time), budget())
        }.bind()

        fun body(
            device: String?,
            tokens: String,
        ) = buildJsonObject {
            if (device != null) put("d", device)
            put("t", tokens)
        }
        val packed = WatchtowerReadShards.pack(listOf(token))
        assertEquals(AppSyncWrite.REFUSED, write(id, body(device = null, packed)))
        assertEquals(AppSyncWrite.REFUSED, write(id, body(a.deviceId, "$packed=")))
        assertEquals(AppSyncWrite.REFUSED, write(id, body(a.deviceId, "not tokens")))
        // The entry of another device, or of no device.
        val other = WatchtowerReadShards.entryIdOf(b.deviceId, 0, ::sha256)
        assertEquals(AppSyncWrite.REFUSED, write(other, body(a.deviceId, packed)))
        assertEquals(AppSyncWrite.REFUSED, write("0b6c1f8e-2d3a-4e5f-9a7b-8c6d5e4f3a2b", body(a.deviceId, packed)))
        assertTrue(b.receivedAlertReads().isEmpty())

        assertEquals(AppSyncWrite.WRITTEN, write(id, body(a.deviceId, packed)))
        assertEquals(mapOf(token to setOf(a.deviceId)), b.receivedAlertReads())
    }

    @Test
    fun `a committed read survives a delayed pass and never exposes the value`() = runTest {
        val (a, b) = linkedPair()
        val secret = "private-test-credential"
        a.putAlert("a", "same", secret)
        b.putAlert("b", "same", secret)
        MarkWatchtowerAlertAsReadImpl(a.dbManager)(CipherId("a")).bind()
        assertTrue(a.isAlertRead("a"))
        assertTrue(a.db.watchtowerThreatOwnReadQueries.hasPending().executeAsOne())
        assertTrue(a.watchtowerReadEntries().isEmpty())
        a.materialize()
        assertFalse(a.db.watchtowerThreatOwnReadQueries.hasPending().executeAsOne())
        val body = a.entriesOf(EntryKind.WATCHTOWER_READ).single().body.toString()
        assertFalse(secret in body)
        b.receive(a)
        assertTrue(b.isAlertRead("b"))
    }

    @Test
    fun `a category off in either direction waits until enabled`() = runTest {
        val (a, b) = linkedPair()
        val category = DAppLinkSyncCategory.WATCHTOWER_READ
        a.putAlert("a", "same")
        b.putAlert("b", "same")
        a.components.switches.set(category, false).bind()
        a.readAlertsOf("a")
        assertFalse(a.components.sync.pendingReads().first())
        b.receive(a)
        assertFalse(b.isAlertRead("b"))
        b.components.switches.set(category, false).bind()
        a.components.switches.set(category, true).bind()
        assertTrue(a.components.sync.pendingReads().first())
        a.materialize()
        b.receive(a)
        assertFalse(b.isAlertRead("b"))
        b.components.switches.set(category, true).bind()
        b.receive(a)
        assertTrue(b.isAlertRead("b"))
    }

    @Test
    fun `a device that does not know the reads does not hold back the others`() = runTest {
        val (a, b) = linkedPair()
        val c = AppLinkTestDevice("C")
        c.time = a.time + 1
        c.join(a)
        c.time += 1000
        c.forgetKinds(EntryKind.WATCHTOWER_READ)
        a.receive(c)
        b.receive(a)
        putAlerts(a, b, items = 2)
        MarkWatchtowerAlertAsReadImpl(a.dbManager)(CipherId("a-1")).bind()
        assertTrue(a.components.sync.pendingReads().first())
        a.materialize()
        assertFalse(a.components.sync.pendingReads().first())
        b.readAlertsOf("b-2")
        a.exchangeWith(b)
        assertTrue(a.isAlertRead("a-2"))
        assertTrue(b.isAlertRead("b-1"))
    }

    @Test
    fun `a device that does not know the reads never takes over those of a removed device`() = runTest {
        val (old, taker) = linkedPair().toList().sortedBy { it.deviceId }
        val gone = AppLinkTestDevice("C")
        gone.time = maxOf(old.time, taker.time) + 1
        gone.join(old)
        taker.receive(old)
        gone.putAlert("alert", remoteId = "item")
        gone.readAlertsOf("alert")
        old.time = gone.time + 1000
        old.forgetKinds(EntryKind.WATCHTOWER_READ)
        taker.time = old.time
        taker.receive(old)
        taker.receive(gone)

        // The other device has the lowest id, but can not do it.
        taker.time += 1000
        taker.revoke(gone)
        taker.materialize()
        val entry = taker.watchtowerReadEntries().single()
        assertEquals(taker.deviceId, entry.device)
        assertEquals(setOf(taker.tokenOf("item")), entry.tokens)
    }

    @Test
    fun `a new link gets distinct tokens and keeps local reads`() = runTest {
        val (a, _) = linkedPair()
        a.putAlert("a", "same")
        a.readAlertsOf("a")
        val token = a.ownAlertReads().single()
        a.service.dissolve()
        a.link()
        assertTrue(a.isAlertRead("a"))
        assertNotEquals(token, a.ownAlertReads().single())
    }

    @Test
    fun `backfill and large receives finish local batches before the exchange`() = runTest {
        val (a, b) = linkedPair()
        repeat(257) { a.putAlert("a-$it", "item-$it") }
        a.db.watchtowerThreatQueries.markAllAsRead()
        a.db.watchtowerThreatQueries.forgetTokens()
        var exchanges = 0
        val publisher = a.readSync { _, _ ->
            exchanges++
            assertEquals(257, a.watchtowerReadEntries().single().tokens.size)
            false
        }
        try {
            assertTrue(publisher.pass())
            assertEquals(1, exchanges)
        } finally {
            publisher.close()
        }

        val tokens = (1..2050).map { b.tokenOf("other-$it") }
        b.adoptAlertReads(tokens)
        b.materialize()
        a.post(b)
        val receiver = a.readSync { _, _ ->
            exchanges++
            assertEquals(tokens.toSet(), a.receivedAlertReads().keys)
            false
        }
        try {
            assertTrue(receiver.pass())
            assertEquals(2, exchanges)
        } finally {
            receiver.close()
        }
    }

    @Test
    fun `an oversized pass resumes from the stored entry after the sender disconnects`() = runTest {
        val (a, b) = linkedPair()
        val tokens = (1..2050).map { a.tokenOf("item-$it") }
        a.adoptAlertReads(tokens)
        a.materialize()
        assertTrue(b.receive(a))
        assertEquals(1024, b.receivedAlertReads().size)
        assertTrue(b.materialize())
        assertFalse(b.materialize())
        assertEquals(tokens.toSet(), b.receivedAlertReads().keys)
        assertTrue(b.db.watchtowerThreatReadQueries.getDeferred().executeAsList().isEmpty())
    }

    @Test
    fun `an updated device resumes the reads that do not fit its first pass`() = runTest {
        val (a, b) = linkedPair()
        b.forgetKinds(EntryKind.WATCHTOWER_READ)
        val tokens = (1..2050).map { a.tokenOf("item-$it") }
        a.adoptAlertReads(tokens)
        a.materialize()
        b.receiveWithout(a, EntryKind.WATCHTOWER_READ)
        assertTrue(b.receivedAlertReads().isEmpty())

        assertTrue(b.materialize())
        assertEquals(1024, b.receivedAlertReads().size)
        assertTrue(b.materialize())
        assertFalse(b.materialize())
        assertEquals(tokens.toSet(), b.receivedAlertReads().keys)
    }

    private fun budget() = AppSyncWriteBudget(rows = WordlistBlob.MAX_WORDS)

    /** A live entry of read alerts: its device, its tokens and its newest stamp. */
    private data class ReadEntry(
        val device: String,
        val tokens: Set<String>,
        val stamp: Long,
    )

    private fun AppLinkTestDevice.watchtowerReadEntries(): List<ReadEntry> = entries()
        .values
        .filter { it.knownKind == EntryKind.WATCHTOWER_READ && !it.deleted }
        .map(::readEntryOf)

    private fun readEntryOf(entry: SyncEntry): ReadEntry {
        val version = entry.normalized().versions.maxBy { it.stamp }
        val device = (version.body["d"] as JsonPrimitive).content
        val tokens = (version.body["t"] as JsonPrimitive).content
        return ReadEntry(
            device = device,
            tokens = WatchtowerReadShards.unpackOrNull(tokens).orEmpty().toSet(),
            stamp = version.stamp.wall,
        )
    }

    /** Gives both devices the same alerts with different local item IDs. */
    private suspend fun putAlerts(
        a: AppLinkTestDevice,
        b: AppLinkTestDevice,
        items: Int = 1,
    ) {
        for (index in 1..items) {
            a.putAlert("a-$index", remoteId = "item-$index")
            b.putAlert("b-$index", remoteId = "item-$index")
        }
    }

    private suspend fun linkedPair(): Pair<AppLinkTestDevice, AppLinkTestDevice> {
        val a = AppLinkTestDevice("A")
        val b = AppLinkTestDevice("B")
        a.time = Clock.System.now().toEpochMilliseconds()
        a.link()
        b.time = a.time + 1
        b.join(a)
        return a to b
    }
}
