package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.usecase.SyncByNativeAccountTokenImpl
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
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
        supervisor = null,
        clock = clock,
        failures = vault.failures,
    )

    private suspend fun NativeSyncStatus.await(
        device: SyncDevice,
        predicate: (NativeSyncSnapshot) -> Boolean,
    ): NativeSyncSnapshot = withTimeout(60.seconds) { status(device.accountId).first(predicate) }
}
