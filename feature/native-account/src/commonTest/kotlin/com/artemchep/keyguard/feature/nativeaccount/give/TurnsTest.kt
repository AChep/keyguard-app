package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which candidates keep a room by turns past the limit. */
class TurnsTest {
    /**
     * A host's device and three guests: Ann with twenty devices it met a minute ago, Ben and Cy
     * with one each, met long ago. 22 candidates, all of guests.
     */
    private class Crowded {
        val account = TestAccount(AccountType.Shareable)
        val me = account.deviceAdd(account.host)
        val ann = account.personAdd()
        val ben = account.personAdd()
        val cy = account.personAdd()
        val anns = (0 until 20).map { account.deviceAdd(ann.id) }
        val bens = account.deviceAdd(ben.id)
        val cys = account.deviceAdd(cy.id)
        val now = NOT_MET_MILLIS * 2
        val met = anns.associate { it.id to now - MINUTE } + mapOf(bens.id to 0L, cys.id to 0L)
        val candidates = roomCandidates(
            StatementsHeld.of(
                account.holdings(account.host, me, listOf(me, ann, ben, cy) + anns + bens + cys, emptyList()),
            ),
            met::get,
            now,
        )
    }

    @Test
    fun `a host's device keeps a room for each guest though one guest has twenty devices met lately`() {
        val crowded = Crowded()
        assertEquals(crowded.anns.map { it.id } + crowded.bens.id + crowded.cys.id, crowded.candidates.devices)
        // Before turns, Ann's devices take all sixteen places.
        assertEquals(crowded.anns.map { it.id }.take(ROOMS_LIMIT), crowded.candidates.devices.take(ROOMS_LIMIT))
        val turn = roomTurn(crowded.candidates, ROOMS_LIMIT, emptyMap(), emptyMap(), crowded.now)
        assertEquals(ROOMS_LIMIT, turn.rooms.size)
        assertTrue(crowded.bens.id in turn.rooms && crowded.cys.id in turn.rooms)
        assertEquals(crowded.anns.map { it.id }.take(ROOMS_LIMIT - 2) + crowded.bens.id + crowded.cys.id, turn.rooms)
        // Nothing gives way before a room is kept for an hour.
        assertEquals(crowded.now + TURN_MILLIS, turn.lookAt)
    }

    @Test
    fun `the longest wait wins first and all six due rooms turn in one look`() {
        val crowded = Crowded()
        val anns = crowded.anns.map { it.id }
        val start = crowded.now
        val first = roomTurn(crowded.candidates, ROOMS_LIMIT, emptyMap(), emptyMap(), start)
        // Kept since the start, Ann's fifth device ten minutes before; Ann's waiting devices had
        // rooms that ended at different times, her last never had one.
        val kept = first.rooms.associateWith { start }.toMutableMap()
        kept[anns[4]] = start - 10 * MINUTE
        val waiting = anns.drop(ROOMS_LIMIT - 2)
        val lastRoom = waiting.dropLast(1).withIndex()
            .associate { (index, id) -> id to start - (index + 1) * TURN_MILLIS }
        // Half an hour on, nothing changes.
        val early = roomTurn(crowded.candidates, ROOMS_LIMIT, kept, lastRoom, start + 30 * MINUTE)
        assertEquals(first.rooms, early.rooms)
        assertEquals(start - 10 * MINUTE + TURN_MILLIS, early.lookAt)

        // With only the oldest room due, the device that never had one wins.
        val now = start + TURN_MILLIS
        val firstDue = roomTurn(crowded.candidates, ROOMS_LIMIT, kept, lastRoom, now - 10 * MINUTE)
        assertEquals((first.rooms - anns[4] + waiting.last()).toSet(), firstDue.rooms.toSet())
        assertEquals(now, firstDue.lookAt)

        // With two due, the next room goes to the device whose previous room ended first.
        val longest = waiting.dropLast(1).minBy { lastRoom.getValue(it) }
        val twoDue = kept + (anns[5] to kept.getValue(anns[4]))
        val two = roomTurn(crowded.candidates, ROOMS_LIMIT, twoDue, lastRoom, now - 10 * MINUTE)
        assertEquals(setOf(waiting.last(), longest), two.rooms.toSet() - first.rooms.toSet())

        // If we woke at the hour instead, all six turns are due. Of equally old rooms the
        // later ones in the order give way. Ben and Cy keep their only rooms.
        val turn = roomTurn(crowded.candidates, ROOMS_LIMIT, kept, lastRoom, now)
        val yielded = listOf(anns[4]) + anns.take(ROOMS_LIMIT - 2).takeLast(waiting.size - 1)
        assertEquals(crowded.candidates.devices - yielded.toSet(), turn.rooms)
        assertEquals(now + TURN_MILLIS, turn.lookAt)

        // Starting with the earlier swap gives the same answer at the hour.
        val keptNext = (kept - anns[4]) + (waiting.last() to now - 10 * MINUTE)
        val lastNext = lastRoom - waiting.last() + (anns[4] to now - 10 * MINUTE)
        val next = roomTurn(crowded.candidates, ROOMS_LIMIT, keptNext, lastNext, now)
        assertEquals(turn.rooms, next.rooms)
        assertEquals(now + TURN_MILLIS - 10 * MINUTE, next.lookAt)
    }

