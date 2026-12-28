package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a giver may hand a device that is not active, and whom it leaves which statement for,
 * pinned case by case: `PeerView.mayHand` and the module's
 * mailbox receivers must give what [FrozenHanding] gives, and what each case says. The traces'
 * sweep (`NotActiveHandingTraceTest`) compares the same over every history the model wrote.
 *
 * The account: the host with the giver and a second device; a guest with three devices, removed
 * by a `personRemove` that keeps the `deviceAdd` of the first (`last`), the second cut by the
 * host before and kept beside a header, the third made void; another person with a device and
 * one it removed itself; a person of no device, who signed a `deviceRemove` of that one too.
 */
@Suppress("TooManyFunctions") // One test for each case of the rule.
class NotActiveHandingTest {
    private val account = TestAccount(AccountType.Shareable)
    private val guest = account.personAdd()
    private val other = account.personAdd()
    private val collection = account.create()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val giver = account.deviceAdd(account.host)
    private val hostB = account.deviceAdd(account.host)
    private val guestA = account.deviceAdd(guest.id)
    private val guestB = account.deviceAdd(guest.id)
    private val guestC = account.deviceAdd(guest.id)
    private val otherA = account.deviceAdd(other.id)
    private val otherGone = account.deviceAdd(other.id)
    private val goneRemove = account.deviceRemove(otherGone, lost = false)
    private val cutB = account.deviceCut(guestB)
    private val removeGuest = account.personRemove(guest.id, last = setOf(guestA.id))
    private val hostSettings = account.settings(1uL)

    /** A `settings` signed by someone else than the host: only a modified app makes one. */
    private val guestSettings = Settings(account.base(account.id(), by = guest.id), 1uL)

    /** A `deviceRemove` that names the id of the grant, a statement of another kind. */
    private val removesGrantId = DeviceRemove(account.base(account.id(), by = guest.id), grant.id, lost = false)

    /** A person of no device, who signs a `deviceRemove` of another's: only a modified app makes one. */
    private val stranger = account.personAdd()

    /**
     * The stranger's `deviceRemove` of the other person's removed device, which the giver holds,
     * and the other person's of the third, void, guest device: any person may sign one, and only
     * the device's own person's stops it.
     */
    private val strangerRemovesOtherGone =
        DeviceRemove(account.base(account.id(), by = stranger.id), otherGone.id, lost = false)
    private val otherRemovesGuestC = DeviceRemove(account.base(account.id(), by = other.id), guestC.id, lost = false)

    /** What the giver holds before any removal. */
    private val before: Holdings = account.holdings(
        person = account.host,
        device = giver,
        statements = listOf(guest, other, collection.create, grant, stranger) +
            listOf(giver, hostB, guestA, guestB, guestC, otherA, otherGone),
        headers = emptyList(),
    )

    /**
     * What the giver holds after the removals, as the module takes them, with the cut device's
     * `deviceAdd` kept beside a header of it, as the app keeps one.
     */
    private val after: StatementsHeld = run {
        val removals = listOf(goneRemove, cutB, removeGuest, strangerRemovesOtherGone)
        val taken = takeStatements(MemoryGiveQuestions.of(before), removals).statements
        StatementsHeld.of(
            before.copy(
                statements = taken.statements,
                keptBeside = taken.keptBeside + (guestB.id to guestB),
                foundVoid = taken.foundVoid,
            ),
        )
    }

    /** Every statement of the tests, held or not. */
    private val all: List<Statement> = listOf(
        account.genesis, guest, other, collection.create, grant, giver, hostB, guestA, guestB, guestC, otherA,
        otherGone, goneRemove, cutB, removeGuest, hostSettings, guestSettings, removesGrantId,
        stranger, strangerRemovesOtherGone, otherRemovesGuestC,
    )

    /** `PeerView` and [FrozenHanding] both say [expected] of handing [statement] to [peer]. */
    private fun assertHands(
        expected: Boolean,
        peer: Id,
        statement: Statement,
        recordedPerson: Id? = null,
        held: StatementsHeld = after,
    ) {
        val view = PeerView(held, peer, recordedPerson).mayHand(statement)
        val frozen = FrozenHanding.mayHand(held, peer, recordedPerson, statement)
        assertEquals(frozen, view, "PeerView and the frozen rule differ on ${statement.id} to $peer.")
        assertEquals(expected, view, "${statement.id} to $peer, recorded person $recordedPerson.")
    }

