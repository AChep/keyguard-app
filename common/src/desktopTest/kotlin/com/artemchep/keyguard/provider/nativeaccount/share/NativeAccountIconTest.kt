package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.common.model.icon.testIcon
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.RecordAnswer
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.bitwarden.usecase.updateProfileField
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.keyguard.transport.RelayLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueLimits
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.TestRelayMailbox
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHandBack
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxKind
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_LEAVE_ROWS
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeLeaveRunner
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.admit
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.leaving
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.runBlocking
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal abstract class NativeAccountIconFixture {
    private val opened = mutableListOf<SyncDevice>()

    protected fun SyncDevice.track() = also { opened += it }

    @AfterTest
    fun close() {
        opened.forEach { it.driver.close() }
    }

    protected val red = testIcon(0xffff0000.toInt())
    protected val blue = testIcon(0xff0000ff.toInt())
}

internal class NativeAccountIconMailboxTest : NativeAccountIconFixture() {
    @Test
    fun `routine announcements carry only ends even with a shared icon`() {
        val driver = CountingDriver(openDriver())
        val owner = firstDevice("Host", driver, AccountType.Shareable).track()
        val guest = inviteGuest(owner, "Guest").track()
        val laptop = pairDevice(owner, "Laptop").track()
        owner.publish(red)
        settleRecorded(listOf(owner, guest, laptop))
        val mail = TestMail()
        val before = driver.statementLoads.get()
        NativeLeaveRunner(owner, mail).use { assertTrue(it.leaveDue()) }
        assertTrue(driver.statementLoads.get() - before <= 1L)
        for (peer in listOf(guest, laptop)) {
            val item = mail.opened(owner, peer).single()
            assertFalse(item.ends.isEmpty)
            assertEquals(Bundle(ends = item.ends), item)
        }
    }

    @Test
    fun `a small mailbox delivers the decision alone and a live session supplies the image`() {
        val owner = shareableHost().track()
        val guest = inviteGuest(owner, "Guest").track()
        settleRecorded(listOf(owner, guest))
        val random = Random(1)
        val image = testIcon(*IntArray(400) { random.nextInt() }, width = 20)
        owner.publish(image)
        val rows = owner.locked { NativeOutbox(it, owner.accountId).rows(guest.device) }
        val full = leaving(owner, guest, statements = { rows.statements }, entries = { rows.entries })
            .items.single().bundle
        assertEquals(1, full.statements.size)
        assertEquals(1, full.icons.size)
        val decision = full.copy(icons = emptyList())
        val limit = makeItem(owner, guest, decision).size
        val withImage = makeItem(owner, guest, full).size
        assertTrue(limit < withImage, "Expected a larger padded item with the image ($limit vs $withImage)")
        val limits = RelayLimits(mailboxQueue = RelayMailboxQueueLimits(itemBytes = limit))
        val mail = TestMail(TestRelay(limits = limits, mailbox = TestRelayMailbox()))
        NativeLeaveRunner(owner, mail).use { assertTrue(it.leaveDue()) }
        assertEquals(decision, mail.opened(owner, guest).single())
        owner.locked { db -> assertTrue(NativeOutbox(db, owner.accountId).rows(guest.device).isEmpty) }
        NativeLeaveRunner(guest, mail).use { it.fetchRound() }
        assertTrue(guest.icons().sharedMissing)
        assertEquals(owner.icons().sharedRevision, guest.icons().sharedRevision)
        settleRecorded(listOf(owner, guest))
        assertEquals(image, guest.icons().shared)
        assertFalse(guest.icons().sharedMissing)
    }