    @Test
    fun `every candidate of the crowded host's device has a room within an hour and waits no longer after`() {
        val crowded = Crowded()
        val run = Run(crowded.candidates, ROOMS_LIMIT, crowded.now)
        run.until(crowded.now + DAY * 2)
        // An hour from the start each candidate has had a room; after that none waits longer than an hour.
        assertEquals(crowded.candidates.devices.toSet(), run.firstRoom.keys)
        run.firstRoom.values.forEach { assertTrue(it - crowded.now <= TURN_MILLIS, "${it - crowded.now}") }
        assertTrue(run.longestWait <= TURN_MILLIS, "a candidate waited ${run.longestWait} ms")
        // A room given up is not taken back at once: each waits the hour.
        assertEquals(TURN_MILLIS, run.shortestWait)
        // Ben and Cy kept their only rooms all along.
        assertTrue(run.looks.all { crowded.bens.id in it && crowded.cys.id in it })
        assertTrue(run.looks.size > 2 * 24, "${run.looks.size} looks")
    }

    /**
     * A guest's device `me` with three more of its own, twenty devices of the host, and a
     * collection it reads with two other guests of one device each: 25 candidates of four
     * persons. Ids by age: the host's devices, `me`, the other guests', its own.
     */
    private class Guest {
        val account = TestAccount(AccountType.Shareable)
        val hosts = (0 until 20).map { account.deviceAdd(account.host) }
        val guest = account.personAdd()
        val me = account.deviceAdd(guest.id)
        val collection = account.create()
        val others = (0 until 2).map { account.personAdd() }
        val devices: List<DeviceAdd> = others.map { account.deviceAdd(it.id) }
        val own = (0 until 3).map { account.deviceAdd(guest.id) }
        val grants = (others + guest).map { account.grant(collection, it.id, GrantLevel.View) }
        val now = NOT_MET_MILLIS * 2

        /** Met the host's eighth device last, the others an hour apart before it or never; the guests' today. */
        val met = hosts.withIndex().filter { it.index % 3 != 0 }.associate { (index, device) ->
            device.id to now - DAY - (if (index == 7) 0 else index + 1) * TURN_MILLIS
        } + devices.associate { it.id to now }
        val candidates = roomCandidates(
            StatementsHeld.of(
                account.holdings(
                    guest.id,
                    me,
                    hosts + listOf(guest, me, collection.create) + others + devices + own + grants,
                    emptyList(),
                ),
            ),
            met::get,
            now,
        )
    }

    @Test
    fun `on a guest's device the host's device met last keeps its room an only room goes to a person with none`() {
        val guest = Guest()
        val candidates = guest.candidates
        assertEquals(guest.hosts[7].id, candidates.anchor)
        assertEquals(25, candidates.devices.size)
        assertEquals(4, candidates.persons.values.toSet().size)
        for (limit in 1..ROOMS_LIMIT) {
            val run = Run(candidates, limit, guest.now)
            run.until(guest.now + DAY * 3)
            if (limit > 1) assertTrue(run.looks.size > 24, "limit $limit: ${run.looks.size} looks")
            run.looks.forEach { rooms -> assertTrue(guest.hosts[7].id in rooms, "limit $limit: $rooms") }
            run.looks.zipWithNext { before, after ->
                val persons = { rooms: List<Id> -> rooms.map { candidates.persons.getValue(it) }.toSet() }
                val lost = persons(before) - persons(after)
                val came = persons(after) - persons(before)
                // With no more persons than places nobody loses their only room; with more, only
                // to a person that had none.
                if (limit >= 4) assertEquals(emptySet(), lost, "limit $limit: a person lost their only room")
                assertTrue(lost.size <= came.size, "limit $limit: $lost lost their only room to a person with one")
            }
        }
    }

