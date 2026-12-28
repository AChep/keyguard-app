package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativePersonDevice
import com.artemchep.keyguard.provider.nativeaccount.people.NativeThisDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeOutboxWait
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createNativeAccountToken
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/** The one list of a vault's other devices, which the sync popup and the sync screen read. */
class NativeSyncDevicesTest {
    private val here = Id.of(byteArrayOf(1))
    private val at = TEST_INSTANT

    private val connected = NativePeerPresence(connected = true, lastMet = at - 9.hours)

    private fun met(hoursAgo: Int) = NativePeerPresence(connected = false, lastMet = at - hoursAgo.hours)

    // By name, as the peers are: the order they keep where nothing else tells them apart.
    private val a = device(2, "A")
    private val b = device(3, "B")
    private val c = device(4, "C")
    private val d = device(5, "D")
    private val e = device(6, "E")
    private val f = device(7, "F")

    @Test
    fun `devices with changes waiting come first, then connected, then by last met, then never met`() {
        val devices = devices(
            own = listOf(a, b, c, d, e, f),
            presence = mapOf(
                b.id to met(hoursAgo = 5),
                c.id to met(hoursAgo = 2),
                d.id to connected,
                e.id to met(hoursAgo = 1),
            ),
            outbox = listOf(wait(e, count = 3), wait(f, count = 12)),
        )
        assertEquals(listOf("F", "E", "D", "C", "B", "A"), devices.map { it.device.label })
    }

    @Test
    fun `equal devices keep the order of the peers`() {
        fun labels(
            presence: Map<Id, NativePeerPresence> = emptyMap(),
            outbox: List<NativeOutboxWait> = emptyList(),
        ) = devices(listOf(a, b, c), presence, outbox).map { it.device.label }

        val order = listOf("A", "B", "C")
        assertEquals(order, labels())
        // The last session of a connected device says nothing: it runs now.
        val sessions = mapOf(a.id to connected.copy(lastMet = null), b.id to connected, c.id to connected)
        assertEquals(order, labels(presence = sessions))
        assertEquals(order, labels(presence = listOf(a, b, c).associate { it.id to met(hoursAgo = 1) }))
        // As many changes: who is connected does not matter.
        assertEquals(
            order,
            labels(presence = mapOf(c.id to connected), outbox = listOf(c, b, a).map { wait(it, count = 2) }),
        )
    }

    @Test
    fun `a device says what waits for it, and nothing where nothing does`() {
        val devices = devices(
            own = listOf(a, b, c),
            outbox = listOf(
                wait(a, count = 12),
                wait(b, count = 0),
                // Not of the account any more.
                wait(device(9, "Gone"), count = 4),
            ),
        )
        assertEquals(listOf("A", "B", "C"), devices.map { it.device.label })
        assertEquals(listOf("native_sync_changes_plural:12", null, null), devices.map { it.changes })
        assertEquals(listOf(at, null, null), devices.map { it.oldest })
    }

    @Test
    fun `a device of a guest is named with the person, after this person's own`() {
        val devices = devices(own = listOf(f), guest = listOf(a, b))
        assertEquals(
            listOf("F", "native_device_of_person:Sam,A", "native_device_of_person:Sam,B"),
            devices.map { it.device.label },
        )
    }

    @Test
    fun `a device shows how this one reaches it, and one it knows nothing of was never met`() {
        val devices = devices(own = listOf(a, b, c), presence = mapOf(a.id to connected, b.id to met(hoursAgo = 2)))
        val (now, before, never) = devices.map { it.device }
        assertEquals("native_device_connected", now.statusText)
        assertEquals(KeyguardDevicesState.Health.OK, now.health)
        assertNull(before.statusText)
        assertEquals(at - 2.hours, before.lastSeen?.at)
        assertEquals("app_link_device_never_seen", never.statusText)
        assertEquals(KeyguardDevicesState.Health.NEUTRAL, never.health)
        // Read only.
        assertTrue(devices.all { it.device.dropdown.isEmpty() && it.device.onRemove == null })
        assertEquals("linux", now.platform)
    }

    @Test
    fun `on a removed device none is connected, whatever the last snapshot says`() {
        val devices = devices(
            own = listOf(a, b),
            presence = mapOf(a.id to met(hoursAgo = 2), b.id to connected),
            stopped = true,
        )
        // B was met 9 hours ago.
        assertEquals(listOf("A", "B"), devices.map { it.device.label })
        assertEquals(listOf(at - 2.hours, at - 9.hours), devices.map { it.device.lastSeen?.at })
        assertEquals(listOf(null, null), devices.map { it.device.statusText })
        assertEquals(setOf(KeyguardDevicesState.Health.NEUTRAL), devices.map { it.device.health }.toSet())
    }

    private fun device(
        id: Int,
        label: String,
    ) = NativePersonDevice(Id.of(byteArrayOf(id.toByte())), active = true, label = label, platform = "linux")

    private fun wait(
        device: NativePersonDevice,
        count: Int,
    ) = NativeOutboxWait(device.id, count = count, oldest = at)

    private fun person(
        id: Int,
        name: String?,
        isOwn: Boolean,
        devices: List<NativePersonDevice>,
    ) = NativePerson(
        id = Id.of(byteArrayOf(id.toByte())),
        name = name,
        isHost = isOwn,
        isOwn = isOwn,
        active = true,
        devices = devices,
        grants = emptyList(),
    )

    private fun devices(
        own: List<NativePersonDevice>,
        presence: Map<Id, NativePeerPresence> = emptyMap(),
        outbox: List<NativeOutboxWait> = emptyList(),
        guest: List<NativePersonDevice> = emptyList(),
        stopped: Boolean = false,
    ): List<NativeSyncDevice> = runBlocking {
        val inputs = NativeSyncInputs(
            token = createNativeAccountToken("a"),
            people = listOf(
                person(id = 101, name = "Sam", isOwn = false, devices = guest),
                person(id = 100, name = null, isOwn = true, devices = own + NativePersonDevice(here, active = true)),
            ),
            thisDevice = NativeThisDevice(here, stopped = stopped),
            snapshot = NativeSyncSnapshot(
                running = true,
                relay = RelayHoldState.Open(self = "me"),
                presence = presence,
                outbox = outbox,
            ),
        )
        val screen = NativeFakeScreen()
        try {
            val devices = screen.create().nativeSyncDevices(assertNotNull(nativeSyncModel(inputs)))
            assertEquals(emptyList(), screen.errors.toList())
            devices
        } finally {
            screen.scope.cancel()
        }
    }
}
