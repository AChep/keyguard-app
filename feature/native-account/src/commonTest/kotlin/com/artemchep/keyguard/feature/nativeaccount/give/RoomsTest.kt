package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which rooms a device keeps. */
class RoomsTest {
    @Test
    fun `in a private account the rooms are the person's own active devices one not met for long last`() {
        val account = TestAccount(AccountType.Private)
        val adds = (0 until 4).map { account.deviceAdd(account.host) }
        val removed = account.deviceRemove(adds[3], lost = true)
        val held = account.holdings(account.host, adds[0], adds + removed, emptyList())
        val now = NOT_MET_MILLIS * 2
        val met = mapOf(adds[1].id to 0L, adds[2].id to now)
        assertEquals(listOf(adds[2].id, adds[1].id), rooms(StatementsHeld.of(held), met::get, now))
    }

    /**
     * A host with three devices and four guests with one to three devices each, in two
     * collections; ids drawn round, so that every person's devices are spread over the rings.
     */
    private class World {
        val account = TestAccount(AccountType.Shareable)
        val first = account.create()
        val second = account.create()
        val guests = (0 until 4).map { account.personAdd() }
        val grants = listOf(
            account.grant(first, guests[0].id, GrantLevel.View),
            account.grant(first, guests[1].id, GrantLevel.Edit),
            account.grant(first, guests[2].id, GrantLevel.View),
            account.grant(second, guests[1].id, GrantLevel.View),
            account.grant(second, guests[2].id, GrantLevel.Edit),
            account.grant(second, guests[3].id, GrantLevel.View),
        )
        private val counts = mapOf(account.host to 3) + guests.zip(listOf(1, 2, 3, 2)) { g, n -> g.id to n }
        val devices: List<DeviceAdd> = (0 until 3).flatMap { round ->
            counts.filterValues { it > round }.keys.map { account.deviceAdd(it) }
        }
        val statements = listOf(first.create, second.create) + guests + grants + devices

        fun roomsOf(
            device: DeviceAdd,
            lastMet: (Id) -> Long? = { null },
            now: Long = 0L,
            extra: List<Statement> = emptyList(),
        ): List<Id> = rooms(
            StatementsHeld.of(account.holdings(device.by, device, statements + extra, emptyList())),
            lastMet,
            now,
        )
    }

    @Test
    fun `two devices that hold the same statements choose each other for every pair`() {
        val world = World()
        val rooms = world.devices.associate { it.id to world.roomsOf(it).toSet() }
        rooms.values.forEach { assertTrue(it.size < ROOMS_LIMIT) }
        for (a in world.devices) {
            for (b in world.devices) {
                if (a == b) continue
                assertEquals(b.id in rooms.getValue(a.id), a.id in rooms.getValue(b.id), "${a.id} and ${b.id}")
            }
        }
        // A guest of one collection keeps every device of the host, and none of a guest it shares nothing with.
        val onlyFirst = world.devices.single { it.by == world.guests[0].id }
        val hostDevices = world.devices.filter { it.by == world.account.host }.map { it.id }
        assertTrue(rooms.getValue(onlyFirst.id).containsAll(hostDevices))
        assertTrue(world.devices.filter { it.by == world.guests[3].id }.none { it.id in rooms.getValue(onlyFirst.id) })
        // A host's device keeps every device of every guest.
        val guestDevices = world.devices.filter { it.by != world.account.host }.map { it.id }
        hostDevices.forEach { assertTrue(rooms.getValue(it).containsAll(guestDevices)) }
    }

