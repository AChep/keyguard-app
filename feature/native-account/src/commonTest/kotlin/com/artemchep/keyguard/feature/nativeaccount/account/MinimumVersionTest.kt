package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The account's minimum version is the highest `version` among
 * `genesis` and every `settings` that counts, read off the statements a device holds in any
 * order; a build is below it where it is above what the build implements.
 */
class MinimumVersionTest {
    private val account = TestAccount()
    private val hostDevice = account.deviceAdd(account.host)
    private val guest = account.personAdd()
    private val guestDevice = account.deviceAdd(guest.id)
    private val start = account.holdings(account.host, hostDevice, listOf(hostDevice, guest, guestDevice), emptyList())

    private fun taken(
        holdings: Holdings,
        vararg statements: Statement,
    ): Holdings = statements.fold(holdings) { held, statement ->
        val taken = takeStatement(held, statement)
        assertEquals(StatementAnswer.Take, taken.answer, statement.toString())
        taken.holdings
    }

    private fun minimum(holdings: Holdings) = AccountState.of(holdings).minimumVersion

    @Test
    fun `genesis alone gives its version`() {
        assertEquals(1uL, minimum(start))
        assertFalse(AccountState.of(start).belowMinimum)
        val later = start.copy(statements = start.statements + (account.host to account.genesis.copy(version = 3uL)))
        assertEquals(3uL, minimum(later))
        assertTrue(AccountState.of(later).belowMinimum)
    }

    @Test
    fun `a settings of the host raises it and the build is below it`() {
        val raised = taken(start, account.settings(2uL))
        assertEquals(2uL, minimum(raised))
        assertTrue(AccountState.of(raised).belowMinimum)
        // A build that implements 2 is not below it.
        assertFalse(AccountState.of(raised, implemented = 2uL).belowMinimum)
    }

    @Test
    fun `a settings at or below the minimum counts and changes nothing`() {
        val same = account.settings(1uL)
        val at = taken(start, same)
        assertTrue(same.id in AccountState.of(at).counting)
        assertEquals(1uL, minimum(at))
        val raised = taken(start, account.settings(3uL), account.settings(2uL))
        assertEquals(3uL, minimum(raised))
        // Below genesis's own version, it changes nothing either.
        val later = start.copy(statements = start.statements + (account.host to account.genesis.copy(version = 3uL)))
        assertEquals(3uL, minimum(taken(later, account.settings(2uL))))
    }

    @Test
    fun `a settings not signed by the host is refused and changes nothing`() {
        val byGuest = Settings(account.base(account.id(), by = guest.id), version = 2uL)
        assertEquals(StatementAnswer.Refuse, takeStatement(start, byGuest).answer)
        val unsigned = Settings(account.base(account.id()).copy(personSigned = false), version = 2uL)
        assertEquals(StatementAnswer.Refuse, takeStatement(start, unsigned).answer)
        assertEquals(1uL, minimum(start))
    }

    @Test
    fun `several offered in every order give one minimum`() {
        val all = listOf(account.settings(2uL), account.settings(1uL), account.settings(3uL), account.settings(2uL))
        permutations(all).forEach { order ->
            val held = taken(start, *order.toTypedArray())
            assertEquals(3uL, minimum(held), order.map { it.version }.toString())
        }
    }

    @Test
    fun `the minimum does not fall - no removal makes a settings void`() {
        val raised = taken(start, account.settings(2uL))
        val removed = taken(raised, account.personRemove(guest.id))
        assertEquals(2uL, minimum(removed))
        assertTrue(AccountState.of(removed).belowMinimum)
    }

    @Test
    fun `a private account has its settings too`() {
        val private = TestAccount(AccountType.Private)
        val device = private.deviceAdd(private.host)
        val held = private.holdings(private.host, device, listOf(device), emptyList())
        val settings = private.settings(2uL)
        val taken = takeStatement(held, settings)
        assertEquals(StatementAnswer.Take, taken.answer)
        assertEquals(2uL, AccountState.of(taken.holdings).minimumVersion)
    }

    private fun <T> permutations(items: List<T>): List<List<T>> = if (items.size <= 1) {
        listOf(items)
    } else {
        items.indices.flatMap { i ->
            permutations(items.filterIndexed { j, _ -> j != i }).map { listOf(items[i]) + it }
        }
    }
}