    @Test
    fun `never more rooms than the limit and the same inputs give the same answer`() {
        val guest = Guest()
        val crowded = Crowded()
        val random = Random(11)
        for (limit in 1..ROOMS_LIMIT) {
            for (candidates in listOf(guest.candidates, crowded.candidates)) {
                val now = guest.now
                repeat(20) {
                    val kept = candidates.devices.filter { random.nextInt(3) == 0 }
                        .associateWith { now - random.nextLong(3 * TURN_MILLIS) }
                    val lastRoom = candidates.devices.filter { it !in kept && random.nextBoolean() }
                        .associateWith { now - random.nextLong(3 * TURN_MILLIS) }
                    val turn = roomTurn(candidates, limit, kept, lastRoom, now)
                    turn.lookAt?.let { assertTrue(it > now) }
                    assertTrue(turn.rooms.size <= limit, "limit $limit: ${turn.rooms.size} rooms")
                    assertEquals(limit, turn.rooms.size)
                    assertTrue(candidates.devices.containsAll(turn.rooms))
                    val again = roomTurn(candidates, limit, kept.toList().shuffled(random).toMap(), lastRoom, now)
                    assertEquals(turn.rooms, again.rooms)
                    assertEquals(turn.lookAt, again.lookAt)
                }
            }
        }
    }

    @Test
    fun `candidates that fit the limit keep a room each and nothing to look at again`() {
        val guest = Guest()
        val all = guest.candidates.devices.size
        val turn = roomTurn(guest.candidates, all, mapOf(guest.own[0].id to 0L), emptyMap(), guest.now)
        assertEquals(guest.candidates.devices, turn.rooms)
        assertNull(turn.lookAt)
        // One fewer place: the rule looks again.
        assertNotNull(roomTurn(guest.candidates, all - 1, emptyMap(), emptyMap(), guest.now).lookAt)
    }

    /**
     * A host's device and twenty guests, each of one device but the first, which has [first];
     * the guests met an hour apart: more persons than the limit of 16 places.
     */
    private class Many(first: Int = 1) {
        val account = TestAccount(AccountType.Shareable)
        val me = account.deviceAdd(account.host)
        val guests = (0 until 20).map { account.personAdd() }
        val devices = guests.withIndex().flatMap { (index, guest) ->
            (0 until if (index == 0) first else 1).map { account.deviceAdd(guest.id) }
        }
        val now = NOT_MET_MILLIS * 2
        val met = devices.withIndex().associate { (index, device) -> device.id to now - index * TURN_MILLIS }
        val candidates = roomCandidates(
            StatementsHeld.of(account.holdings(account.host, me, listOf(me) + guests + devices, emptyList())),
            met::get,
            now,
        )
    }

    /**
     * At no look does a person keep two rooms while a person with none may take one now and a room
     * of the first may give way now.
     */
    private fun Run.checkNoSecondRoomWhileOneWaits() {
        val personOf = { device: Id -> candidates.persons.getValue(device) }
        onLook = { now, rooms, since, lastRoom ->
            assertTrue(rooms.size <= limit)
            val housed = rooms.map(personOf).toSet()
            val ready = candidates.devices.any { device ->
                device !in rooms && personOf(device) !in housed &&
                    (lastRoom[device]?.let { it + TURN_MILLIS <= now } ?: true)
            }
            val twice = rooms.groupBy(personOf).filterValues { it.size > 1 }.values.flatten()
            val giving = twice.any { device -> since.getValue(device) + TURN_MILLIS <= now }
            assertTrue(!ready || !giving, "At ${now - start}: a person kept two rooms while one with none waited.")
        }
    }