    @Test
    fun `the order is own devices the other side by when met then each ring's nearest a device not met last`() {
        val world = World()
        val me = world.devices.filter { it.by == world.guests[2].id }[1]
        val own = world.devices.filter { it.by == me.by && it != me }.map { it.id }.sorted()
        val hosts = world.devices.filter { it.by == world.account.host }.map { it.id }
        val met = mapOf(hosts[0] to 10L, hosts[1] to 30L, hosts[2] to 20L)
        val rooms = world.roomsOf(me, { met[it] ?: 0L }, now = 30L)
        assertEquals(own + listOf(hosts[1], hosts[2], hosts[0]), rooms.take(own.size + hosts.size))
        // Then, for each collection by id, the ring of its readers' active devices around this one.
        val expected = listOf(world.first, world.second).sortedBy { it.id }.flatMap { collection ->
            val readers = world.grants.filter { it.collection == collection.id }.map { it.person } + world.account.host
            val ring = world.devices.filter { it.by in readers }.map { it.id }.sorted()
            val at = ring.indexOf(me.id)
            listOf(1, -1, 2, -2).map { ring[(at + it + ring.size) % ring.size] }
        }
        assertEquals((own + hosts.sortedByDescending { met[it] } + expected).distinct(), rooms)

        // A host's device not met for 30 days goes last.
        val later = world.roomsOf(me, { if (it == hosts[1]) 0L else NOT_MET_MILLIS }, now = NOT_MET_MILLIS + 1)
        assertEquals(hosts[1], later.last())
        assertEquals(rooms.toSet(), later.toSet())
    }

    @Test
    fun `at most 16 rooms the least recently met dropped`() {
        val world = World()
        val more = (0 until 12).map { world.account.deviceAdd(world.guests[3].id) }
        val hostDevice = world.devices.first { it.by == world.account.host }
        val others = (world.devices + more).filter { it != hostDevice }.map { it.id }
        val met = others.withIndex().associate { (index, id) -> id to index.toLong() }
        val rooms = world.roomsOf(hostDevice, met::get, now = others.size.toLong(), extra = more)
        assertEquals(ROOMS_LIMIT, rooms.size)
        val own = world.devices.filter { it.by == world.account.host && it != hostDevice }.map { it.id }
        val guests = others.filter { it !in own }.sortedByDescending { met.getValue(it) }
        assertEquals((own.sorted() + guests).take(ROOMS_LIMIT), rooms)
    }

    @Test
    fun `a removed or cut device keeps no room and is in none`() {
        val world = World()
        val gone = world.devices.first { it.by == world.guests[1].id }
        val removal = world.account.deviceRemove(gone, lost = true)
        world.devices.filter { it != gone }.forEach { device ->
            assertTrue(gone.id !in world.roomsOf(device, extra = listOf(removal)))
        }
        assertTrue(world.roomsOf(gone, extra = listOf(removal)).isEmpty())
    }

    /**
     * A host's device and six guests' that share one collection and nothing else: a ring of
     * seven by id, `h` lowest, then `d1` to `d6`.
     */
    private class Ring {
        val account = TestAccount(AccountType.Shareable)
        val h = account.deviceAdd(account.host)
        val collection = account.create()
        val guests = (0 until 6).map { account.personAdd() }
        val devices = guests.map { account.deviceAdd(it.id) }
        val grants = guests.map { account.grant(collection, it.id, GrantLevel.Edit) }
        val statements = listOf(h, collection.create) + guests + grants + devices

        fun roomsOf(
            device: DeviceAdd,
            extra: List<Statement> = emptyList(),
        ): List<Id> = rooms(
            StatementsHeld.of(account.holdings(device.by, device, statements + extra, emptyList())),
            { null },
            0L,
        )
    }

    @Test
    fun `in a ring of seven each guest's device keeps the host's and its two neighbours on each side`() {
        val ring = Ring()
        val (d1, d2, d3) = ring.devices
        val (d4, d5, d6) = ring.devices.drop(3)
        val h = ring.h
        val expected = mapOf(
            h to listOf(d1, d2, d3, d4, d5, d6),
            d1 to listOf(h, d2, d3, d6),
            d2 to listOf(h, d3, d1, d4),
            d3 to listOf(h, d4, d2, d5, d1),
            d4 to listOf(h, d5, d3, d6, d2),
            d5 to listOf(h, d6, d4, d3),
            d6 to listOf(h, d5, d1, d4),
        )
        expected.forEach { (device, peers) ->
            assertEquals(peers.map { it.id }, ring.roomsOf(device), "the rooms of ${device.id}")
        }
    }