    @Test
    fun `a full outbox page waits for the next page to carry the latest image`() {
        val owner = shareableHost().track()
        val guest = inviteGuest(owner, "Guest").track()
        settleRecorded(listOf(owner, guest))
        owner.locked { db ->
            val outbox = NativeOutbox(db, owner.accountId)
            val random = Random(1)
            db.transaction {
                repeat(NATIVE_LEAVE_ROWS - 1) {
                    val id = Id.of(random.nextBytes(32))
                    outbox.add(guest.device, NativeOutboxKind.ENTRY, id, owner.now.toEpochMilliseconds() - 1)
                }
            }
        }
        assertIs<NativeHostAnswer.Signed>(owner.rename(owner.person, "Owner"))
        owner.publish(red)
        val mail = TestMail()
        NativeLeaveRunner(owner, mail).use { assertTrue(it.leaveDue()) }
        val pages = mail.opened(owner, guest)
        assertTrue(pages.first().statements.isNotEmpty())
        assertTrue(pages.first().icons.isEmpty())
        assertEquals(1, pages.last().icons.size)
    }

    @Test
    fun `mail delivers the shared image but keeps personal entries on the same person's devices`() {
        val owner = firstDevice(type = AccountType.Shareable).track()
        val guest = inviteGuest(owner, "Guest").track()
        val laptop = pairDevice(owner, "Laptop").track()
        settleRecorded(listOf(owner, guest, laptop))
        owner.saved(NativeChange.PersonalIcon(blue, null))
        owner.publish(red)
        val mail = TestMail()
        for (receiver in listOf(guest, laptop)) {
            val items = leaving(owner, receiver).items
            assertTrue(items.any { it.bundle.icons.isNotEmpty() })
            if (receiver == guest) assertTrue(items.all { it.entries.isEmpty() })
            mail.put(owner, receiver, items.map { makeItem(owner, receiver, it.bundle) })
            with(receiver) {
                val fetch = NativeMailboxFetch(manager, primitives, sessions, clock)
                runBlocking { fetch.round(accountId, mail.mailbox, mail.ticket, mail.limits) }
                assertEquals(red, icons().shared)
                checkAgainstRebuild()
            }
        }
        assertEquals(blue, laptop.icons().effective)
        assertEquals(red, guest.icons().effective)
        guest.assertHoldsNothingOf(owner.privatePartFacts(owner.person))
    }
}

internal class NativeAccountIconTest : NativeAccountIconFixture() {
    @Test
    fun `a private icon survives pairing and rebuild without a folder and its reset syncs`() {
        val phone = firstDevice().track()
        phone.saved(NativeChange.PersonalIcon(red, null))
        assertEquals(red, phone.icons().effective)
        val laptop = pairDevice(phone, "Laptop").track()
        settle(listOf(phone, laptop))
        laptop.restart()
        laptop.locked { db ->
            NativeAccountRows(db, laptop.store(), laptop.primitives).rebuildBatched(laptop.now) {}
        }
        laptop.checkAgainstRebuild()
        assertEquals(AccountIcons(personal = red), laptop.icons())
        assertTrue(laptop.rows("SELECT folderId FROM folder WHERE accountId = ?", 1).isEmpty())
        laptop.saved(NativeChange.PersonalIcon(null, red))
        settle(listOf(laptop, phone))
        assertEquals(AccountIcons(), phone.icons())
        phone.checkAgainstRebuild()
    }

    @Test
    fun `members with no collections see branding while each person's override stays private`() {
        val owner = firstDevice(type = AccountType.Shareable).track()
        val laptop = pairDevice(owner, "Laptop").track()
        val guest = inviteGuest(owner, "Guest").track()
        val phone = pairDevice(guest, "Phone").track()
        val all = listOf(owner, laptop, guest, phone)
        settleRecorded(all)
        owner.publish(red)
        guest.saved(NativeChange.PersonalIcon(blue, null))
        val wire = Wire()
        settleRecorded(all, wire)
        val part = guest.privatePartFacts(guest.person)
        assertTrue(part.entries.isNotEmpty())
        wire.assertNothingOf(part, listOf(owner, laptop))
        listOf(owner, laptop).forEach {
            it.assertHoldsNothingOf(part)
            assertNull(it.icons().personal)
            assertEquals(red, it.icons().effective)
        }
        listOf(guest, phone).forEach {
            it.assertHoldsAllOf(part)
            assertEquals(blue, it.icons().effective)
            assertEquals(red, it.icons().shared)
            assertEquals(1uL, it.locked { _ -> it.store().minimumVersion() })
        }
        laptop.publish(blue)
        settleRecorded(all)
        assertEquals(blue, phone.icons().shared)
        phone.saved(NativeChange.PersonalIcon(null, blue))
        settleRecorded(all)
        assertNull(guest.icons().personal)
        assertEquals(blue, guest.icons().effective)
        val old = assertNotNull(guest.locked { guest.store().vaultIcons.record() })
        owner.publish(null)
        settleRecorded(all)
        all.forEach { device ->
            device.locked {
                val saved = device.store().vaultIcons.take(listOf(old)) { answer, _ ->
                    assertEquals(RecordAnswer.Have, answer)
                    true
                }
                assertFalse(saved)
                assertNull(device.store().vaultIcons.record())
            }
            device.checkAgainstRebuild()
            assertNull(device.icons().effective)
        }
    }

