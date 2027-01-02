package com.artemchep.keyguard.feature.auth.nativeaccount.conflicts

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.answer
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativeCollection
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeVaultDetail
import com.artemchep.keyguard.feature.auth.nativeaccount.review.NativeReviewRoute
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.quicksearch.createVaultItem
import com.artemchep.keyguard.feature.home.vault.screen.nativeConflictBadges
import com.artemchep.keyguard.feature.home.vault.screen.vaultConflictAction
import com.artemchep.keyguard.feature.home.vault.screen.withConflictBadges
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictItem
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewTarget
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NativeConflictsTest {
    private val account = createAccount("vault", AccountType.NATIVE)
    private val cipher = createSecret("item", accountId = "vault", collectionIds = setOf("home")).copy(reprompt = true)
    private val collection = nativeCollection("home", "Household", accountId = "vault")
    private val target = NativeReviewTarget("item", "home", cipher.revision, reprompt = true, canEdit = true)
    private val item = NativeConflictItem(target, 2, DSecret.Type.Login, "Home Wi-Fi", "Household")
    private val index = NativeConflictIndex.Ready(mapOf(target.id to item))

    @Test
    fun listAndItemShareVerificationButNeverShareARememberedGrant() = runBlocking<Unit> {
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            val opened = mutableListOf<NativeReviewRoute.Item>()
            val detail = scope.nativeVaultDetail(account, cipher, collection)
            val list = scope.nativeConflictsState("vault", "session", index, true, "Untitled", {}, opened::add)
            val row = assertIs<NativeConflictsState.Ready>(list).items.single()
            assertEquals(2, row.fields)
            assertFalse(row.viewOnly)
            assertFalse("Home Wi-Fi" in list.toString())
            row.onClick()
            screen.answer(ElevatedAccessResult.Deny)
            assertTrue(opened.isEmpty())
            row.onClick()
            screen.answer(ElevatedAccessResult.Allow)
            assertEquals(NativeReviewRoute.Item("vault", target, "session"), opened.single())
            assertFalse(detail.granted.value)
            val action = assertNotNull(detail.vaultConflictAction(index, "session"))
            val notice = assertNotNull(action.notice)
            assertSame(notice.onClick, action.menu.onClick)
            assertNotNull(notice.onClick).invoke()
            screen.answer(ElevatedAccessResult.Allow)
            assertTrue(detail.granted.value)
            assertEquals(opened.single(), screen.routes.poll())
            row.onClick()
            screen.answer(ElevatedAccessResult.Deny)
            assertEquals(1, opened.size)

            val retired = scope.nativeVaultDetail(account, cipher, collection)
            val stale = assertNotNull(retired.vaultConflictAction(index, "session"))
            assertNotNull(stale.menu.onClick).invoke()
            retired.binding.retire()
            screen.answer(ElevatedAccessResult.Allow)
            assertFalse(retired.granted.value)
            assertTrue(screen.routes.isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun theMenuIsAvailableBeforeBackfillAndHiddenItemsHaveNoAction() = runBlocking<Unit> {
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            suspend fun action(
                result: NativeConflictIndex,
                source: DSecret = cipher,
                group: DCollection = collection,
            ) = scope.nativeVaultDetail(account, source, group).vaultConflictAction(result, "session")

            assertNull(assertNotNull(action(NativeConflictIndex.Checking)).notice)
            assertNull(assertNotNull(action(NativeConflictIndex.Failed)).notice)
            assertNull(action(NativeConflictIndex.Restricted))
            assertNull(action(NativeConflictIndex.Ready(emptyMap())))
            assertNull(action(index, cipher.copy(revision = target.revision + 1)))
            assertNull(action(index, cipher.copy(isKeptCopy = true)))
            assertNull(action(index, group = collection.copy(hidePasswords = true)))
            assertNull(action(index, group = collection.copy(accountId = "other")))
            val list = scope.nativeConflictsState("vault", "session", index, false, "Untitled", {}, {})
            assertTrue(assertIs<NativeConflictsState.Ready>(list).items.single().viewOnly)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun badgesAreJoinedOnlyWithTheMatchingRevisionInTheRightAccount() = runBlocking<Unit> {
        val reads = mutableListOf<String>()
        val accounts = flowOf(listOf(account, createAccount("other", AccountType.KEEPASS)))
        val badges = nativeConflictBadges(accounts) { id ->
            reads += id
            flowOf(index)
        }.last()
        assertEquals(listOf("vault"), reads)
        val rows = listOf(
            cipher,
            cipher.copy(accountId = "other"),
            cipher.copy(revision = cipher.revision + 1),
            cipher.copy(collectionIds = setOf("another")),
            cipher.copy(isKeptCopy = true),
            cipher.copy(deletedDate = TEST_INSTANT),
        ).mapIndexed { i, secret -> createVaultItem("row-$i", secret) }
        val result = rows.withConflictBadges(badges).filterIsInstance<VaultItem2.Item>()
        assertEquals(listOf("row-0"), result.filter { it.hasConflicts }.map { it.id })
        assertSame(rows[1], result[1])
        assertSame(rows, rows.withConflictBadges(emptyMap()))
    }
}
