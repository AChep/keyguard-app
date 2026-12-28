package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Who is handed which statement. */
class PeerViewTest {
    @Test
    fun `a device that is not active is handed the removal that names it and nothing else`() {
        val account = TestAccount(AccountType.Private)
        val adds = (0 until 3).map { account.deviceAdd(account.host) }
        val removed = account.deviceRemove(adds[2], lost = true)
        val held = account.holdings(account.host, adds[0], adds + removed, emptyList())
        val statements = StatementsHeld.of(held)

        val gone = PeerView(statements, adds[2].id)
        assertFalse(gone.isActive)
        assertTrue(gone.mayHand(removed), "Its own removal.")
        assertFalse(gone.mayHand(adds[1]), "Another device's statement.")
        assertFalse(gone.mayHand(account.genesis), "Not even the account's first statement.")

        val there = PeerView(statements, adds[1].id)
        assertTrue(there.isActive)
        assertTrue(there.mayHand(removed))
        assertTrue(there.mayHand(adds[1]))
    }
}