    @Test
    fun `with more persons than places every guest has a room within an hour and waits no longer after`() {
        for (first in listOf(1, 3)) {
            val many = Many(first)
            assertEquals(20, many.candidates.persons.values.toSet().size)
            val run = Run(many.candidates, ROOMS_LIMIT, many.now)
            run.checkNoSecondRoomWhileOneWaits()
            run.until(many.now + DAY * 2)
            assertEquals(many.candidates.devices.toSet(), run.firstRoom.keys)
            // Every person has a room within an hour; the three devices of the first share its
            // one place, so the last of them within two.
            val byPerson = run.firstRoom.entries.groupBy({ many.candidates.persons.getValue(it.key) }, { it.value })
            byPerson.values.forEach { assertTrue(it.min() - many.now <= TURN_MILLIS, "${it.min() - many.now}") }
            run.firstRoom.values.forEach { assertTrue(it - many.now <= (first - 1).coerceAtLeast(1) * TURN_MILLIS) }
            assertTrue(run.longestWait <= (first - 1).coerceAtLeast(1) * TURN_MILLIS, "waited ${run.longestWait} ms")
            assertEquals(TURN_MILLIS, run.shortestWait)
            assertTrue(run.looks.size > 2 * 24, "${run.looks.size} looks")
        }
    }

    private fun ids(count: Int): List<Id> = TestAccount().let { account -> List(count) { account.id() } }

    @Test
    fun `a room of a person with two gives way before a person's only room kept longer`() {
        val all = ids(6)
        val (x1, x2, y1) = all
        val (y2, x, y) = all.drop(3)
        val candidates = RoomCandidates(listOf(x1, x2, y1, y2), mapOf(x1 to x, x2 to x, y1 to y, y2 to y), null)
        val start = NOT_MET_MILLIS
        val kept = mapOf(x1 to start, x2 to start, y1 to start - TURN_MILLIS)
        val turn = roomTurn(candidates, 3, kept, emptyMap(), start + TURN_MILLIS)
        assertEquals(listOf(x1, y1, y2), turn.rooms)
    }

    @Test
    fun `a device of a person with no room takes before one of a person with a room`() {
        val all = ids(7)
        val (x1, x2, y1) = all
        val z1 = all[3]
        val (x, y, z) = all.drop(4)
        val persons = mapOf(x1 to x, x2 to x, y1 to y, z1 to z)
        val candidates = RoomCandidates(listOf(x1, x2, y1, z1), persons, null)
        val start = NOT_MET_MILLIS
        // With only X1 due, both X2 and Z1 can take it. Z has no room yet.
        val kept = mapOf(x1 to start, y1 to start + MINUTE)
        val turn = roomTurn(candidates, 2, kept, emptyMap(), start + TURN_MILLIS)
        assertEquals(listOf(y1, z1), turn.rooms)
        // With both due, Z takes Y's place first on a tie. X2 can then take X1's.
        val both = roomTurn(candidates, 2, kept.mapValues { start }, emptyMap(), start + TURN_MILLIS)
        assertEquals(listOf(x2, z1), both.rooms)
    }

    /**
     * A guest's device `me` with no other device of its own; the host's two devices, H1 met a day
     * ago and H2 never; and a collection `me` reads with two other guests, P and Q, of one device
     * each, met today. Three persons, four candidates.
     */
    private class Hosts {
        val account = TestAccount(AccountType.Shareable)
        val h1 = account.deviceAdd(account.host)
        val h2 = account.deviceAdd(account.host)
        val guest = account.personAdd()
        val me = account.deviceAdd(guest.id)
        val collection = account.create()
        val others = (0 until 2).map { account.personAdd() }
        val devices: List<DeviceAdd> = others.map { account.deviceAdd(it.id) }
        val grants = (others + guest).map { account.grant(collection, it.id, GrantLevel.View) }
        val now = NOT_MET_MILLIS * 2

        /** When `me` met each device; a test adds to it. */
        val met = HashMap(mapOf(h1.id to now - DAY) + devices.associate { it.id to now })

        fun candidates(at: Long = now): RoomCandidates = roomCandidates(
            StatementsHeld.of(
                account.holdings(
                    guest.id,
                    me,
                    listOf(h1, h2, guest, me, collection.create) + others + devices + grants,
                    emptyList(),
                ),
            ),
            met::get,
            at,
        )
    }

