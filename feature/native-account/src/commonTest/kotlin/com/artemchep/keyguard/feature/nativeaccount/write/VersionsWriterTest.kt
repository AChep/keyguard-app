package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.judgeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.SettingsFields
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.codec.formatOf
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.model.VaultIconChange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The writer of `settings`, and every writer of
 * a build below the account's minimum version, which refuses before it signs anything.
 */
class VersionsWriterTest {
    /** A person's key that counts what it signs. */
    private class Counting(of: PersonSigner) {
        var signed = 0
        val signer = PersonSigner(
            PersonSigningKey { message ->
                signed += 1
                of.key.sign(message)
            },
            of.signKey,
            of.sealKey,
            of.pqSignKey,
        )
    }

    /** A writer of a build that implements format version 2: the seam a test plays a later build with. */
    private fun later(fixture: HostFixture) = StatementWriter(fixture.primitives, implemented = 2uL)

    @Test
    fun `a settings is signed only for a version the build implements and above the minimum`() {
        val fixture = HostFixture()
        val signer = fixture.host.signer
        assertEquals(
            Signed.Refused(StatementRefusal.VersionNotImplemented),
            fixture.writer.settings(fixture.held, 2uL, signer, fixture.genesis),
        )
        assertEquals(
            Signed.Refused(StatementRefusal.VersionNotAbove),
            fixture.writer.settings(fixture.held, 1uL, signer, fixture.genesis),
        )
        assertEquals(
            Signed.Refused(StatementRefusal.VersionNotAbove),
            later(fixture).settings(fixture.held, 1uL, signer, fixture.genesis),
        )
        assertEquals(
            Signed.Refused(StatementRefusal.VersionNotImplemented),
            later(fixture).settings(fixture.held, 3uL, signer, fixture.genesis),
        )
        // A guest's device signs none: the kind is the host's.
        val guest = fixture.guest()
        val device = fixture.device(guest)
        val guestHeld = fixture.held.copy(person = guest.id, device = device.id)
        assertEquals(
            Signed.Refused(StatementRefusal.NotHost),
            later(fixture).settings(guestHeld, 2uL, guest.signer, fixture.genesis),
        )
    }

    @Test
    fun `only an owner of a shared account sets or clears the icon at the current minimum`() {
        val single = HostFixture(AccountType.Private)
        val clear = VaultIconChange(null)
        assertEquals(
            Signed.Refused(StatementRefusal.PrivateAccount),
            single.writer.vaultIcon(single.held, clear, single.host.signer, single.genesis),
        )
        val fixture = HostFixture()
        val signer = fixture.host.signer
        val guest = fixture.guest()
        val device = fixture.device(guest)
        val guestHeld = fixture.held.copy(person = guest.id, device = device.id)
        assertEquals(
            Signed.Refused(StatementRefusal.NotHost),
            fixture.writer.vaultIcon(guestHeld, clear, guest.signer, fixture.genesis),
        )
        for (icon in listOf(VaultIconChange(Id.of(fixture.fresh())), clear)) {
            val signed = fixture.writer.vaultIcon(fixture.held, icon, signer, fixture.genesis)
            val made = fixture.hostTakes(assertIs<Signed.Done<FinishedStatement>>(signed).value)
            assertEquals(SettingsFields(1uL, icon), fixture.codec.statements.read(made.bytes).ok().fields.kind)
            assertEquals(icon, fixture.held.vaultIcon?.icon)
        }
        val upgrade = later(fixture).settings(fixture.held, 2uL, signer, fixture.genesis)
        fixture.hostTakes(assertIs<Signed.Done<FinishedStatement>>(upgrade).value)
        assertEquals(
            Signed.Refused(StatementRefusal.VersionNotImplemented),
            later(fixture).vaultIcon(fixture.held, clear, signer, fixture.genesis),
        )
    }