    @Test
    fun `only the owner can publish and an approval is bound to the reviewed revision`() {
        val owner = firstDevice(type = AccountType.Shareable).track()
        val guest = inviteGuest(owner, "Guest").track()
        settleRecorded(listOf(owner, guest))
        val pending = NativeSigningAction.VaultIcon(null, red)
        assertFalse(guest.changeShared(pending) is NativeHostAnswer.Signed)
        owner.publish(blue)
        assertIs<NativeHostAnswer.PlanChanged>(owner.changeShared(pending))
        assertEquals(blue, owner.icons().shared)
        assertFalse(firstDevice().track().changeShared(pending) is NativeHostAnswer.Signed)
    }

    @Test
    fun `concurrent owner decisions converge independently of personal edits`() {
        val owner = firstDevice(type = AccountType.Shareable).track()
        val laptop = pairDevice(owner, "Laptop").track()
        val devices = listOf(owner, laptop)
        settle(devices)
        owner.publish(red)
        laptop.publish(blue)
        owner.saved(NativeChange.PersonalIcon(blue, null))
        laptop.saved(NativeChange.PersonalIcon(red, null))
        settle(devices)
        assertEquals(owner.icons(), laptop.icons())
        assertNotNull(owner.icons().personal)
        assertNotNull(owner.icons().shared)
        devices.forEach { it.checkAgainstRebuild() }
    }

    @Test
    fun `removing a personal icon cannot erase a change that arrived while editing`() {
        val owner = firstDevice().track()
        val laptop = pairDevice(owner, "Laptop").track()
        settle(listOf(owner, laptop))
        owner.saved(NativeChange.PersonalIcon(red, null))
        for (bundle in handOverByHand(owner, laptop).bundles) {
            val headers = bundle.entries.map { it.copy(payload = null) }
            takeByHand(laptop, owner, bundle.copy(entries = headers, payloads = emptyList()))
        }
        assertNull(laptop.icons().personal)
        val missing = assertIs<NativeSaveAnswer.Refused>(laptop.save(NativeChange.PersonalIcon(blue, null)))
        assertEquals(NativeRefusal.ValueNotHeld, missing.reason)
        settle(listOf(owner, laptop))
        val clear = NativeChange.PersonalIcon(null, owner.icons().personal)
        laptop.saved(NativeChange.PersonalIcon(blue, red))
        settle(listOf(owner, laptop))
        val conflict = assertIs<NativeSaveAnswer.HandedBack>(owner.save(clear))
        assertEquals(listOf(NativeHandBack.RowChanged(NativeRowKind.Account, owner.accountId)), conflict.reasons)
        assertEquals(blue, owner.icons().personal)
    }

