package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import com.artemchep.keyguard.common.model.DKeyguardTransport
import com.artemchep.keyguard.copy.DateFormatterJvm
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDeviceRecord
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceQueue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeInboxReason
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeItemWaits
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeOutgoing
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeerConnection
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeReceivedChanges
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.transfers
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_device_first_seen
import com.artemchep.keyguard.res.native_device_formats
import com.artemchep.keyguard.res.native_device_last_contact
import com.artemchep.keyguard.res.native_device_live_only
import com.artemchep.keyguard.res.native_device_profiles
import com.artemchep.keyguard.res.native_device_relay_size
import com.artemchep.keyguard.res.native_device_removal_received
import com.artemchep.keyguard.res.native_device_reported_at
import com.artemchep.keyguard.res.native_device_versions
import com.artemchep.keyguard.res.native_transfer_reached
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class NativeDeviceDetailsTest {
    private val dates = DateFormatterJvm(LeContext())

    @Test
    fun peerShowsLocalReceiptLastContactAndOnlyItsOwnQueue() = runBlocking {
        val host = firstDevice()
        val peer = pairDevice(host, "B", label = "Tablet", platform = "android")
        val record = assertNotNull(host.peopleQuery().deviceRecord(host.accountId, peer.device).first())
        val met = host.now + 1.days
        val queue = NativeDeviceQueue(
            outgoing = NativeOutgoing(3, met, 1, 1, 0, 0),
            incoming = mapOf(NativeInboxReason.Key to NativeReceivedChanges(2, host.now)),
            canShowLimits = false,
        )
        val screen = NativeFakeScreen()
        try {
            val state = screen.create().nativeDeviceDetailsState(
                host.accountId,
                record,
                dates,
                NativePeers.Capabilities(),
                met,
                NativePeerConnection(DKeyguardTransport.LAN),
                queue,
            )
            assertEquals("Tablet", state.name)
            assertEquals("android", state.platform)
            assertEquals("native_device_connected", state.status)
            assertTrue(state.compatibility.isEmpty())
            val history = state.history.associate { it.title to it.value }
            assertEquals(dates.formatDateTime(host.now), history[Res.string.native_device_first_seen])
            assertEquals(dates.formatDateTime(met), history[Res.string.native_device_last_contact])
            val connection = assertNotNull(state.connection)
            assertEquals(DKeyguardTransport.LAN, connection.transport)
            assertNull(connection.lastContact)
            assertEquals(3, connection.summary.count)
            assertEquals(met, connection.summary.oldest)
            assertTrue(connection.summary.includesRemoval)
            assertEquals("native_sync_changes_plural:2", connection.waiting.single().count)
            val receipt = assertNotNull(connection.waiting.single().receipt)
            assertEquals(host.now, receipt.at)
            assertTrue(receipt.multiple)
            assertNull(connection.onShowLimits)
            assertNotNull(connection.onShowSending).invoke()
            assertEquals(
                NativeTransferRoute(host.accountId, host.device, peer.device, NativeTransferRoute.Kind.Sending),
                screen.routes.single(),
            )
            state.copyId()
            assertEquals(peer.device.toString(), screen.copied.single())
            assertEquals(false, screen.concealed.single())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun openDetailsFollowTheStorageSettingAndAnActualNegotiationUntilRecovery() = realTime {
        val host = firstDevice("A")
        val phone = pairDevice(host, "B")
        settle(listOf(host, phone))
        phone.formats = listOf(2uL)
        phone.restart()
        val id = host.accountId
        val record = assertNotNull(host.peopleQuery().deviceRecord(id, phone.device).first())
        val relay = TestRelay()
        LinkedVault(host, relay).use { local ->
            LinkedVault(phone, relay).use { peer ->
                val presence = NativeDevicePresence(host.manager, host.sessions)
                val sync = NativeSyncStatus(
                    db = host.manager,
                    links = local.links,
                    presence = presence,
                    itemWaits = NativeItemWaits(host.manager, testNativeCrypto),
                    supervisor = null,
                    clock = host.clock,
                )
                val screen = NativeFakeScreen()
                val states = screen.create().peerDetails(id, record, presence, host.transfers(), sync, dates)
                    .filterIsInstance<NativeDeviceDetailsState.Content>()
                    .produceIn(this)
                suspend fun await(matches: (NativeDeviceDetailsState.Content) -> Boolean) =
                    withTimeout(30.seconds) { states.receiveAsFlow().first(matches) }
                try {
                    assertNull(await { true }.connection?.notice)
                    assertNull(local.link())
                    assertTrue(NativeRelayStorage(host.manager).set(id, false))
                    val quiet = await { it.connection?.notice?.title == Res.string.native_device_live_only }
                    assertFalse(assertNotNull(quiet.connection).relayStorage)
                    local.hold()
                    peer.hold()
                    val failed = await { it.connection?.notice?.title == Res.string.native_device_versions }
                    assertEquals("app_link_device_disconnected", failed.status)
                    peer.lock()
                    phone.formats = listOf(1uL)
                    peer.unlock()
                    peer.hold()
                    val connected = await { it.status == "native_device_connected" }
                    assertNull(assertNotNull(connected.connection).notice)
                } finally {
                    states.cancel()
                    screen.scope.cancel()
                }
            }
        }
    }

    @Test
    fun aNegotiationFailureReplacesLastContactUntilThisRegistrationAgrees() = runBlocking {
        val host = firstDevice()
        val peer = pairDevice(host, "B")
        val record = assertNotNull(host.peopleQuery().deviceRecord(host.accountId, peer.device).first())
        val screen = NativeFakeScreen()
        try {
            val queue = NativeDeviceQueue(NativeOutgoing(2, host.now, 0, 0, 0, 0), emptyMap(), false)
            val mismatch = NativeDeviceIssue.VersionMismatch(host.device)
            suspend fun details(
                issue: NativeDeviceIssue?,
                path: NativePeerConnection? = null,
            ) = screen.create().nativeDeviceDetailsState(
                host.accountId,
                record,
                dates,
                NativePeers.Capabilities(formats = listOf(1uL), observedAt = host.now.toEpochMilliseconds()),
                host.now,
                path,
                queue,
                issue,
            )

            val failed = details(mismatch)
            val connection = assertNotNull(failed.connection)
            assertEquals(Res.string.native_device_versions, connection.notice?.title)
            assertEquals("native_device_versions_own", connection.notice?.text)
            assertNull(connection.lastContact)
            assertEquals(1, failed.history.count { it.title == Res.string.native_device_last_contact })
            assertEquals(Res.string.native_device_reported_at, failed.compatibility.first().title)
            assertNotNull(connection.onShowSending)
            assertEquals(2, connection.summary.count)
            val relay = NativeDeviceIssue.RelaySize(host.device)
            val limited = assertNotNull(details(relay).connection)
            assertEquals(Res.string.native_device_relay_size, limited.notice?.title)
            assertEquals("native_device_relay_size_own", limited.notice?.text)
            assertNotNull(limited.onShowSending)
            assertNull(details(relay, NativePeerConnection(DKeyguardTransport.LAN)).connection?.notice)
            assertNull(details(null).connection?.notice)
            assertNull(details(NativeDeviceIssue.VersionMismatch(peer.device)).connection?.notice)
            val live = details(mismatch, NativePeerConnection(null))
            assertEquals("native_device_connected", live.status)
            assertNull(live.connection?.notice)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun sharedDeviceNoticesRespectStorageAvailabilityAndOwnerAccess() = runBlocking {
        val share = smallShare()
        val host = share.host
        val ann = share.ann
        val record = assertNotNull(host.peopleQuery().deviceRecord(host.accountId, ann.device).first())
        val screen = NativeFakeScreen()
        try {
            suspend fun connection(
                issue: NativeDeviceIssue?,
                storage: Boolean = true,
                owner: Boolean = false,
                count: Int = 0,
                device: NativeDeviceRecord = record,
            ) = assertNotNull(
                screen.create().nativeDeviceDetailsState(
                    host.accountId,
                    device,
                    dates,
                    NativePeers.Capabilities(),
                    lastMet = host.now,
                    queue = NativeDeviceQueue(NativeOutgoing(count, null, 0, 0, 0, 0), emptyMap(), owner, storage),
                    issue = issue,
                ).connection,
            )

            val off = connection(null, storage = false)
            assertEquals(Res.string.native_device_live_only, off.notice?.title)
            assertFalse(assertNotNull(off.notice).warning)
            assertNull(off.onShowSending)
            assertFalse(off.relayStorage)
            val size = NativeDeviceIssue.RelaySize(host.device)
            assertNull(connection(size).notice)
            assertEquals(Res.string.native_device_live_only, connection(size, storage = false, count = 1).notice?.title)
            val limited = connection(size, count = 1)
            assertEquals("native_device_relay_size_shared:Ann", limited.notice?.text)
            assertNotNull(limited.onShowSending)
            assertNull(limited.onShowLimits)
            val mismatch = NativeDeviceIssue.VersionMismatch(host.device)
            assertEquals("native_device_versions_shared_named:Ann", connection(mismatch, storage = false).notice?.text)
            val unnamed = record.person.copy(name = null)
            val device = record.copy(
                people = record.people.map { if (it.id == unnamed.id) unnamed else it },
                person = unnamed,
            )
            assertEquals("native_device_versions_shared", connection(mismatch, device = device).notice?.text)
            val pause = NativeDeviceIssue.DailyLimit(host.device, host.now + 1.days, true, TimeZone.of("Asia/Kolkata"))
            val local = pause.reset.toLocalDateTime(pause.timeZone)
            val expected = "${dates.formatTimeShort(local.time)},${dates.formatDateMedium(local.date)}"
            val member = connection(pause)
            assertEquals(Res.string.native_transfer_reached, member.notice?.title)
            assertEquals("native_device_live_reset_relay:$expected", member.notice?.text)
            assertNull(member.onShowLimits)
            assertNull(member.usage)
            assertNotNull(connection(pause, owner = true).onShowLimits)
            assertEquals("native_device_live_reset:$expected", connection(pause, storage = false).notice?.text)
            val unavailable = connection(pause.copy(relayAvailable = false))
            assertEquals("native_device_live_reset:$expected", unavailable.notice?.text)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun guestCutUpdatesOpenDetailsAndSuppressesStaleConnectionAndQueue() = runBlocking {
        val share = smallShare()
        val host = share.host
        val ann = share.ann
        val removedAt = host.now + 1.days
        val records = withTimeout(10.seconds) {
            host.peopleQuery().deviceRecord(host.accountId, ann.device).take(2).onEach {
                if (it?.device?.active == true) {
                    host.now = removedAt
                    host.hostRemove(RemovalTarget.DeviceCut(ann.device))
                }
            }.toList()
        }
        val record = assertNotNull(records.last())
        assertEquals(ann.person, record.person.id)
        assertEquals(host.person, record.removal?.by)
        assertEquals(removedAt, record.removal?.at)
        val screen = NativeFakeScreen()
        try {
            val state = screen.create().nativeDeviceDetailsState(
                host.accountId,
                record,
                dates,
                NativePeers.Capabilities(),
                lastMet = host.now,
                path = NativePeerConnection(DKeyguardTransport.RELAY),
                queue = NativeDeviceQueue(NativeOutgoing(12, host.now, 0, 0, 0, 0), emptyMap(), true),
            )
            assertEquals("native_device_cut_status", state.status)
            assertTrue(state.subtitle.contains("Ann"))
            assertNull(state.connection)
            assertTrue(state.history.any { it.title == Res.string.native_device_removal_received })
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun disconnectedPeersKeepOneLastContactAndEmptyQueuesHaveNoAction() = runBlocking {
        val share = smallShare()
        val host = share.host
        val ann = share.ann
        val record = assertNotNull(host.peopleQuery().deviceRecord(host.accountId, ann.device).first())
        val screen = NativeFakeScreen()
        try {
            val state = screen.create().nativeDeviceDetailsState(
                host.accountId,
                record,
                dates,
                NativePeers.Capabilities(),
                lastMet = host.now,
                queue = NativeDeviceQueue(NativeOutgoing(0, null, 0, 0, 0, 0), emptyMap(), true),
            )
            assertEquals("app_link_device_disconnected", state.status)
            assertTrue(state.history.none { it.title == Res.string.native_device_last_contact })
            val connection = assertNotNull(state.connection)
            assertNull(connection.transport)
            assertNull(connection.onShowSending)
            assertEquals(dates.formatDateTime(host.now), connection.lastContact)
            assertEquals("native_transfer_usage:Ann", connection.usage)
            assertNotNull(connection.onShowLimits).invoke()
            assertEquals(
                NativeTransferRoute(host.accountId, host.device, ann.device, NativeTransferRoute.Kind.Limits),
                screen.routes.single(),
            )
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun offersAreLiveAndScopedToTheReceivingRegistration() = runBlocking {
        val host = firstDevice()
        val peer = pairDevice(host, "B")
        val presence = NativeDevicePresence(host.manager, host.sessions)
        val met = host.now
        val contacts = withTimeout(10.seconds) {
            presence.contact(host.accountId, host.device, peer.device).take(2).onEach { contact ->
                if (contact.capabilities.observedAt == null) {
                    host.locked { db ->
                        db.transaction {
                            val peers = NativePeers(db, host.accountId)
                            peers.recordMet(peer.device, met)
                            peers.recordHello(host.device, peer.device, listOf(1uL), listOf(2), met)
                        }
                    }
                }
            }.toList()
        }
        assertEquals(met.toEpochMilliseconds(), contacts.last().lastMet?.toEpochMilliseconds())
        val stale = presence.contact(host.accountId, peer.device, peer.device).first()
        assertEquals(NativePeers.Capabilities(), stale.capabilities)
        val screen = NativeFakeScreen()
        try {
            val record = assertNotNull(host.peopleQuery().deviceRecord(host.accountId, peer.device).first())
            val state = screen.create().nativeDeviceDetailsState(
                host.accountId,
                record,
                dates,
                contacts.last().capabilities,
            )
            val rows = state.compatibility.associate { it.title to it.value }
            assertEquals("1", rows[Res.string.native_device_formats])
            assertEquals("2", rows[Res.string.native_device_profiles])
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun localDeviceDoesNotShowItsOwnConnectionOrQueue() = runBlocking {
        val host = firstDevice()
        val people = host.peopleQuery()
        assertNull(people.deviceRecord(host.accountId, host.person).first())
        val record = assertNotNull(people.deviceRecord(host.accountId, host.device).first())
        val screen = NativeFakeScreen()
        try {
            val state = screen.create().nativeDeviceDetailsState(
                host.accountId,
                record,
                dates,
                NativePeers.Capabilities(),
            )
            assertEquals("app_link_this_device", state.status)
            assertNull(state.connection)
            assertEquals(listOf(Res.string.native_device_first_seen), state.history.map { it.title })
        } finally {
            screen.scope.cancel()
        }
    }
}
