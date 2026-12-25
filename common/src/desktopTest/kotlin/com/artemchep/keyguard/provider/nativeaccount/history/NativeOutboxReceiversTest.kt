package com.artemchep.keyguard.provider.nativeaccount.history

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Whom the store writes a row of each new statement or entry for, with relay storage on
 * (`NativeAccountStore.toLeave`, `nativeOutbox`), pinned against a frozen
 * copy of the rule ([FrozenReceivers]) over a generated history of a shareable account with
 * people and devices removed (`NativeHistoryGenerator`, about 512 KiB): the active devices the
 * mailbox leaves items for, and of the devices that are not active those it may hand the
 * statement to, but the device it came from and the device a `deviceAdd` adds.
 *
 * Each case takes one statement on the host's first device, by the app's command or as an
 * arrival from the guest's first device, and compares the rows written for it with the rule.
 */
class NativeOutboxReceiversTest {
    private val dir: File = createTempDirectory("native-outbox-receivers").toFile()
    private val fixture = NativeHistoryFixture(dir, NativeHistoryFixtures.build(dir, TARGET, MIX, log = {}))
    private val work: File = createTempDirectory("native-outbox-receivers-work").toFile()
    private val host: SyncDevice = fixture.openHost(work, relayStorage = true)
    private val guest: SyncDevice = fixture.openGuest(work)

    @AfterTest
    fun tearDown() {
        host.driver.close()
        guest.driver.close()
        work.deleteRecursively()
        dir.deleteRecursively()
    }

    @Test
    fun `each statement and entry is written for the devices the frozen rule names`() {
        val state = host.locked { AccountState.of(host.store().statementHoldings()) }
        val removed = state.devices.count { !it.value.active }
        assertTrue(removed >= MIN_REMOVED, "The history has $removed devices that are not active.")
        assertEquals(0, host.outboxRows(), "The host has rows before the cases.")
        // The guest's first device ranks first of its person: it is a receiver, and the sender.
        host.locked { NativePeers(it, host.accountId).recordMet(guest.device, host.now) }

        // The host's `settings`, from the guest's device: the active devices alone, not the sender.
        val settingsBytes = host.laterBuildSettings(1uL)
        val settings = host.takeFrom(guest, settingsBytes)
        val toSettings = host.assertWrittenAsFrozen(settings, from = guest.device)
        assertTrue(guest.device in host.activeReceivers() && guest.device !in toSettings)
        assertEquals((host.activeReceivers() - guest.device).toSet(), toSettings)
        // A collection made and granted by the host's commands: the active devices alone.
        val collection = host.hostCreate("Written for the active")
        assertEquals(host.activeReceivers().toSet(), host.assertWrittenAsFrozen(collection, from = null))
        val grant = host.hostGrant(collection, guest.person, GrantLevel.View)
        assertEquals(host.activeReceivers().toSet(), host.assertWrittenAsFrozen(grant, from = null))

        // A device of the guest removed by the guest, from the guest's device: it gets it too.
        val gone = Id.parseHex(fixture.manifest.getProperty("guestDevice.0.id"))
        val removal = signedOne(guest) { runBlocking { guest.removeDevice(gone) } }
        host.takeFrom(guest, PublicBytes(checkNotNull(guest.locked { guest.store().statementBytes(removal) })))
        assertTrue(gone in host.assertWrittenAsFrozen(removal, from = guest.device))

        // A device of the guest cut by the host.
        val cutDevice = Id.parseHex(fixture.manifest.getProperty("guestDevice.1.id"))
        val cut = host.hostRemove(RemovalTarget.DeviceCut(cutDevice))
        assertTrue(cutDevice in host.assertWrittenAsFrozen(cut, from = null))

        // A person removed by the host: each of their devices whose deviceAdd stays held gets it.
        val person = state.people.filter { it.value && it.key != host.person && it.key != guest.person }.keys.min()
        val personRemove = host.hostRemove(RemovalTarget.PersonRemove(person))
        val toPersonRemove = host.assertWrittenAsFrozen(personRemove, from = null)
        assertTrue(toPersonRemove.any { it !in host.activeReceivers() }, "$toPersonRemove")

        // A new device of the guest's, from the guest's device, met already so that it ranks
        // among its person's receivers: never written for itself, nor for the sender.
        val added = pairDevice(guest, "G9")
        try {
            host.locked { NativePeers(it, host.accountId).recordMet(added.device, host.now) }
            host.takeFrom(guest, PublicBytes(checkNotNull(guest.locked { guest.store().statementBytes(added.device) })))
            assertTrue(added.device in host.activeReceivers(), "The new device is a receiver of its person.")
            val toAdded = host.assertWrittenAsFrozen(added.device, from = guest.device)
            assertTrue(added.device !in toAdded && guest.device !in toAdded)
        } finally {
            added.driver.close()
        }

        // An entry: the active devices alone.
        val answer = host.save(NativeChange.NewItem(noteRow("Written for the active"), collection.toString()))
        val saved = assertIs<NativeSaveAnswer.Saved>(answer, "$answer")
        saved.entries.forEach { entry ->
            assertEquals(host.activeReceivers().toSet(), host.rowsOf(entry))
        }
    }

    // ------------------------------------------------------------------------ support