    @Test
    fun `the state after the removals is the one the cases read`() {
        val notActive = listOf(guestA.id, guestB.id, otherGone.id).sorted()
        assertEquals(notActive, FrozenHanding.notActiveReceivers(after))
        assertEquals(notActive, mailboxReceivers(after, { null }, now = 0L).notActive)
        assertTrue(guestC.id in after.foundVoid && guestC.id !in after.keptBeside, "The third device is void.")
        assertTrue(guestA.id in after.statements, "The first device's deviceAdd counts: it is in last.")
        assertTrue(listOf(hostB.id, otherA.id).all { FrozenHanding.isActive(after, it) })
    }

    @Test
    fun `a device that is not active is handed the removal that names it and no other device's`() {
        assertHands(true, otherGone.id, goneRemove)
        assertHands(false, otherGone.id, cutB)
        assertHands(true, guestB.id, cutB)
        assertHands(false, guestB.id, goneRemove)
        assertHands(false, guestA.id, cutB)
        assertHands(false, guestA.id, goneRemove)
    }

    /**
     * A removal signed by another person cannot stop this device. Including it could crowd the
     * effective removal out of the letter.
     */
    @Test
    fun `a device that is not active is handed only its own person's deviceRemove where the giver can tell it`() {
        assertTrue(strangerRemovesOtherGone.id in after.statements, "The giver holds the stranger's removal.")
        // Its person by the deviceAdd the giver holds: another person's removal goes nowhere.
        assertHands(true, otherGone.id, goneRemove)
        assertHands(false, otherGone.id, strangerRemovesOtherGone)
        assertHands(false, otherGone.id, strangerRemovesOtherGone, recordedPerson = stranger.id)
        val giverState = GiverState.of(after, TEST_ENDS_PRIMITIVES)
        assertEquals(listOf(otherGone.id), giverState.notActiveReceiversOf(goneRemove))
        assertEquals(emptyList(), giverState.notActiveReceiversOf(strangerRemovesOtherGone))
        assertEquals(listOf(goneRemove.id), owedNotActive(giverState, otherGone.id))
        // Its person by what the app recorded, where the giver holds no deviceAdd of it.
        assertHands(true, guestC.id, otherRemovesGuestC)
        assertHands(true, guestC.id, otherRemovesGuestC, recordedPerson = other.id)
        assertHands(false, guestC.id, otherRemovesGuestC, recordedPerson = guest.id)
    }

    @Test
    fun `a device that is not active is handed the personRemove of its person and of nobody else`() {
        // By its deviceAdd that counts (in `last`), and by one kept beside a header.
        assertHands(true, guestA.id, removeGuest)
        assertHands(true, guestB.id, removeGuest)
        // Another person's device: not.
        assertHands(false, otherGone.id, removeGuest)
        assertHands(false, otherGone.id, removeGuest, recordedPerson = guest.id)
    }

    @Test
    fun `a device whose deviceAdd is gone is told its person by the recorded person alone`() {
        val view = PeerView(after, guestC.id)
        assertEquals(null, view.person)
        assertFalse(view.isActive)
        assertHands(false, guestC.id, removeGuest)
        assertHands(true, guestC.id, removeGuest, recordedPerson = guest.id)
        assertHands(false, guestC.id, removeGuest, recordedPerson = other.id)
        // The held deviceAdd wins over what the app recorded.
        assertHands(true, guestA.id, removeGuest, recordedPerson = other.id)
        // It is left nothing by mailbox: it is not a receiver.
        assertTrue(guestC.id !in mailboxReceivers(after, { null }, now = 0L).all)
    }

    @Test
    fun `a statement of another kind held under a peer's id gives the peer no person`() {
        val view = PeerView(after, grant.id)
        assertEquals(null, view.person)
        assertFalse(view.isActive)
        assertHands(false, grant.id, removeGuest)
        assertHands(true, grant.id, removeGuest, recordedPerson = guest.id)
        assertHands(false, grant.id, hostSettings)
        assertHands(false, grant.id, guest)
        // A removal is told by the id it names, whatever the giver holds under it.
        assertHands(true, grant.id, removesGrantId)
        assertTrue(grant.id !in mailboxReceivers(after, { null }, now = 0L).all)
    }