    @Test
    fun `a device the host cut keeps no room and the ring closes over it`() {
        val ring = Ring()
        val (d1, d2, d3) = ring.devices
        val (d4, d5, d6) = ring.devices.drop(3)
        val h = ring.h
        val cut = DeviceCut(ring.account.base(ring.account.id()), d3.id, emptyMap())
        val expected = mapOf(
            h to listOf(d1, d2, d4, d5, d6),
            d1 to listOf(h, d2, d4, d6),
            d2 to listOf(h, d4, d1, d5),
            d3 to emptyList(),
            d4 to listOf(h, d5, d2, d6, d1),
            d5 to listOf(h, d6, d4, d2),
            d6 to listOf(h, d5, d1, d4),
        )
        expected.forEach { (device, peers) ->
            assertEquals(peers.map { it.id }, ring.roomsOf(device, listOf(cut)), "the rooms of ${device.id}")
        }
    }

    /**
     * A guest's device `me` that reads nine collections, each with four other guests of one
     * device, and two devices of the host: 18 guests' devices it met today are its ring peers.
     * The host's devices it met just over 30 days ago and never; [own], a device of its own, it
     * never met.
     */
    private class Crowd(own: Boolean) {
        val account = TestAccount(AccountType.Shareable)
        val hosts = listOf(account.deviceAdd(account.host), account.deviceAdd(account.host))
        val guest = account.personAdd()
        val me = account.deviceAdd(guest.id)
        val collections = (0 until 9).map { account.create() }
        val others = collections.map { collection -> collection to (0 until 4).map { account.personAdd() } }
        val devices = others.map { (collection, people) -> collection to people.map { account.deviceAdd(it.id) } }
        val own = if (own) account.deviceAdd(guest.id) else null
        val grants = collections.map { account.grant(it, guest.id, GrantLevel.View) } +
            others.flatMap { (collection, people) -> people.map { account.grant(collection, it.id, GrantLevel.View) } }
        val now = NOT_MET_MILLIS * 2
        val met = mapOf(hosts[0].id to NOT_MET_MILLIS - 1) +
            devices.flatMap { (_, list) -> list }.associate { it.id to now }

        /** In each ring, `h1 h2 me d1 d2 d3 d4`: the two of its guests' devices after `me`, by collection. */
        val ringPeers = devices.flatMap { (_, list) -> list.take(2) }.map { it.id }

        fun rooms(): List<Id> = rooms(held(), met::get, now)

        fun held(): StatementsHeld {
            val statements = hosts + listOf(guest, me) + collections.map { it.create } +
                others.flatMap { it.second } + devices.flatMap { it.second } + listOfNotNull(own) + grants
            return StatementsHeld.of(account.holdings(guest.id, me, statements, emptyList()))
        }
    }

    @Test
    fun `at the limit a guest's device keeps the host's device it met last though not for 30 days`() {
        val crowd = Crowd(own = false)
        val rooms = crowd.rooms()
        assertEquals(listOf(crowd.hosts[0].id) + crowd.ringPeers.take(ROOMS_LIMIT - 1), rooms)
    }

    @Test
    fun `at the limit a device keeps its own device though it never met it`() {
        val crowd = Crowd(own = true)
        val own = checkNotNull(crowd.own).id
        val rooms = crowd.rooms()
        assertEquals(listOf(own, crowd.hosts[0].id) + crowd.ringPeers.take(ROOMS_LIMIT - 2), rooms)
    }

