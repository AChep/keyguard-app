package com.artemchep.keyguard.feature.auth.nativeaccount.waiting

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativeCollection
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeVaultDetail
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultDetailNative
import com.artemchep.keyguard.feature.home.vault.screen.VaultDetailTarget
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.navigation.RouteDescriptor
import com.artemchep.keyguard.provider.nativeaccount.newItemId
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncFailures
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingDetail
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingItem
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingList
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaitingSync
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.syncStatus
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.provider.nativeaccount.value
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NativeWaitingTest {
    private val account = createAccount("vault", AccountType.NATIVE)
    private val item = createSecret("login", accountId = "vault", collectionIds = setOf("collection"))
    private val collection = nativeCollection("collection", "Home", accountId = "vault")

    @Test
    fun onlyTheCurrentAuthorizedProjectionMayShowItsLabels() {
        val protected = item.copy(reprompt = true)
        val allowed = listOf(collection)
        assertFalse(assertNotNull(waitingSelection(account, protected, allowed, false)).showFields)
        assertTrue(assertNotNull(waitingSelection(account, protected, allowed, true)).showFields)
        val restricted = listOf(collection.copy(hidePasswords = true))
        assertFalse(assertNotNull(waitingSelection(account, protected, restricted, true)).showFields)
        assertNull(waitingSelection(account, item.copy(isKeptCopy = true), allowed, true))
        assertNull(waitingSelection(account, item.copy(deletedDate = TEST_INSTANT), allowed, true))
        assertNull(waitingSelection(account, item, listOf(collection.copy(accountId = "another")), true))
        assertNull(waitingSelection(account.copy(type = AccountType.KEEPASS), item, allowed, true))
        assertNull(waitingSelection(account, item, emptyList(), true))
    }

    @Test
    fun unavailableValuesAreInertAndUnknownPathsNeverReachTheItem() = runBlocking<Unit> {
        val detail = NativeWaitingDetail(
            missing = setOf("/login/password", "/unknown/personal-label"),
            unavailable = setOf("/notes"),
            earlier = true,
        )
        val screen = NativeFakeScreen()
        try {
            var attempts = 0
            val rows = screen.create().waitingNotices(detail, NativeWaitingSync(false)) { attempts++ }
            val fields = rows.filterIsInstance<VaultViewItem.Action>()
            assertEquals(listOf("password", "notes"), fields.map { it.title })
            assertEquals(
                listOf("native_value_not_received", "native_value_unavailable"),
                fields.map { it.text },
            )
            assertTrue(fields.all { it.onClick == null && it.enabled })
            assertTrue(rows.none { it is VaultViewItem.Value })
            assertFalse("personal-label" in rows.toString())
            assertEquals(2, rows.filterIsInstance<VaultViewItem.Info>().size)
            rows.filterIsInstance<VaultViewItem.Button>().single().onClick()
            assertEquals(1, attempts)
            val withheld = screen.create().waitingNotices(detail.copy(withheld = true), NativeWaitingSync(true)) {
                error("busy")
            }
            assertTrue(withheld.none { it is VaultViewItem.Button })
            assertFalse("password" in withheld.toString())
            val earlier = screen.create().waitingNotices(
                NativeWaitingDetail(emptySet(), emptySet(), true),
                NativeWaitingSync(false),
            ) {}
            assertEquals("native_waiting_item_earlier", earlier.filterIsInstance<VaultViewItem.Info>().single().name)
            assertTrue(earlier.none { it is VaultViewItem.Action })
        } finally {
            screen.scope.cancel()
        }
    }

    private fun waitingLogin(a: SyncDevice): Pair<DCollection, DSecret> {
        val vault = assertNotNull(a.testAccount)
        val id = newItemId()
        val place = WritePlace.Collection(vault.collection)
        vault.write(place, id, 1_794_960_000_000uL, listOf(value("/type", text("Login"))))
        vault.write(
            place,
            id,
            1_794_960_001_000uL,
            listOf(value("/login/password", text("secret"))),
            withPayload = false,
        )
        vault.rebuild()
        val cipher = assertNotNull(a.cipher(ItemIds.text(id)))
        val group = collection.copy(id = vault.collection.toString(), accountId = a.accountId)
        val login = createSecret(
            cipher.cipherId,
            accountId = a.accountId,
            collectionIds = setOf(group.id),
            reprompt = true,
        ).copy(revision = cipher.dataRevCounter)
        return group to login
    }

    @Test
    fun waitingDetailShowsHistoryButCannotFollowTheItemIntoAnotherCollection() = runBlocking<Unit> {
        val device = firstDevice()
        val (group, login) = waitingLogin(device)
        val native = VaultDetailNative(
            sync = device.syncStatus(),
            save = testNativeAccountSave(device.manager),
            queueSyncById = object : QueueSyncById {
                override fun invoke(accountId: AccountId): IO<Unit> = error("Unexpected sync")
            },
            expectedCollectionId = group.id,
            sessionId = "session",
        )
        val screen = NativeFakeScreen()
        val account = createAccount(device.accountId, AccountType.NATIVE)
        val detail = screen.create().nativeVaultDetail(account, login, group)
        val target = VaultDetailTarget(login, detail.references)
        val selected = MutableStateFlow(target)
        val allowed = native.guard(selected, login.accountId, login.id).produceIn(this)
        try {
            withTimeout(30.seconds) {
                assertEquals(target, allowed.receive())
                val rows = native.observe(detail).first { it.waiting.isNotEmpty() && it.history != null }
                assertTrue(rows.waiting.none { it is VaultViewItem.Action })
                assertNull(rows.conflict)
                selected.value = target.copy(cipher = login.copy(collectionIds = setOf("other")))
                assertNull(allowed.receive())
            }
        } finally {
            allowed.cancel()
            screen.scope.cancel()
        }
    }

    @Test
    fun verificationRevealsOnlyTheWaitingLabelAndSyncTargetsThatAccount() = runBlocking<Unit> {
        val a = firstDevice()
        val (group, login) = waitingLogin(a)
        val granted = MutableStateFlow(false)
        val queued = CompletableDeferred<AccountId>()
        var requests = 0
        val sync = object : QueueSyncById {
            override fun invoke(accountId: AccountId): IO<Unit> {
                requests++
                return { assertTrue(queued.complete(accountId)) }
            }
        }
        val screen = NativeFakeScreen()
        val failures = NativeSyncFailures()
        val binding = DetailBinding(screen.create())
        val notices = binding.nativeWaitingNotices(
            createAccount(a.accountId, AccountType.NATIVE),
            login,
            listOf(group),
            granted,
            a.syncStatus(failures = failures),
            sync,
        ).produceIn(this)
        try {
            suspend fun next() = withTimeout(30.seconds) { notices.receive() }
            assertNull(next())
            val protected = assertNotNull(next())
            assertTrue(protected.items.none { it is VaultViewItem.Action })
            granted.value = true
            assertNull(next())
            val visible = assertNotNull(next())
            assertEquals("password", visible.items.filterIsInstance<VaultViewItem.Action>().single().title)
            val button = visible.items.filterIsInstance<VaultViewItem.Button>().single()
            button.onClick()
            assertEquals(AccountId(a.accountId), withTimeout(30.seconds) { queued.await() })
            val offline = BitwardenMeta.LastSyncResult.Failure(
                timestamp = a.clock.now(),
                causeCode = SyncFailureCause.RELAY_NETWORK.code,
            )
            failures.recordRelay(a.accountId, offline)
            val failed = assertNotNull(next())
            val failure = failed.items.filterIsInstance<VaultViewItem.Info>().single { it.id == "waiting.failure" }
            assertEquals("native_sync_relay_error_network", failure.message)
            assertEquals("password", failed.items.filterIsInstance<VaultViewItem.Action>().single().title)
            failures.recordRelay(a.accountId, null)
            assertTrue(assertNotNull(next()).items.none { it.id == "waiting.failure" })
            granted.value = false
            assertNull(next())
            assertTrue(assertNotNull(next()).items.none { it is VaultViewItem.Action })
            binding.retire()
            button.onClick()
            assertEquals(1, requests)
            assertTrue(screen.copied.isEmpty())
            assertTrue(screen.errors.isEmpty())
        } finally {
            notices.cancel()
            screen.scope.cancel()
        }
    }

    @Test
    fun aSyncDoesNotClearRowsAndOnlyAChangedReadCanShowSuccess() = runTest {
        val first = NativeWaitingItem("a", "collection", "Bank", null, DSecret.Type.Login, true)
        val rows = listOf(
            first.copy(id = "b"),
            first.copy(id = "c", name = "A"),
            first,
            first.copy(id = "d", name = null, missingValues = false),
        )
        val data = MutableStateFlow(NativeWaitingList(DItemWaits.Waiting(4, false, true, false), rows))
        val sync = MutableStateFlow(NativeWaitingSync(false))
        var tries = 0
        var retries = 0
        val opened = mutableListOf<VaultViewRoute>()
        val states = nativeWaitingStates(
            "vault",
            data,
            sync,
            "Untitled",
            retry = { retries++ },
            onSyncNow = { tries++ },
            open = { opened += it },
        ).produceIn(backgroundScope)
        val list = assertIs<NativeWaitingState.Ready>(states.receive())
        assertEquals(listOf("c", "a", "b"), list.missing.map { it.id })
        assertEquals("Untitled", list.earlier.single().title)
        list.missing.first().onClick()
        val route = opened.single()
        assertEquals("c", route.itemId)
        assertEquals("vault", route.accountId)
        assertEquals("collection", route.expectedCollectionId)
        assertIs<RouteDescriptor.Unmapped>(route.descriptor)
        assertNotNull(list.onSyncNow).invoke()
        assertEquals(1, tries)
        sync.value = NativeWaitingSync(true)
        assertNull(assertIs<NativeWaitingState.Ready>(states.receive()).onSyncNow)
        sync.value = NativeWaitingSync(false, SyncFailureCause.RELAY_NETWORK)
        val failed = assertIs<NativeWaitingState.Ready>(states.receive())
        assertFalse(failed.afterSync)
        assertEquals(SyncFailureCause.RELAY_NETWORK, failed.failure)
        assertEquals(list.missing, failed.missing)
        assertNotNull(failed.onSyncNow)
        sync.value = NativeWaitingSync(true, SyncFailureCause.RELAY_NETWORK)
        assertNull(assertIs<NativeWaitingState.Ready>(states.receive()).onSyncNow)
        sync.value = NativeWaitingSync(false)
        val unchanged = assertIs<NativeWaitingState.Ready>(states.receive())
        assertTrue(unchanged.afterSync)
        assertEquals(list.missing, unchanged.missing)
        data.value = NativeWaitingList(DItemWaits.Unavailable)
        assertIs<NativeWaitingState.Failed>(states.receive()).retry()
        assertEquals(1, retries)
        data.value = NativeWaitingList(DItemWaits.Waiting(0, true, false, true))
        val unplaced = assertIs<NativeWaitingState.Ready>(states.receive())
        assertFalse(unplaced.afterSync)
        assertTrue(unplaced.unnamedOnly)
        assertTrue(unplaced.privateChanges)
        data.value = NativeWaitingList(DItemWaits.None)
        assertEquals(NativeWaitingState.Empty, states.receive())
        data.value = NativeWaitingList(DItemWaits.None, restricted = true)
        assertEquals(NativeWaitingState.Restricted, states.receive())
    }
}