    @Test
    fun `a settings to 2 through the seam is format 1 carries no keys counts and raises the minimum`() {
        listOf(AccountType.Shareable, AccountType.Private).forEach { type ->
            val fixture = HostFixture(type)
            val basis = statementBasis(fixture.held)
            val made = assertIs<Signed.Done<FinishedStatement>>(
                later(fixture).settings(fixture.held, 2uL, fixture.host.signer, fixture.genesis),
            ).value
            // Written in the format of the minimum it raises from.
            assertEquals(1uL, formatOf(made.bytes), "$type")
            val read = fixture.codec.statements.read(made.bytes).ok()
            assertEquals(SettingsFields(2uL), read.fields.kind, "$type")
            assertNull(read.fields.kind.keysPart, "$type")
            assertEquals(basis.n, read.fields.common.n, "$type")
            assertEquals(basis.prev, read.fields.common.prev, "$type")
            assertTrue(made.bytes.size <= REMOVAL_LIMIT, "$type")
            // The module's own judge takes it as counting; the minimum rises to 2.
            val settings = assertIs<Settings>(made.statement)
            assertEquals(2uL, settings.version, "$type")
            assertEquals(StatementAnswer.Take, judgeStatement(settings, fixture.holdings), "$type")
            fixture.hostTakes(made)
            assertEquals(2uL, fixture.state().minimumVersion, "$type")
            assertTrue(fixture.state().belowMinimum, "$type")
            assertFalse(AccountState.of(fixture.holdings, implemented = 2uL).belowMinimum, "$type")
            // Now at the minimum: nothing more to raise to.
            assertEquals(
                Signed.Refused(StatementRefusal.VersionNotAbove),
                later(fixture).settings(fixture.held, 2uL, fixture.host.signer, fixture.genesis),
                "$type",
            )
            // A raise from 2 is written in format 2, which this codec does not write.
            assertEquals(
                Signed.Refused(StatementRefusal.VersionNotImplemented),
                StatementWriter(fixture.primitives, implemented = 3uL)
                    .settings(fixture.held, 3uL, fixture.host.signer, fixture.genesis),
                "$type",
            )
        }
    }

    @Test
    fun `a settings with a long prev still fits 225500 bytes naming fewer ids`() {
        val fixture = HostFixture()
        val host = fixture.acct
        // 8,000 statements of the host none of which names another: 34 bytes each in `prev`.
        val many = (1..8_000).associate { n ->
            val id = Id.of(ByteArray(32) { index -> if (index < 4) (n shr (8 * (3 - index))).toByte() else 7 })
            id to Settings(StatementBase(id, host, 3uL, emptySet(), personSigned = true), version = 1uL)
        }
        val held = fixture.held.copy(statements = fixture.held.statements + many)
        val made = assertIs<Signed.Done<FinishedStatement>>(
            later(fixture).settings(held, 2uL, fixture.host.signer, fixture.genesis),
        ).value
        assertTrue(made.bytes.size <= REMOVAL_LIMIT)
        val prev = fixture.codec.statements.read(made.bytes).ok().fields.common.prev
        assertTrue(prev.isNotEmpty() && prev.size < statementBasis(held).prev.size)
        assertEquals(statementBasis(held).prev.take(prev.size), prev)
    }