    @Test
    fun `only active peers receive settings in format 1`() {
        listOf(guestA, guestB, otherGone).forEach { device ->
            assertHands(false, device.id, hostSettings)
            assertHands(false, device.id, guestSettings)
        }
        assertHands(false, guestC.id, hostSettings)
        // An active device is handed anything.
        assertHands(true, hostB.id, guestSettings)
        assertHands(true, otherA.id, hostSettings)
    }

    @Test
    fun `a device that is not active is handed nothing else`() {
        val handed = setOf(goneRemove.id, cutB.id, removeGuest.id)
        listOf(guestA, guestB, otherGone).forEach { device ->
            all.filter { it.id !in handed }.forEach { statement -> assertHands(false, device.id, statement) }
        }
    }

    @Test
    fun `the giver is not active to itself and is handed only its removals`() {
        val view = PeerView(after, giver.id)
        assertFalse(view.isActive)
        assertEquals(account.host, view.person)
        val ownRemoval = account.deviceRemove(giver, lost = false)
        assertHands(true, giver.id, ownRemoval)
        assertHands(false, giver.id, hostSettings)
        assertHands(false, giver.id, guestSettings)
        assertHands(false, giver.id, grant)
        assertHands(false, giver.id, removeGuest)
        assertHands(false, giver.id, cutB)
        assertTrue(giver.id !in mailboxReceivers(after, { null }, now = 0L).all)
    }

    @Test
    fun `every pair of statement and device gives what the frozen rule gives`() {
        val peers = listOf(giver, hostB, guestA, guestB, guestC, otherA, otherGone).map { it.id } +
            listOf(grant.id, account.id())
        val people = listOf(null, account.host, guest.id, other.id)
        listOf(StatementsHeld.of(before), after).forEach { held ->
            peers.forEach { peer ->
                people.forEach { recorded ->
                    val view = PeerView(held, peer, recorded)
                    all.forEach { statement ->
                        assertEquals(
                            FrozenHanding.mayHand(held, peer, recorded, statement),
                            view.mayHand(statement),
                            "${statement.id} to $peer, recorded person $recorded.",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `the devices that are not active a row of each statement is written for`() {
        val receivers = mailboxReceivers(after, { null }, now = 0L)
        val byModule = { statement: Statement ->
            receivers.notActive.filter { PeerView(after, it).mayHand(statement) }
        }
        val expected = mapOf(
            goneRemove to listOf(otherGone.id),
            cutB to listOf(guestB.id),
            removeGuest to listOf(guestA.id, guestB.id).sorted(),
            hostSettings to emptyList(),
            guestSettings to emptyList(),
            strangerRemovesOtherGone to emptyList(),
            grant to emptyList(),
            guestA to emptyList(),
            account.genesis to emptyList(),
        )
        expected.forEach { (statement, devices) ->
            assertEquals(devices, byModule(statement), "${statement.id}")
            assertEquals(devices, FrozenHanding.notActiveReceiversOf(after, statement), "${statement.id}")
        }
        all.forEach { statement ->
            assertEquals(FrozenHanding.notActiveReceiversOf(after, statement), byModule(statement), "${statement.id}")
        }
    }

    @Test
    fun `the active devices left items are the ones the frozen rule picks`() {
        val day = 24L * 60 * 60 * 1000
        val now = 30 * day
        val held = StatementsHeld.of(before)
        val lastMets = listOf<(Id) -> Long?>(
            { null },
            mapOf(hostB.id to now, guestB.id to now - day, guestC.id to now - 5 * day)::get,
            mapOf(guestA.id to now - 4 * day, guestB.id to now - 2 * day, guestC.id to now - day)::get,
        )
        lastMets.forEach { lastMet ->
            assertEquals(FrozenHanding.activeReceivers(held, lastMet, now), mailboxReceivers(held, lastMet, now).active)
        }
    }
}