    @Test
    fun `the anchor's room with no session for an hour goes to another device of the host that is there`() {
        for (limit in 1..3) {
            val hosts = Hosts()
            val (h1, h2) = hosts.h1.id to hosts.h2.id
            val candidates = hosts.candidates()
            assertEquals(h1, candidates.anchor)
            assertEquals(listOf(h1) + hosts.devices.map { it.id } + h2, candidates.devices)
            // H1 is never there; H2 is, and once it has the room a session is open in it.
            val run = Run(candidates, limit, hosts.now, absent = setOf(h1), every = TEN_MINUTES)
            run.onLook = { now, rooms, _, _ ->
                // A session with H2: `me` met it, and it is the anchor from now on.
                if (h2 in rooms) {
                    hosts.met[h2] = now
                    run.candidates = hosts.candidates(now)
                }
            }
            run.until(hosts.now + DAY * 3)
            // The bound: H2 has the room once the anchor's was kept an hour with no session open.
            val came = assertNotNull(run.firstRoom[h2], "limit $limit: H2 never had a room")
            assertTrue(came - hosts.now <= TURN_MILLIS, "limit $limit: H2 waited ${came - hosts.now} ms")
            assertEquals(h2, run.candidates.anchor)
            // And keeps it at every look after, its session open; the host keeps a place throughout.
            run.times.drop(run.times.indexOfFirst { h2 in it.second }).forEach { (now, rooms) ->
                assertTrue(h2 in rooms, "limit $limit: H2 lost its room at ${now - hosts.now}")
            }
            run.looks.forEach { rooms ->
                assertTrue(rooms.any { it == h1 || it == h2 }, "limit $limit: the host had no place in $rooms")
            }
            // The host's place went to no other person: at limit 1 it is the only room.
            if (limit == 1) assertTrue(run.looks.all { it.single() in setOf(h1, h2) })
        }
    }

    @Test
    fun `the anchor's room with a session open never gives way though another device of the host waits`() {
        for (limit in 1..3) {
            val hosts = Hosts()
            val h1 = hosts.h1.id
            val candidates = hosts.candidates()
            // H1 and H2 are there; P and Q never.
            val absent = hosts.devices.map { it.id }.toSet()
            val run = Run(candidates, limit, hosts.now, absent = absent, every = TEN_MINUTES)
            run.until(hosts.now + DAY * 3)
            assertTrue(run.looks.size > 3 * 24 * 6, "limit $limit: ${run.looks.size} looks")
            run.looks.forEach { rooms -> assertTrue(h1 in rooms, "limit $limit: $rooms") }
            assertNull(run.firstRoom[hosts.h2.id])
        }
    }

    @Test
    fun `the anchor's room given way to another device of the host is not taken back within the hour`() {
        val hosts = Hosts()
        val (h1, h2) = hosts.h1.id to hosts.h2.id
        val candidates = hosts.candidates()
        val start = hosts.now
        val (p, q) = hosts.devices.map { it.id }
        val kept = mapOf(h1 to start, p to start, q to start)
        // A session in H1's room ended half an hour after the start: the hour counts from then.
        val early = roomTurn(candidates, 3, kept, emptyMap(), start + TURN_MILLIS, mapOf(h1 to start + 30 * MINUTE))
        assertEquals(listOf(h1, p, q), early.rooms)
        assertEquals(start + 90 * MINUTE, early.lookAt)
        val turn = roomTurn(candidates, 3, kept, emptyMap(), start + 90 * MINUTE, mapOf(h1 to start + 30 * MINUTE))
        assertEquals(listOf(p, q, h2), turn.rooms)
        // H1 may take its place back an hour on.
        val now = start + 90 * MINUTE
        assertEquals(now + TURN_MILLIS, turn.lookAt)
        val keptNext = mapOf(p to start, q to start, h2 to now)
        val within = roomTurn(candidates, 3, keptNext, mapOf(h1 to now), now + 59 * MINUTE)
        assertEquals(listOf(p, q, h2), within.rooms)
        // An hour on H1, still the anchor, holds the place again: H2 was not met meanwhile.
        val after = roomTurn(candidates, 3, keptNext, mapOf(h1 to now), now + TURN_MILLIS)
        assertEquals(listOf(h1, p, q), after.rooms)
    }