    @Suppress("LongMethod") // Every writer, one after the other, over one state below the minimum.
    @Test
    fun `below the minimum every writer refuses with its reason and signs nothing`() {
        val fixture = HostFixture()
        val guest = fixture.guest()
        val guestDevice = fixture.device(guest)
        val collection = fixture.create()
        val grant = fixture.grant(collection, guest, GrantLevel.Edit).statement.statement.id
        val second = fixture.secondHostDevice()
        fixture.hostTakes(
            assertIs<Signed.Done<FinishedStatement>>(
                later(fixture).settings(fixture.held, 2uL, fixture.host.signer, fixture.genesis),
            ).value,
        )
        val held = fixture.held
        val counting = Counting(fixture.host.signer)
        val signer = counting.signer
        val genesis = fixture.genesis
        val below = Signed.Refused(StatementRefusal.BelowMinimum)
        val writer = fixture.writer
        val hosts = fixture.hosts
        val sources = fixture.sources
        val questions = fixture.questions()

        assertEquals(below, writer.create(held, signer, genesis))
        assertEquals(below, writer.vaultIcon(held, VaultIconChange(null), signer, genesis))
        assertEquals(below, writer.purge(held, collection, listOf(Id.of(ByteArray(16) { 1 })), signer, genesis))
        assertEquals(below, writer.collectionDelete(held, collection, signer, genesis))
        val otherDevice = checkNotNull(second.device)
        assertEquals(below, writer.deviceRemove(held, otherDevice, lost = true, person = signer))
        assertEquals(below, writer.settings(held, 3uL, signer, genesis))
        val codec = fixture.codec
        val invitee = codec.invitee(PublicBytes(fixture.fresh()))
        assertEquals(below, hosts.personAdd(held, invitee, "Other", signer, genesis))
        assertEquals(below, hosts.rename(held, guest.id, "Renamed", signer, genesis))
        assertEquals(below, hosts.grant(held, collection, guest.id, GrantLevel.View, signer, sources))
        assertEquals(below, hosts.rekey(held, signer, sources))
        assertFalse(isRekeyNeeded(held, sources.keysWithSecret()))
        val plannedBelow = Planned.Refused(StatementRefusal.BelowMinimum)
        assertEquals(plannedBelow, hosts.planRevoke(questions, grant))
        assertEquals(plannedBelow, hosts.planPersonRemove(questions, guest.id))
        assertEquals(plannedBelow, hosts.planDeviceCut(questions, guestDevice.id))
        assertEquals(below, hosts.revoke(questions, grant, signer, sources))
        assertEquals(below, hosts.personRemove(questions, guest.id, signer, sources))
        assertEquals(below, hosts.deviceCut(questions, guestDevice.id, signer, sources))
        // A guest's own device, below the minimum too.
        val guestHeld = held.copy(person = guest.id, device = guestDevice.id)
        assertEquals(below, writer.deviceRemove(guestHeld, guestDevice.id, lost = false, person = guest.signer))
        // A change into entries is planned by nobody.
        val request = ChangeRequest(
            place = WritePlace.Collection(collection),
            item = Id.of(ByteArray(16) { 2 }),
            time = 1uL,
            set = listOf(FieldPath("/name")),
            deleted = emptyList(),
        )
        assertEquals(
            WritePlan.Refused(WriteRefusal.BelowMinimum),
            planChange(questions, request) { _: ChainId -> null },
        )
        // Both halves of a deviceAdd.
        var deviceSigned = 0
        val seed = fixture.fresh()
        val deviceKey = PersonSigningKey { message ->
            deviceSigned += 1
            fixture.codec.deviceKey(seed).sign(message)
        }
        val basis = statementBasis(held)
        val sessionKey = SealingKeys.of(fixture.primitives, fixture.fresh()).publicKey
        val signKey = PublicBytes(fixture.codec.crypto.ed25519PublicKey(seed))
        val pqSignKey = devicePqSignKeyOf(fixture.primitives, seed)
        val acct = fixture.acct
        assertNull(
            writer.deviceAddHalf(acct, basis.by, basis.n, basis.prev, signKey, sessionKey, pqSignKey, deviceKey, 2uL),
        )
        val half = checkNotNull(
            writer.deviceAddHalf(acct, basis.by, basis.n, basis.prev, signKey, sessionKey, pqSignKey, deviceKey, 1uL),
        )
        assertEquals(1, deviceSigned)
        assertNull(writer.finishDeviceAdd(half, signer, minimum = 2uL))
        assertEquals(0, counting.signed)
    }
}