    /** [this] device takes the statement [bytes] as an arrival from [from]; its id. */
    private fun SyncDevice.takeFrom(
        from: SyncDevice,
        bytes: PublicBytes,
    ): Id {
        val before = locked { store().statements().statements.keys }
        takeByHand(this, from, Bundle(statements = listOf(bytes)))
        return (locked { store().statements().statements.keys } - before).single()
    }

    /** The one statement [sign] made [device] take. */
    private fun signedOne(
        device: SyncDevice,
        sign: () -> NativeHostAnswer,
    ): Id {
        val before = device.locked { device.store().statements().statements.keys }
        assertIs<NativeHostAnswer.Signed>(sign())
        return (device.locked { device.store().statements().statements.keys } - before).single()
    }

    private fun SyncDevice.outboxRows(): Int =
        rows("SELECT count(*) FROM nativeOutbox WHERE accountId = ?", 1).single().toInt()

    /** The devices a row of [id] is written for. */
    private fun SyncDevice.rowsOf(id: Id): Set<Id> {
        val hex = id.toByteArray().toHexString()
        return rows("SELECT hex(receiver) FROM nativeOutbox WHERE accountId = ? AND objectId = x'$hex'", 1)
            .mapTo(HashSet()) { Id.parseHex(it.lowercase()) }
    }

    /** The active devices the mailbox leaves items for now, by the frozen rule. */
    private fun SyncDevice.activeReceivers(): List<Id> = locked { database ->
        val met = database.nativePeerQueries.getByAccountId(accountId).executeAsList()
            .associate { Id.of(it.deviceId) to it.lastMet }
        FrozenReceivers.active(store().statements(), store().statementHoldings(), met::get, now.toEpochMilliseconds())
    }

    /**
     * The rows written for the statement [id] are for the devices [FrozenReceivers] names, by the
     * statements held now: the active receivers and those not active it may
     * hand it to, but [from] and the device a `deviceAdd` adds. The devices, returned.
     */
    private fun SyncDevice.assertWrittenAsFrozen(
        id: Id,
        from: Id?,
    ): Set<Id> {
        val active = activeReceivers()
        val notActive = locked {
            val store = store()
            val held = store.statements()
            val statement = checkNotNull(held.statements[id] ?: held.keptBeside[id]) { "$id is not held." }
            FrozenReceivers.notActiveOf(held, store.statementHoldings(), statement)
        }
        val expected = (active + notActive).filter { it != from && it != id }.toSet()
        val written = rowsOf(id)
        assertEquals(expected, written, "The rows of $id.")
        return written
    }

    private companion object {
        const val TARGET = 512L * 1_024
        const val MIN_REMOVED = 8

        /** A small account with removals of every kind (as `NativeHistoryGeneratorTest` has it). */
        val MIX = NativeHistoryMix(
            people = 10,
            devicesPerPerson = 5,
            collections = 10,
            grantsPerPerson = 2..6,
            guestDevices = 3,
            guestGrants = 4,
            keptPeople = 4,
            removalLimit = 14_000,
        )
    }
}

/**
 * Independent reference for the store's outbox recipients. The app tests cannot import
 * `FrozenHanding` from the protocol tests. Keep the rules in sync, including the restriction to
 * removals for inactive devices.
 */
internal object FrozenReceivers {
    private const val LATER_DEVICE_MET_MILLIS: Long = 3L * 24 * 60 * 60 * 1000
    private const val DEVICES_PER_PERSON: Int = 2

    /**
     * Of each person's active devices, the two met most recently (a tie to the lower id), the
     * second only where met within 3 days of [now]; never the giver.
     */
    fun active(
        statements: StatementsHeld,
        holdings: Holdings,
        lastMet: (Id) -> Long?,
        now: Long,
    ): List<Id> {
        val state = AccountState.of(holdings)
        val recent = compareByDescending<Id> { lastMet(it) ?: Long.MIN_VALUE }.thenBy { it }
        return state.devices
            .filter { (device, standing) -> standing.active && device != statements.device }
            .entries
            .groupBy({ it.value.person }, { it.key })
            .entries
            .sortedBy { it.key }
            .flatMap { (_, devices) ->
                val ranked = devices.sortedWith(recent).take(DEVICES_PER_PERSON)
                ranked.take(1) + ranked.drop(1).filter { device ->
                    lastMet(device)?.let { now - it <= LATER_DEVICE_MET_MILLIS } == true
                }
            }
    }

    /**
     * Of the devices that are not active whose `deviceAdd` the giver holds, counting or kept
     * beside, those it may hand [statement]: its removal, the `personRemove` of its person (by
     * that `deviceAdd`). By id.
     */
    fun notActiveOf(
        statements: StatementsHeld,
        holdings: Holdings,
        statement: Statement,
    ): List<Id> {
        val state = AccountState.of(holdings)
        return (statements.statements.values + statements.keptBeside.values)
            .filterIsInstance<DeviceAdd>()
            .filter { it.id != statements.device && !state.isActive(it.id) }
            .filter { device ->
                when (statement) {
                    is DeviceRemove -> statement.device == device.id
                    is DeviceCut -> statement.device == device.id
                    is PersonRemove -> statement.person == device.by
                    else -> false
                }
            }
            .map { it.id }
            .distinct()
            .sorted()
    }
}