    @Test
    fun `a second swap respects the host's quiet hour and the anchor's return`() {
        val all = ids(4)
        val (h1, h2) = all
        val (p1, p2) = all.drop(2)
        val candidates = RoomCandidates(listOf(h1, h2, p1, p2), mapOf(h2 to h1, p2 to p1), h1)
        val kept = mapOf(h1 to 0L, p1 to 0L)
        val now = TURN_MILLIS
        // P's room gives way. An open or recently quiet host room stays.
        val open = roomTurn(candidates, 2, kept, emptyMap(), now)
        assertEquals(listOf(h1, p2), open.rooms)
        val recent = roomTurn(candidates, 2, kept, emptyMap(), now, mapOf(h1 to MINUTE))
        assertEquals(open.rooms, recent.rooms)
        assertEquals(now + MINUTE, recent.lookAt)
        // Both give way together once the host room is quiet for the full hour.
        val both = roomTurn(candidates, 2, kept, emptyMap(), now, mapOf(h1 to 0L))
        assertEquals(listOf(h2, p2), both.rooms)
        assertEquals(now + TURN_MILLIS, both.lookAt)
        val after = roomTurn(candidates, 2, both.rooms.associateWith { now }, kept.mapValues { now }, now * 2)
        assertEquals(listOf(h1, p1), after.rooms)
        assertEquals(now * 3, after.lookAt)
    }

    @Test
    fun `adding another host room does not itself displace the host covering for the anchor`() {
        val all = ids(6)
        val (anchor, earlier, current) = all
        val (p1, p2) = all.drop(4)
        val persons = all.take(4).associateWith { anchor } + (p2 to p1)
        val candidates = RoomCandidates(all, persons, anchor)
        val kept = mapOf(current to 0L, p1 to 0L, p2 to 0L)
        // The anchor just gave way. The earlier host device takes P's extra room.
        // The current host still has a session and no further turn is due.
        val turn = roomTurn(candidates, 3, kept, mapOf(anchor to TURN_MILLIS), TURN_MILLIS)
        assertEquals(listOf(earlier, current, p1), turn.rooms)
        assertEquals(2 * TURN_MILLIS, turn.lookAt)
    }

    @Test
    fun `a place that falls free goes to the candidate that waited longest not to one whose room just ended`() {
        val all = ids(6)
        val (a, b, c) = all
        val (d, e, x) = all.drop(3)
        val start = NOT_MET_MILLIS
        val persons = listOf(a, b, c, d, e).associateWith { x }
        val five = RoomCandidates(listOf(a, b, c, d, e), persons, null)
        val first = roomTurn(five, 2, emptyMap(), emptyMap(), start)
        assertEquals(listOf(a, b), first.rooms)
        // An hour on, C and D take the rooms of B and A together.
        val hour = start + TURN_MILLIS
        val one = roomTurn(five, 2, mapOf(a to start, b to start), emptyMap(), hour)
        assertEquals(listOf(c, d), one.rooms)
        assertEquals(hour + TURN_MILLIS, one.lookAt)
        // C is removed a minute later: its place goes to E, which never had a room, not to A.
        val four = RoomCandidates(listOf(a, b, d, e), persons, null)
        val free = roomTurn(four, 2, mapOf(d to hour), mapOf(a to hour, b to hour), hour + MINUTE)
        assertEquals(listOf(d, e), free.rooms)
        // Where nobody else waits, one whose room just ended takes the free place.
        val three = RoomCandidates(listOf(a, b, d), persons, null)
        val alone = roomTurn(three, 2, mapOf(d to hour), mapOf(a to hour, b to hour + 1), hour + MINUTE)
        assertEquals(listOf(a, d), alone.rooms)
    }

    @Test
    fun `a room dropped as the limit fell waits its hour before the next look`() {
        val all = ids(5)
        val (a, b, c) = all
        val (d, x) = all.drop(3)
        val start = NOT_MET_MILLIS
        val candidates = RoomCandidates(listOf(a, b, d, c), listOf(a, b, c, d).associateWith { x }, null)
        val now = start + TURN_MILLIS
        // A, B and C kept an hour; the limit falls to two.
        val turn = roomTurn(candidates, 2, mapOf(a to start, b to start, c to start), emptyMap(), now)
        assertEquals(listOf(a, d), turn.rooms)
        // C's room ended now: it may take one in an hour, and so may B; D's may give way then too.
        assertEquals(now + TURN_MILLIS, turn.lookAt)
    }

