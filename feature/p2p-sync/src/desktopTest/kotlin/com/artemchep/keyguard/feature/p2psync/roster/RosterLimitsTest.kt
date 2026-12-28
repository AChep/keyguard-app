package com.artemchep.keyguard.feature.p2psync.roster

import com.artemchep.keyguard.feature.p2psync.clock.Hlc
import com.artemchep.keyguard.feature.p2psync.crypto.signToBase64Url
import com.artemchep.keyguard.feature.p2psync.model.DeviceRecordRules
import com.artemchep.keyguard.feature.p2psync.model.Revocation
import com.artemchep.keyguard.feature.p2psync.model.Roster
import com.artemchep.keyguard.feature.p2psync.testing.TestCrypto
import com.artemchep.keyguard.feature.p2psync.testing.TestGroup
import com.artemchep.keyguard.feature.p2psync.testing.nextUuid
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Where the limits of a roster are, at their real size. The rosters take up to 2 MiB, which a native debug build
 * signs and checks for a minute, so only the desktop JVM runs these. `SignedRosterFormatTest` checks on every
 * platform, with lower limits, what a refused merge does.
 */
class RosterLimitsTest {
    private val crypto = TestCrypto(52)
    private val random = Random(52)
    private val group = TestGroup(crypto, size = 2, random = random)
    private val founder = group.founder

    @Test
    fun `a roster holds 256 devices and not one more`() {
        val full = group.roster.copy(devices = group.roster.devices + newcomers(256 - group.roster.devices.size))
        assertEquals(256, group.validator.validate(full).devices.size)
        assertEquals(256, assertNotNull(group.validator.mergeOrNull(group.roster, full)).devices.size)

        val tooMany = full.copy(devices = full.devices + newcomers(1))
        assertEquals(emptyList(), group.validator.validate(tooMany).devices)
        assertNull(group.validator.mergeOrNull(group.roster, tooMany))
    }

    @Test
    fun `a roster takes as many bytes as a message carries`() {
        val padding = "x".repeat(DeviceRecordRules.MAX_REVOCATION_BYTES - 1_024)
        val revocations = List(Roster.MAX_BYTES / padding.length + 1) { index -> revocation(index, padding) }
        // With room for the devices and the rest of the message.
        val count = (Roster.MAX_BYTES - 64 * 1_024) / DeviceRecordRules.MAX_REVOCATION_BYTES
        val fits = group.roster.copy(revoked = revocations.take(count))
        assertEquals(count, assertNotNull(group.validator.mergeOrNull(group.roster, fits)).revoked.size)

        val tooLarge = group.roster.copy(revoked = revocations)
        assertNull(group.validator.mergeOrNull(group.roster, tooLarge))
    }

    private fun newcomers(count: Int) = List(count) { index ->
        group.admit(group.newKeys(random), by = founder, at = Hlc(2_000L + index, 0, founder.id))
    }

    /** A signed revocation with the [padding] in a field of a newer build. */
    private fun revocation(
        index: Int,
        padding: String,
    ): Revocation {
        // An authority key may revoke a device no roster holds.
        val target = random.nextUuid()
        val at = Hlc(8_000L + index, 0, founder.id)
        val revocation = group.signer.revoke(group.roster, target, at, founder.id, founder.authorityPrivate)
        val padded = revocation.raw - "sig" + ("padding" to JsonPrimitive(padding))
        val unsigned = Revocation.fromRaw(JsonObject(padded))
        val bytes = RosterSignatures.revocationBytes(group.groupId, unsigned)
        return unsigned.copy(sig = crypto.signToBase64Url(founder.authorityPrivate, bytes))
    }
}
