package com.artemchep.keyguard.feature.auth.nativeaccount.history

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.answer
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativeCollection
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeVaultDetail
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.screen.vaultHistoryAction
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryItem
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeHistoryActionTest {
    @Test
    fun historyRequiresAReadableLiveNativeItemAndHonorsItsExistingVerification() = runBlocking {
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            val secret = createSecret("item", accountId = "vault", collectionIds = setOf("home")).copy(reprompt = true)
            val home = nativeCollection("home", "Household", accountId = "vault", readOnly = true)
            suspend fun action(
                type: AccountType = AccountType.NATIVE,
                item: DSecret = secret,
                group: DCollection = home,
                index: NativeConflictIndex? = NativeConflictIndex.Ready(emptyMap()),
                session: String? = "unlocked",
            ) = scope.nativeVaultDetail(createAccount("vault", type), item, group).vaultHistoryAction(index, session)

            assertNull(action(type = AccountType.KEEPASS))
            assertNull(action(group = home.copy(accountId = "another")))
            assertNull(action(group = home.copy(hidePasswords = true)))
            assertNull(action(item = secret.copy(isKeptCopy = true)))
            assertNull(action(item = secret.copy(deletedDate = TEST_INSTANT)))
            assertNull(action(item = secret.copy(service = secret.service.copy(deleted = true))))
            assertNull(action(index = null))
            assertNull(action(index = NativeConflictIndex.Restricted))
            assertNull(action(session = null))

            val detail = scope.nativeVaultDetail(createAccount("vault", AccountType.NATIVE), secret, home)
            val history = detail.vaultHistoryAction(NativeConflictIndex.Ready(emptyMap()), "unlocked")
            val open = assertNotNull(history?.onClick)
            open()
            screen.answer(ElevatedAccessResult.Deny)
            assertTrue(screen.routes.isEmpty())
            assertFalse(detail.granted.value)
            open()
            screen.answer(ElevatedAccessResult.Allow)
            val route = assertIs<NativeHistoryRoute>(screen.routes.poll())
            assertEquals(NativeHistoryItem("vault", "item", "home", true), route.item)
            assertFalse("vault" in route.toString())
            assertTrue(route.belongsTo("unlocked"))
            assertFalse(route.belongsTo("another session"))
            assertTrue(detail.granted.value)
            open()
            assertEquals(route, screen.routes.poll())
            detail.binding.retire()
            open()
            assertTrue(screen.routes.isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }
}