    @Test
    fun `times near the end of a Long do not wrap`() {
        val all = ids(3)
        val (x1, x2, x) = all
        val candidates = RoomCandidates(listOf(x1, x2), mapOf(x1 to x, x2 to x), null)
        val end = Long.MAX_VALUE
        // A room taken at the last moment never gives way: its hour never comes.
        val last = roomTurn(candidates, 1, mapOf(x1 to end), emptyMap(), end)
        assertEquals(listOf(x1), last.rooms)
        assertNull(last.lookAt)
        // A candidate whose room ended near the end never takes one again.
        val near = roomTurn(candidates, 1, mapOf(x1 to 0L), mapOf(x2 to end - 10), end - 5)
        assertEquals(listOf(x1), near.rooms)
        assertNull(near.lookAt)
    }

    @Test
    fun `a filtered roster keeps the same shared hours and never schedules a filtered peer`() {
        val account = TestAccount(AccountType.Private)
        val devices = List(7) { account.deviceAdd(account.host) }
        val peers = devices.associate { me ->
            val held = StatementsHeld.of(account.holdings(account.host, me, devices, emptyList()))
            val candidates = roomCandidates(held, { null }, 0L)
            me.id to candidates.filter { it != devices.last().id }
        }
        val active = devices.dropLast(1).map { it.id }
        val meetings = active.associateWith { mutableSetOf<Id>() }
        repeat(devices.size) { hour ->
            val now = hour * TURN_MILLIS
            val rooms = active.associateWith { me ->
                val turn = roomTurn(peers.getValue(me), 1, emptyMap(), emptyMap(), now)
                assertEquals(now + TURN_MILLIS, turn.lookAt)
                turn.rooms.single().also { assertTrue(it in active && it != me) }
            }
            rooms.forEach { (me, peer) ->
                if (rooms[peer] == me) meetings.getValue(me) += peer
            }
        }
        active.forEach { me -> assertEquals(active.toSet() - me, meetings.getValue(me)) }
    }

    @Test
    fun `two private devices with one place meet despite starting ninety minutes apart`() {
        val account = TestAccount(AccountType.Private)
        val devices = List(4) { account.deviceAdd(account.host) }
        assertOverlap(devices.take(2), 1) { me ->
            StatementsHeld.of(account.holdings(account.host, me, devices, emptyList()))
        }
    }

    @Test
    fun `two host devices among forty seven guests meet at the normal room limit`() {
        val account = TestAccount(AccountType.Shareable)
        val devices = List(2) { account.deviceAdd(account.host) }
        val guests = List(47) { account.personAdd() }
        val statements = devices + guests + guests.map { account.deviceAdd(it.id) }
        assertOverlap(devices, ROOMS_LIMIT) { me ->
            StatementsHeld.of(account.holdings(account.host, me, statements, emptyList()))
        }
    }

    @Test
    fun `two crowded hosts that restart every morning meet during their overlapping hours`() {
        val account = TestAccount(AccountType.Shareable)
        val hosts = List(2) { account.deviceAdd(account.host) }
        val guests = List(46) { account.personAdd() }
        val statements = hosts + guests + guests.map { account.deviceAdd(it.id) }
        val (a, b) = hosts.map { it.id }
        val (left, right) = hosts.map { me ->
            val held = StatementsHeld.of(account.holdings(account.host, me, statements, emptyList()))
            roomCandidates(held, { null }, 0L)
        }
        // With a 48-hour cycle the only coordinated slot for ranks 0 and 1 was 01:00 UTC.
        // The links run 08:00–16:00 and 09:00–16:00, losing local history each night.
        val met = (0 until 30).any { day ->
            val start = day * DAY + 8 * TURN_MILLIS
            val end = start + 8 * TURN_MILLIS
            val first = Run(left, ROOMS_LIMIT, start).also { it.until(end) }
            val second = Run(right, ROOMS_LIMIT, start + TURN_MILLIS).also { it.until(end) }
            second.times.any { (at, rooms) ->
                at < end && a in rooms && b in first.times.last { it.first <= at }.second
            }
        }
        assertTrue(met, "No shared room despite seven overlapping hours every day")
    }