    @Test
    fun `a guest with more own devices than rooms keeps one for the host's device its own fill the rest`() {
        val account = TestAccount(AccountType.Shareable)
        val host = account.deviceAdd(account.host)
        val guest = account.personAdd()
        val me = account.deviceAdd(guest.id)
        // Seventeen own devices besides this one: no device refuses a statement for the app's limit of 16.
        val own = (0 until 17).map { account.deviceAdd(guest.id) }
        val now = NOT_MET_MILLIS * 2
        val met = own.associate { it.id to now }
        val held = account.holdings(guest.id, me, listOf(host, guest, me) + own, emptyList())
        val rooms = rooms(StatementsHeld.of(held), met::get, now)
        assertEquals(ROOMS_LIMIT, rooms.size)
        assertTrue(host.id in rooms, "the host's device keeps its place, though never met")
        assertEquals(own.map { it.id }.sorted().take(ROOMS_LIMIT - 1) + host.id, rooms)
        // With no active device of the host, the own devices take every place.
        val alone = account.holdings(guest.id, me, listOf(guest, me) + own, emptyList())
        assertEquals(own.map { it.id }.sorted().take(ROOMS_LIMIT), rooms(StatementsHeld.of(alone), met::get, now))
    }

    /**
     * What a link keeps of [statements] by turns with the limit of [ROOMS_LIMIT] and nothing kept
     * yet, where the candidates fit it: exactly [rooms], with no time to look again; where they do
     * not, [rooms] is their first [ROOMS_LIMIT].
     */
    private fun assertTurnIsRooms(
        statements: StatementsHeld,
        lastMet: (Id) -> Long?,
        now: Long,
    ) {
        val candidates = roomCandidates(statements, lastMet, now)
        val rooms = rooms(statements, lastMet, now)
        assertEquals(candidates.devices.take(ROOMS_LIMIT), rooms)
        if (candidates.devices.size > ROOMS_LIMIT) return
        listOf(emptyMap(), rooms.associateWith { now - TURN_MILLIS * 2 }).forEach { kept ->
            val turn = roomTurn(candidates, ROOMS_LIMIT, kept, emptyMap(), now)
            assertEquals(rooms, turn.rooms)
            assertEquals(null, turn.lookAt)
        }
    }

    @Test
    fun `candidates that fit the limit keep by turns exactly the rooms for every case above`() {
        val private = TestAccount(AccountType.Private)
        val adds = (0 until 4).map { private.deviceAdd(private.host) }
        val removed = private.deviceRemove(adds[3], lost = true)
        val met = mapOf(adds[1].id to 0L, adds[2].id to NOT_MET_MILLIS * 2)
        assertTurnIsRooms(
            StatementsHeld.of(private.holdings(private.host, adds[0], adds + removed, emptyList())),
            met::get,
            NOT_MET_MILLIS * 2,
        )
        val world = World()
        val hosts = world.devices.filter { it.by == world.account.host }.map { it.id }
        val removal = world.account.deviceRemove(world.devices.first { it.by == world.guests[1].id }, lost = true)
        val more = (0 until 12).map { world.account.deviceAdd(world.guests[3].id) }
        for (extra in listOf(emptyList(), listOf(removal), more)) {
            for (device in world.devices) {
                val held = StatementsHeld.of(
                    world.account.holdings(device.by, device, world.statements + extra, emptyList()),
                )
                assertTurnIsRooms(held, { null }, 0L)
                assertTurnIsRooms(held, { if (it == hosts[1]) 0L else NOT_MET_MILLIS }, NOT_MET_MILLIS + 1)
            }
        }
        val ring = Ring()
        val cut = DeviceCut(ring.account.base(ring.account.id()), ring.devices[2].id, emptyMap())
        for (extra in listOf(emptyList(), listOf(cut))) {
            (ring.devices + ring.h).forEach { device ->
                val held = StatementsHeld.of(
                    ring.account.holdings(device.by, device, ring.statements + extra, emptyList()),
                )
                assertTurnIsRooms(held, { null }, 0L)
            }
        }
        for (own in listOf(false, true)) {
            val crowd = Crowd(own)
            assertTurnIsRooms(crowd.held(), crowd.met::get, crowd.now)
        }
    }
}
