package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.codec.SettingsFields
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.HostFixture
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The showing side of a pairing works the account's minimum out by the one
 * rule `AccountState.minimumVersion` follows ([minimumOf] uses `minimumVersionOf`): for the same
 * statements both answer the same, and the floor is format 1 whatever the build implements.
 */
class MinimumOfTest {
    /** The statements [fixture]'s device holds, read from their bytes, `genesis` first, and [extra]. */
    private fun objects(
        fixture: HostFixture,
        extra: List<ByteArray> = emptyList(),
    ): List<StatementObject> {
        val genesis = fixture.made.genesis.statement.id
        val rest = fixture.holdings.statements.keys.filter { it != genesis }.map { checkNotNull(fixture.bytes[it]) }
        return (listOf(fixture.genesis) + rest + extra).map { fixture.codec.statements.read(it).ok() }
    }

    private fun assertOneRule(
        fixture: HostFixture,
        expected: ULong,
        extra: List<ByteArray> = emptyList(),
    ) {
        val state = AccountState.of(fixture.holdings).minimumVersion
        assertEquals(expected, state)
        assertEquals(state, minimumOf(fixture.primitives, objects(fixture, extra)))
    }

    @Test
    fun `with no settings both answer format 1`() {
        assertOneRule(HostFixture(), expected = 1uL)
    }

    @Test
    fun `with a settings of the host both answer its version`() {
        val fixture = HostFixture()
        val later = StatementWriter(fixture.primitives, implemented = 2uL)
        fixture.hostTakes(
            assertIs<Signed.Done<FinishedStatement>>(
                later.settings(fixture.held, 2uL, fixture.host.signer, fixture.genesis),
            ).value,
        )
        assertOneRule(fixture, expected = 2uL)
    }

    @Test
    fun `a settings the host did not sign counts for neither`() {
        val fixture = HostFixture()
        val guest = fixture.guest()
        // By the guest, signed with the guest's key; and naming the host as `by`, signed with the guest's key.
        val byGuest = StatementFields(StatementCommon(fixture.acct, guest.id, 9uL, emptyList()), SettingsFields(2uL))
        val forged = StatementFields(StatementCommon(fixture.acct, fixture.acct, 9uL, emptyList()), SettingsFields(3uL))
        val extra = listOf(byGuest, forged).map { fixture.codec.statements.write(it, guest.signer.key) }
        assertOneRule(fixture, expected = 1uL, extra = extra)
    }

    @Test
    fun `with the seam at 2 an account whose minimum is 1 still answers 1`() {
        val fixture = HostFixture()
        assertEquals(1uL, AccountState.of(fixture.holdings, implemented = 2uL).minimumVersion)
        assertEquals(1uL, minimumOf(fixture.primitives, objects(fixture)))
    }
}