    private fun assertOverlap(
        devices: List<DeviceAdd>,
        limit: Int,
        state: (DeviceAdd) -> StatementsHeld,
    ) {
        val start = NOT_MET_MILLIS * 2
        val end = start + DAY * 3
        fun spans(
            me: DeviceAdd,
            peer: Id,
            offset: Long,
        ): List<LongRange> {
            val candidates = roomCandidates(state(me), { null }, start)
            val run = Run(candidates, limit, start + offset)
            run.until(end)
            return run.times.zipWithNext { (at, rooms), (next, _) ->
                (at until next).takeIf { peer in rooms }
            }.filterNotNull()
        }
        val (a, b) = devices
        val left = spans(a, b.id, 0L)
        val right = spans(b, a.id, 90 * MINUTE)
        val overlap = left.sumOf { x ->
            right.sumOf { y -> maxOf(0L, minOf(x.last, y.last) - maxOf(x.first, y.first) + 1) }
        }
        assertTrue(overlap >= TURN_MILLIS, "Only $overlap ms in a shared room")
    }

    /**
     * A device that follows the rule from [start] as a link does: it keeps since when each room
     * runs and when each waiting candidate last had one, and looks again at the time named.
     * With [every], it also looks at least that often, as a link reads its plan
     * again on other news. A device of [absent] is never there: no session is ever open in its
     * room. In every other room one is open.
     */
    private class Run(
        var candidates: RoomCandidates,
        val limit: Int,
        val start: Long,
        val absent: Set<Id> = emptySet(),
        val every: Long? = null,
    ) {
        private val since = HashMap<Id, Long>()
        private val lastRoom = HashMap<Id, Long>()

        /** The time and the rooms of each look. */
        val times = mutableListOf<Pair<Long, List<Id>>>()

        /** Since when each candidate waits: the start, or when its last room ended. */
        private val waiting = candidates.devices.associateWith { start }.toMutableMap()

        /** The rooms after each look. */
        val looks = mutableListOf<List<Id>>()

        /** When each candidate first had a room. */
        val firstRoom = HashMap<Id, Long>()

        /** The longest a candidate waited for a room after its first. */
        var longestWait = 0L

        /** The shortest a candidate waited for a room after its first. */
        var shortestWait = Long.MAX_VALUE

        /** Each look's time, rooms, and since when each runs and when each that waits last had one. */
        var onLook: (now: Long, rooms: List<Id>, since: Map<Id, Long>, lastRoom: Map<Id, Long>) -> Unit =
            { _, _, _, _ -> }

        fun until(end: Long) {
            var now = start
            var rooms = emptyList<Id>()
            while (now <= end) {
                // A room of a device that is never there has no session open since it started.
                val quiet = since.filterKeys { it in absent }
                val turn = roomTurn(candidates, limit, since.toMap(), lastRoom.toMap(), now, quiet)
                assertTrue(turn.rooms.size <= limit)
                (rooms - turn.rooms.toSet()).forEach { gone ->
                    since -= gone
                    lastRoom[gone] = now
                    waiting[gone] = now
                }
                (turn.rooms - rooms.toSet()).forEach { came ->
                    since[came] = now
                    lastRoom -= came
                    val waited = now - waiting.getValue(came)
                    if (came in firstRoom) {
                        longestWait = maxOf(longestWait, waited)
                        shortestWait = minOf(shortestWait, waited)
                    }
                    firstRoom.getOrPut(came) { now }
                    waiting -= came
                }
                rooms = turn.rooms
                looks += rooms
                times += now to rooms
                onLook(now, rooms, since.toMap(), lastRoom.toMap())
                check(looks.size < MAX_LOOKS) { "looks without end" }
                val named = turn.lookAt
                if (named != null) assertTrue(named > now, "A due turn was left for another look")
                now = listOfNotNull(named, every?.let { now + it }).minOrNull() ?: break
            }
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val TEN_MINUTES = 10 * MINUTE
        const val DAY = 24 * 60 * MINUTE
        const val MAX_LOOKS = 100_000
    }
}