    @Test
    fun `a later sync repairs a missing shared image after an invalid or early delivery`() {
        val owner = shareableHost().track()
        val guest = inviteGuest(owner, "Guest").track()
        settleRecorded(listOf(owner, guest))
        owner.publish(red)
        val offered = handOverByHand(owner, guest).bundles
        val record = offered.flatMap { it.icons }.single()
        // Simulate a reader waiting for the decision's format to become eligible.
        val decision = offered.first { it.statements.isNotEmpty() }.copy(icons = listOf(record))
        val incoming = NativeArrivals(guest.primitives).read(decision)
        assertTrue(incoming.admit(0uL).bundle.icons.isEmpty())
        assertEquals(listOf(record), incoming.admit(1uL).bundle.icons)
        val future = PublicBytes(byteArrayOf(0x81.toByte(), 0x43, 0xa1.toByte(), 1, 2))
        val newer = takeByHand(guest, owner, Bundle(statements = listOf(future), icons = listOf(record)))
        assertTrue(newer.waiting.isNotEmpty())
        assertEquals(0, newer.refused)
        guest.intakeLimits = IntakeLimits(hostStatements = 1)
        val invalid = PublicBytes(ByteArray(record.size))
        val waiting = takeByHand(guest, owner, decision.copy(icons = listOf(record, invalid)))
        assertTrue(waiting.putOff)
        assertEquals(1, waiting.refused)
        assertNull(guest.icons().sharedRevision)
        guest.intakeLimits = IntakeLimits()
        takeByHand(guest, owner, Bundle(icons = listOf(record)))
        assertNull(guest.icons().shared)
        offered.forEach { takeByHand(guest, owner, it.copy(icons = emptyList())) }
        assertNotNull(guest.icons().sharedRevision)
        assertTrue(guest.icons().sharedMissing)
        guest.intakeLimits = IntakeLimits(hostStatements = 1)
        val full = takeByHand(guest, owner, Bundle(icons = listOf(record)))
        assertTrue(full.putOff)
        assertTrue(guest.icons().sharedMissing)
        guest.intakeLimits = IntakeLimits()
        takeByHand(guest, owner, Bundle(icons = listOf(invalid)))
        assertNull(guest.icons().shared)
        guest.restart()
        settleRecorded(listOf(owner, guest))
        assertEquals(red, guest.icons().shared)
        assertFalse(guest.icons().sharedMissing)
        takeByHand(guest, owner, Bundle(icons = listOf(record, invalid)))
        assertEquals(red, guest.icons().effective)
    }

    @Test
    fun `an owner rename and rebuilding preserve both icons and local customization`() {
        val owner = shareableHost().track()
        val previous = owner.locked { db ->
            db.profileQueries.getByAccountId(owner.accountId).executeAsOne().data_
        }
        owner.publish(red)
        owner.saved(NativeChange.PersonalIcon(blue, null))
        // Both local edits started before either icon arrived.
        runBlocking {
            owner.manager.updateProfileField(previous) { it.copy(name = "Local", useNativePersonName = false) }
            owner.manager.updateProfileField(previous) { it.copy(avatarColor = "#112233", hidden = true) }
        }
        assertIs<NativeHostAnswer.Signed>(owner.rename(owner.person, "New name"))
        owner.checkAgainstRebuild()
        owner.locked { db ->
            val profile = db.profileQueries.getByAccountId(owner.accountId).executeAsOne().data_
            assertEquals("Local", profile.name)
            assertEquals("#112233", profile.avatarColor)
            assertTrue(profile.hidden)
            assertEquals(blue, profile.accountIcons.effective)
            assertEquals(red, profile.accountIcons.shared)
        }
    }

    @Test
    fun `only normalized images can be submitted`() {
        val text = Base64.encode("invalid".encodeToByteArray())
        assertFailsWith<IllegalArgumentException> { NativeChange.PersonalIcon(text, null) }
        assertFailsWith<IllegalArgumentException> { NativeSigningAction.VaultIcon(null, text) }
        assertFalse(red in NativeChange.PersonalIcon(red, null).toString())
        assertFalse(red in NativeSigningAction.VaultIcon(null, red).toString())
    }
}

private fun SyncDevice.icons() = locked { db ->
    db.profileQueries.getByAccountId(accountId).executeAsOne().data_.accountIcons
}

private fun SyncDevice.publish(png: String?) {
    val change = NativeSigningAction.VaultIcon(icons().sharedRevision, png)
    assertIs<NativeHostAnswer.Signed>(changeShared(change))
}

private fun SyncDevice.changeShared(change: NativeSigningAction.VaultIcon) = signed { signer, db, seed, now ->
    signer.vaultIcon(db, accountId, change, seed, now)
}
