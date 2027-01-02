package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayQueues
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeItemWaits
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.queueOnly
import com.artemchep.keyguard.provider.nativeaccount.sync.queueWithRefusedChanges
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.slotTo
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.tinyMail
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.usecase.SyncByNativeAccountTokenImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * What a screen reads of the link of a native account: the link while one runs, a new one once
 * the last lease went and another came, and its relay connection, its rooms and its rounds of
 * fetching as they change.
 */
class NativeLinkStatusTest {
    @Test
    fun rejectedMessageOnlyFlagsItsRecipientWhileItsOriginalChangesArePending() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val previous = a.saved(NativeChange.NewItem(noteRow("Previous"))).entries
        settle(listOf(a, b, c))
        val mail = TestMail()
        val queue = a.queueWithRefusedChanges(mail, b)
        LinkedVault(a, mail.relay, queues = KeyguardRelayQueues { queue }).use { vault ->
            val status = a.linkedStatus(vault)
            val hold = vault.hold()
            assertFalse(vault.links.leave.leaveDue(a.accountId))
            val blocked = status.await(a) { it.mailboxLimited && it.deviceIssues.isNotEmpty() }
            assertEquals(mapOf(b.device to NativeDeviceIssue.RelaySize(a.device)), blocked.deviceIssues)
            assertEquals(4, queue.count("PUT", a.slotTo(b.device)))
            assertEquals(1, status.affectedDevices(a.accountId).first())
            assertEquals(12, mail.opened(a, c).sumOf { it.entries.size })
            // Replace the rejected work without changing the registration or clearing the whole outbox.
            val issues = status.deviceIssues(a.accountId).produceIn(this)
            try {
                assertEquals(blocked.deviceIssues, issues.receive())
                a.queueOnly(b, previous)
                assertTrue(withTimeout(10.seconds) { issues.receive() }.isEmpty())
                assertTrue(status.status(a.accountId).first().outbox.any { it.device == b.device && it.count > 0 })
            } finally {
                issues.cancel()
            }
            hold.cancelAndJoin()
            assertTrue(vault.links.leave.sizeBlocks(a.accountId).first().isEmpty())
        }
    }

    @Test
    fun aLiveExchangeClearsTheSizeWarningAndDeliversTheChanges() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val mail = TestMail()
        val queue = a.queueWithRefusedChanges(mail, b)
        LinkedVault(a, mail.relay, queues = KeyguardRelayQueues { queue }).use { vault ->
            val status = a.linkedStatus(vault)
            vault.hold()
            assertFalse(vault.links.leave.leaveDue(a.accountId))
            val blocked = status.await(a) { it.deviceIssues.isNotEmpty() }
            assertEquals(mapOf(b.device to NativeDeviceIssue.RelaySize(a.device)), blocked.deviceIssues)
            assertTrue(blocked.mailboxLimited)
            assertEquals(12, blocked.outbox.single().count)
            LinkedVault(b, mail.relay).use { peer ->
                peer.hold()
                status.await(a) { it.presence[b.device]?.connected == true && it.deviceIssues.isEmpty() }
                status.await(a) { it.outbox.isEmpty() && it.deviceIssues.isEmpty() }
                assertEquals(0, status.affectedDevices(a.accountId).first())
                awaitSynced(a, b)
                assertTrue(mail.opened(a, b).all { it.entries.isEmpty() })
            }
        }
    }

    @Test
    fun relayRefusalEndsWithItsConnectionEvenIfNothingHasLeftTheOutbox() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val mail = TestMail()
        val queue = a.queueWithRefusedChanges(mail, b)
        LinkedVault(a, mail.relay, queues = KeyguardRelayQueues { queue }).use { vault ->
            val status = a.linkedStatus(vault)
            vault.hold()
            assertFalse(vault.links.leave.leaveDue(a.accountId))
            status.await(a) { b.device in it.deviceIssues }
            val reconnect = CompletableDeferred<Unit>()
            vault.wireOf().beforeDial = { reconnect.await() }
            vault.wireOf().dropAll()
            val closed = status.await(a) { it.running && it.relay !is RelayHoldState.Open && it.deviceIssues.isEmpty() }
            assertEquals(12, closed.outbox.single().count)
            assertEquals(0, status.affectedDevices(a.accountId).first())
            reconnect.complete(Unit)
            status.await(a) { it.relay is RelayHoldState.Open }
            assertFalse(vault.links.leave.leaveDue(a.accountId))
            status.await(a) { b.device in it.deviceIssues }
            assertTrue(NativeRelayStorage(a.manager).set(a.accountId, false))
            status.await(a) { it.outbox.isEmpty() && it.deviceIssues.isEmpty() }
            assertEquals(0, status.affectedDevices(a.accountId).first())
        }
    }

    @Test
    fun aControlMessageSizeLimitIsAccountWideEvenWhenANewChangeArrives() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val mail = tinyMail()
        // A format-one setting is ordinary work. It will be left to a live session,
        // and only the separate message about the local tips hits a terminal size limit.
        takeByHand(a, a, Bundle(statements = listOf(a.laterBuildSettings(1uL))))
        LinkedVault(a, mail.relay).use { vault ->
            val status = a.linkedStatus(vault)
            vault.hold()
            assertFalse(vault.links.leave.leaveDue(a.accountId))
            val control = status.await(a) { it.mailboxLimited }
            assertTrue(control.outbox.isEmpty())
            assertTrue(control.deviceIssues.isEmpty())
            a.saved(NativeChange.NewItem(noteRow("Later")))
            assertTrue(status.await(a) { it.outbox.isNotEmpty() }.deviceIssues.isEmpty())
            assertEquals(0, status.affectedDevices(a.accountId).first())
        }
    }

    @Test
    fun observedVersionMismatchClearsOnAgreementAndDoesNotSurviveTheLink() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        b.formats = listOf(2uL)
        b.restart()
        val relay = TestRelay()
        LinkedVault(a, relay).use { local ->
            LinkedVault(b, relay).use { peer ->
                val status = a.linkedStatus(local)
                val mismatch = mapOf(b.device to NativeDeviceIssue.VersionMismatch(a.device))
                // A read must not acquire a lease.
                assertEquals(0, status.affectedDevices(a.accountId).first())
                assertNull(local.link())
                local.hold()
                peer.hold()
                val failed = status.await(a) { it.deviceIssues.isNotEmpty() }
                assertEquals(mismatch, failed.deviceIssues)
                assertEquals(mismatch, status.deviceIssues(a.accountId).first())
                assertEquals(1, status.affectedDevices(a.accountId).first())
                assertTrue(failed.outbox.isEmpty() && failed.inbox.isEmpty())

                // The active link may outlive visibility of the profile.
                val profile = a.locked { it.profileQueries.getByAccountId(a.accountId).executeAsOne() }
                a.locked { db ->
                    db.profileQueries.insert(profile.data_.copy(hidden = true), profile.accountId, profile.profileId)
                }
                assertTrue(status.deviceIssues(a.accountId).first().isEmpty())
                a.locked { db -> db.profileQueries.insert(profile.data_, profile.accountId, profile.profileId) }
                assertEquals(mismatch, status.deviceIssues(a.accountId).first())

                peer.lock()
                b.formats = listOf(1uL)
                peer.unlock()
                peer.hold()
                status.await(a) { it.deviceIssues.isEmpty() && it.presence[b.device]?.connected == true }
                assertEquals(0, status.affectedDevices(a.accountId).first())

                peer.lock()
                b.formats = listOf(2uL)
                peer.unlock()
                peer.hold()
                status.await(a) { it.deviceIssues == mismatch }
                local.lock()
                assertTrue(status.await(a) { !it.running }.deviceIssues.isEmpty())
                assertTrue(status.deviceIssues(a.accountId).first().isEmpty())
            }
        }
    }

    @Test
    fun `the sync caller reports what happened after the last lease closed`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        LinkedVault(a, relay).use { va ->
            val status = a.linkedStatus(va)
            val sync = SyncByNativeAccountTokenImpl(
                db = a.manager,
                crypto = testNativeCrypto,
                clock = a.clock,
                blobs = testNativeBlobStore(a.manager),
                links = va.links,
                status = status,
            )
            sync(a.token).bind()
            assertFalse(status.await(a) { it.lastSync?.done == false }.running)
            LinkedVault(b, relay).use { vb ->
                vb.hold()
                sync(a.token).bind()
                assertFalse(status.await(a) { it.lastSync?.done == true }.running)
            }
        }
    }

    @Test
    fun `the link of an account shows while one runs, and a new one after it was let go`() = realTime {
        val a = firstDevice("A")
        LinkedVault(a, TestRelay()).use { va ->
            val seen = MutableStateFlow<List<NativeAccountLink?>>(emptyList())
            val collector = launch {
                va.links.linkOf(a.accountId).collect { link -> seen.update { it + listOf(link) } }
            }
            try {
                eventually { seen.value == listOf(null) }
                val hold = va.hold()
                eventually { seen.value.lastOrNull() != null }
                val first = assertNotNull(seen.value.last())
                assertSame(va.link(), first)

                hold.cancelAndJoin()
                eventually { seen.value.last() == null }
                va.hold()
                eventually { seen.value.last() != null }
                val second = assertNotNull(seen.value.last())
                assertNotSame(first, second)
                assertSame(va.link(), second)
                // One emission for each change, none for a lease that changes nothing.
                assertEquals(listOf(null, first, null, second), seen.value)
            } finally {
                collector.cancelAndJoin()
            }
        }
    }

    @Test
    fun `the relay, the rooms, the rounds and the presence show as they change, and go with the link`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        LinkedVault(a, mail.relay).use { va ->
            LinkedVault(b, mail.relay).use { vb ->
                val status = a.linkedStatus(va)
                assertFalse(status.await(a) { true }.running)

                val hold = va.hold()
                vb.hold()
                val live = status.await(a) { snapshot ->
                    snapshot.running &&
                        snapshot.relay is RelayHoldState.Open &&
                        snapshot.rooms[b.device]?.present == true &&
                        snapshot.presence[b.device]?.connected == true &&
                        snapshot.lastRoundAt != null
                }
                assertNull(live.relayFailure)
                assertEquals(NativeFetchEnd.Done, live.lastRound?.end)
                // When it ended, by the device's clock.
                val roundAt = assertNotNull(live.lastRoundAt)
                assertTrue(roundAt <= a.now, "The round ended at $roundAt, after ${a.now}.")
                // The link's own flows say the same.
                val link = assertNotNull(va.link())
                assertTrue(link.relay.value?.state is RelayHoldState.Open)
                assertEquals(true, link.rooms.value[b.device]?.joined)
                assertNotNull(link.lastRound.value)

                // Let go, the link and what it showed go; a new link starts from nothing.
                hold.cancelAndJoin()
                val gone = status.await(a) { !it.running }
                assertNull(gone.relay)
                assertEquals(emptyMap(), gone.rooms)
                assertNull(gone.lastRoundAt)
                va.hold()
                status.await(a) { it.running && it.relay is RelayHoldState.Open }
            }
        }
    }

    @Test
    fun `a relay error stays with the link while it connects again, for a screen that opens then too`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        mail.relay.refusal = RelayError.Unauthorized
        mail.relay.reachable = false
        // A screen is told at once.
        LinkedVault(a, mail.relay, timings = FAST_LINK_TIMINGS.copy(outOfReachMs = 0L)).use { va ->
            val hold = va.hold()
            val link = withTimeout(60.seconds) { va.links.linkOf(a.accountId).filterNotNull().first() }
            withTimeout(60.seconds) { link.relay.first { it?.error == RelayError.Unauthorized } }
            // The next connection connects, and the error stays.
            val connecting = withTimeout(60.seconds) { link.relay.first { it?.state == RelayHoldState.Connecting } }
            assertEquals(RelayError.Unauthorized, connecting?.error)

            // A screen that opens now sees why from its first snapshot on.
            va.failures.relayFailure(a.accountId).first { it != null }
            val status = a.linkedStatus(va)
            val first = status.await(a) { it.running }
            assertEquals(SyncFailureCause.RELAY_REFUSED, first.relayFailure)

            // Once a connection opens, the error goes; a dial that left before may still fail
            // after it, and bring it back for a moment. With the link, everything goes.
            mail.relay.reachable = true
            status.await(a) { it.relay is RelayHoldState.Open && it.relayFailure == null }
            hold.cancelAndJoin()
            val gone = status.await(a) { !it.running }
            assertNull(gone.relayFailure)
        }
    }

    /** The sync of [this] device's accounts as the screens read it, with the links of [vault]. */
    private fun SyncDevice.linkedStatus(vault: LinkedVault) = NativeSyncStatus(
        db = manager,
        links = vault.links,
        presence = NativeDevicePresence(manager, sessions),
        itemWaits = NativeItemWaits(manager, testNativeCrypto),
        supervisor = null,
        clock = clock,
        failures = vault.failures,
    )

    private suspend fun NativeSyncStatus.await(
        device: SyncDevice,
        predicate: (NativeSyncSnapshot) -> Boolean,
    ): NativeSyncSnapshot = withTimeout(60.seconds) { status(device.accountId).first(predicate) }
}
