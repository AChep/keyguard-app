package com.artemchep.keyguard.feature.auth

import arrow.core.right
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.DOrganization
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.usecase.PutAccountMasterPasswordHintById
import com.artemchep.keyguard.common.usecase.PutAccountNameById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.feature.auth.AccountViewState.Content.Data
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactoryDefault
import com.artemchep.keyguard.feature.auth.keyguard.keyguardTestProxy
import com.artemchep.keyguard.feature.auth.nativeaccount.fingerprints
import com.artemchep.keyguard.feature.auth.nativeaccount.kit
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.colorpicker.ColorPickerResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.detail.DetailAvatars
import com.artemchep.keyguard.feature.favicon.GravatarUrl
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.content.unusedService
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopyDiscard
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.syncStatus
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createNativeAccountToken
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AccountDetailProducerTest {
    @Test
    fun slowLookupsDoNotBlockContentOrRestartOnUnrelatedUpdates() = withAccount {
        val state = producer().data().stateIn(scope)
        val first = state.value
        val avatar = assertNotNull(first.value(AccountItemIds.EMAIL).avatar)
        assertEquals(0, avatarCalls)
        assertNull(avatar.value)
        assertTrue(first.items.none { it.id == "fingerprint" })
        avatar.launchIn(scope)
        avatarStarted.await()
        fingerprintStarted.await()
        release.complete(Unit)
        avatar.filterNotNull().first()
        val ready = state.first { it.has("fingerprint") && it.has(AccountItemIds.STORAGE) }
        val email = ready.value(AccountItemIds.EMAIL)
        val hint = ready.value("master_password_hint")
        val folders = ready.row(AccountItemIds.FOLDERS)
        ciphers.value += createSecret("second")
        val changed = state.first { it.count() == 2 }
        assertSame(ready.actions, changed.actions)
        assertSame(folders, changed.row(AccountItemIds.FOLDERS))
        assertSame(email, changed.value(AccountItemIds.EMAIL))
        assertSame(hint, changed.value("master_password_hint"))
        assertSame(ready.version, changed.version)
        sync.value = setOf(id)
        val busy = state.first { it.sync?.status == AccountSyncState.Status.Syncing }
        assertSame(changed.items, busy.items)
        assertNull(busy.action("account.sync").onClick)
        assertNull(busy.action("account.signOut").onClick)
        profiles.value = listOf(profile.copy(name = "Renamed"))
        val renamed = state.first { it.accountName?.value == "Renamed" }
        assertSame(ready.version, renamed.version)
        assertSame(email, renamed.value(AccountItemIds.EMAIL))
        assertSame(hint, renamed.value("master_password_hint"))
        profiles.value = listOf(profile.copy(emailVerified = false, twoFactorEnabled = true))
        val verified = state.first { it.value(AccountItemIds.EMAIL).badge2.size == 2 }
        assertSame(avatar, verified.value(AccountItemIds.EMAIL).avatar)
        assertSame(hint, verified.value("master_password_hint"))
        assertEquals(1, avatarCalls)
        assertEquals(1, fingerprintCalls)
        assertEquals(1, profiles.subscriptionCount.value)
        assertEquals(1, metas.subscriptionCount.value)
        gravatarEnabled.value = false
        avatar.first { it == null }
        assertSame(verified, state.value)
        assertEquals(1, avatarCalls)
    }

    @Test
    fun aFailedSyncUpdatesTheStatusRowsAndMenuTogether() = withAccount {
        release.complete(Unit)
        val changes = mutableListOf<Data>()
        val state = producer().data().onEach { changes.add(it) }.stateIn(scope)
        val ready = state.first { it.has("fingerprint") && it.has(AccountItemIds.STORAGE) }
        changes.clear()
        profiles.value += createProfile("another")
        val failure = DMeta.LastSyncResult.Failure(TEST_INSTANT, recovery = SyncRecovery.SIGN_IN)
        metas.value = listOf(DMeta(id, TEST_INSTANT, failure))
        val failed = state.first { it.sync?.status == AccountSyncState.Status.SignIn }
        assertEquals(listOf(failed), changes)
        assertTrue(failed.has(AccountItemIds.ERROR))
        assertTrue(failed.has(AccountItemIds.SYNC_TIMESTAMP))
        assertSame(ready.row(AccountItemIds.FOLDERS), failed.row(AccountItemIds.FOLDERS))
        assertSame(ready.value("master_password_hint"), failed.value("master_password_hint"))
        assertNotNull(failed.primaryAction)
        assertSame(failed.primaryAction, failed.sync?.repair)
        assertNull(failed.action("account.sync").onClick)
        assertNull(failed.sync?.onSync)
        metas.value = listOf(DMeta(id, TEST_INSTANT, DMeta.LastSyncResult.Success))
        val recovered = state.first { it.sync?.status == AccountSyncState.Status.Synced }
        assertFalse(recovered.has(AccountItemIds.ERROR))
        assertNull(recovered.primaryAction)
        assertNotNull(recovered.action("account.sync").onClick)
        assertEquals(2, changes.size)
    }

    @Test
    fun nameAndHintUseTheSameEditorButKeepSeparateWritesAndExpireWithTheAccount() = withAccount {
        val data = producer().data().first()
        val hintEdit = data.value("master_password_hint").dropdown.filterIsInstance<FlatItemAction>()
            .single { it.id == "account.masterPasswordHint.edit" }

        suspend fun edit(
            action: FlatItemAction,
            initial: String,
            value: String,
        ): () -> Unit {
            navigation.intents.clear()
            assertNotNull(action.onClick).invoke()
            yield()
            val intent = assertIs<NavigationIntent.NavigateToRoute>(navigation.intents.single())

            @Suppress("UNCHECKED_CAST")
            val result = intent.route as RouteResultReceiver<ConfirmationResult>
            val route = assertIs<ConfirmationRoute>(result.innerRoute)
            val field = assertIs<ConfirmationRoute.Args.Item.StringItem>(route.args.items.single())
            assertEquals(initial, field.value)
            assertTrue(field.canBeEmpty)
            return { result.resultTransmitter(ConfirmationResult.Confirm(mapOf(field.key to value))) }
        }

        val rename = edit(data.action("account.name.edit"), profile.name, "Updated")
        rename()
        val clearHint = edit(hintEdit, profile.masterPasswordHint.orEmpty(), "")
        clearHint()
        val stale = edit(hintEdit, profile.masterPasswordHint.orEmpty(), "stale")
        profiles.value = listOf(profile.copy(masterPasswordHint = "changed"))
        assertNotNull(data.version).active.first { !it }
        stale()
        yield()
        assertEquals(listOf(mapOf(id to "Updated")), names)
        assertEquals(listOf(mapOf<AccountId, String?>(id to "")), hints)
    }

    @Test
    fun aCoveredScreenRevokesPendingEditsAndRestartsWithTheNewProfile() = withAccount {
        val content = producer()
        val initial = content.data().first()
        val version = assertNotNull(initial.version)
        ciphers.subscriptionCount.first { it == 0 }
        assertTrue(version.isCurrent)
        assertNotNull(initial.action("account.name.editColor").onClick).invoke()
        val intent = assertIs<NavigationIntent.NavigateToRoute>(navigation.intents.single())

        @Suppress("UNCHECKED_CAST")
        val result = intent.route as RouteResultReceiver<ColorPickerResult>
        profiles.value = listOf(profile.copy(masterPasswordHint = "changed"))
        version.active.first { !it }
        result.resultTransmitter(ColorPickerResult.Confirm(profile.accentColor.light))
        assertEquals(0, colorWrites)
        initial.onOpenWebVault?.invoke()
        assertEquals(1, navigation.intents.size)
        val next = content.data().first()
        assertEquals("changed", next.value("master_password_hint").value)
        assertTrue(assertNotNull(next.version).isCurrent)
        assertFalse(version.isCurrent)
        assertEquals(0, ciphers.subscriptionCount.first { it == 0 })
    }

    @Test
    fun signInCanReturnWhileTheLoginBindingIsBeingReplaced() = withAccount {
        val (state, login) = requestSignIn()
        val previous = state.value
        // Reproduce the interval between revocation and publication of the replacement.
        assertNotNull(previous.version).retire()
        login.resultTransmitter(Unit)
        assertEquals(NavigationIntent.PopById("account"), navigation.intents.last())
        previous.onOpenWebVault?.invoke()
        assertEquals(2, navigation.intents.size)
    }

    private suspend fun Fixture.requestSignIn(): Pair<StateFlow<Data>, RouteResultReceiver<Unit>> {
        val failure = DMeta.LastSyncResult.Failure(TEST_INSTANT, recovery = SyncRecovery.SIGN_IN)
        metas.value = listOf(DMeta(id, TEST_INSTANT, failure))
        val state = producer().data().stateIn(scope)
        val initial = state.value
        assertNotNull(initial.primaryAction?.onClick).invoke()
        val intent = assertIs<NavigationIntent.NavigateToRoute>(navigation.intents.single())

        @Suppress("UNCHECKED_CAST")
        val login = intent.route as RouteResultReceiver<Unit>
        return state to login
    }

    @Test
    fun signInCanReturnToItsAccountAfterTheLoginHasBeenReplaced() = withAccount {
        val (state, login) = requestSignIn()
        val initial = state.value
        val token = database.accountQueries.getByAccountId(id.id).executeAsOne().data_ as BitwardenToken
        database.accountQueries.insert(accountId = id.id, data = token.copy(loginGeneration = 1))
        state.first { it.version !== initial.version }
        login.resultTransmitter(Unit)
        assertEquals(NavigationIntent.PopById("account"), navigation.intents.last())
        initial.onOpenWebVault?.invoke()
        assertEquals(2, navigation.intents.size)
    }

    @Test
    fun changingLoginOrRemovingAnAccountInvalidatesExistingActionsWhileCovered() = withAccount {
        val content = producer()
        val first = content.data().first()
        val token = database.accountQueries.getByAccountId(id.id).executeAsOne().data_ as BitwardenToken
        database.accountQueries.insert(accountId = id.id, data = token.copy(loginGeneration = 1))
        assertNotNull(first.version).active.first { !it }
        val second = content.data().first()
        database.accountQueries.deleteByAccountId(id.id)
        assertNotNull(second.version).active.first { !it }
        val missing = content.first { it.content == AccountViewState.Content.NotFound }
        assertEquals(AccountViewState.Content.NotFound, missing.content)
        val navigationCount = navigation.intents.size
        second.onOpenWebVault?.invoke()
        assertEquals(navigationCount, navigation.intents.size)
        assertEquals(0, ciphers.subscriptionCount.value)
    }

    @Test
    fun aProviderChangeUsesOnlyThatProvidersRowsAndActions() = withAccount {
        profiles.value = emptyList()
        val storage = FileLocation.Local("file:///vault.kdbx", displayName = "vault.kdbx")
        val token = KeePassToken(
            id = id.id,
            key = KeePassToken.Key(""),
            database = KeePassToken.Database("vault.kdbx", storage),
        )
        database.accountQueries.insert(accountId = id.id, data = token)
        val state = producer().data().stateIn(scope)
        val file = state.first { it.has(AccountItemIds.STORAGE) }
        assertEquals(AccountType.KEEPASS, file.data.type)
        assertNotNull(file.onOpenLocalVault)
        assertNull(file.onOpenWebVault)
        assertFalse(file.has(AccountItemIds.SENDS))
        assertFalse(file.has(AccountItemIds.AUTH_REQUESTS))
        assertFalse(file.has(AccountItemIds.EMAIL))
        assertTrue(file.has(AccountItemIds.FOLDERS))
        database.accountQueries.insert(accountId = id.id, data = createNativeAccountToken(id.id))
        val native = state.first { it.data.type == AccountType.NATIVE }
        assertFalse(assertNotNull(file.version).isCurrent)
        assertNull(native.onOpenLocalVault)
        assertNull(native.sync)
        assertFalse(native.has(AccountItemIds.STORAGE))
        assertFalse(native.has(AccountItemIds.COLLECTIONS))
        assertEquals(1, native.count())
        assertEquals(0, fingerprintCalls)
    }

    @Test
    fun nativeDetailsReleaseVisibleObservationsAndReadFreshRowsOnReturn() = withAccount {
        val device = showingDevice()
        try {
            profiles.value = emptyList()
            ciphers.value = listOf(createSecret("first", accountId = device.accountId))
            val content = producer(device).data()
            val first = content.first { it.nativeHero != null && it.has(AccountItemIds.NATIVE_STORAGE) }
            assertTrue(first.has(AccountItemIds.NATIVE_DEVICES))
            assertTrue(first.has("native_fingerprint"))
            assertFalse(first.has(AccountItemIds.STORAGE))
            assertNull(first.sync)
            assertEquals(1, first.count())
            assertEquals(0, linkedDevices.subscriptionCount.value)
            assertEquals(0, ciphers.subscriptionCount.value)
            ciphers.value += createSecret("second", accountId = device.accountId)
            val returned = content.first { it.nativeHero != null }
            assertSame(first.version, returned.version)
            assertEquals(2, returned.count())
            assertEquals(0, linkedDevices.subscriptionCount.value)
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            device.driver.close()
        }
    }

    private fun withAccount(block: suspend Fixture.() -> Unit) = runBlocking {
        withTimeout(15000L) {
            val scope = CoroutineScope(coroutineContext + Job(coroutineContext.job))
            try {
                Fixture(scope).block()
            } finally {
                scope.cancel()
            }
        }
    }

    private class Fixture(val scope: CoroutineScope) {
        val id = AccountId("account-id")
        val database = createUploadTestDatabase().apply { insertUploadTestAccount(id.id) }
        val profile = createProfile(id.id).copy(masterPasswordHintEnabled = true, masterPasswordHint = "example")
        val profiles = MutableStateFlow(listOf(profile))
        val ciphers = MutableStateFlow(listOf(createSecret("first")))
        val sync = MutableStateFlow(emptySet<AccountId>())
        val metas = MutableStateFlow(listOf(DMeta(id)))
        val navigation = RecordingNavigationController(scope)
        val linkedDevices = MutableStateFlow(false)
        val release = CompletableDeferred<Unit>()
        val gravatarEnabled = MutableStateFlow(true)
        val avatarStarted = CompletableDeferred<Unit>()
        val fingerprintStarted = CompletableDeferred<Unit>()
        var avatarCalls = 0
        var fingerprintCalls = 0
        var colorWrites = 0
        val names = mutableListOf<Map<AccountId, String>>()
        val hints = mutableListOf<Map<AccountId, String?>>()

        private val screen = newVaultListTestScope(
            "account",
            scope,
            scope,
            InMemoryScreenStateStore(),
            navigation,
            RecordingShowMessage(),
            RecordingClipboardService(),
        ).also { it.keepAliveFlow.launchIn(scope) }

        private val avatars = DetailAvatars(
            gravatarEnabled,
            answer(
                ioEffect {
                    avatarCalls++
                    avatarStarted.complete(Unit)
                    release.await()
                    GravatarUrl("https://example.org/avatar")
                },
            ),
        )

        private val fingerprintPhrase = flow {
            fingerprintCalls++
            fingerprintStarted.complete(Unit)
            release.await()
            emit("test phrase")
        }

        private fun SyncDevice.services() = AccountNativeServices(
            host = host(),
            people = peopleQuery(),
            kit = kit(),
            discard = NativeKeptCopyDiscard(manager, testNativeCrypto, clock, blobs),
            presence = NativeDevicePresence(manager, sessions),
            sync = syncStatus(),
            hasLinkedDevices = linkedDevices,
            fingerprints = fingerprints(),
            storage = NativeStorageUsage(manager),
            getCollections = answer(flowOf(emptyList<DCollection>())),
            getCiphers = answer(ciphers),
            dateFormatter = answer("date"),
        )

        suspend fun producer(device: SyncDevice? = null): Flow<AccountViewState> {
            val db = device?.manager ?: UploadTestVaultDatabaseManager(database)
            return screen.accountStateProducer(
                accountId = device?.accountId?.let(::AccountId) ?: id,
                native = device?.services(),
                queueSyncById = unusedService(),
                syncSupervisor = answer(sync),
                dateFormatter = answer("date"),
                removeAccountById = unusedService(),
                putAccountNameById = object : PutAccountNameById {
                    override fun invoke(request: Map<AccountId, String>) = ioEffect { names += request }
                },
                putAccountColorById = keyguardTestProxy { _, _ ->
                    colorWrites++
                    ioEffect { Unit }
                },
                putAccountMasterPasswordHintById = object : PutAccountMasterPasswordHintById {
                    override fun invoke(request: Map<AccountId, String?>) = ioEffect { hints += request }
                },
                putProfileHidden = unusedService(),
                getMetas = answer(metas),
                bitwardenLoginRouteFactory = BitwardenLoginRouteFactoryDefault,
                confirmationRouteFactory = ConfirmationRouteFactoryDefault,
                mutualTlsService = unusedService(),
                source = AccountDetailSource(db, answer(profiles), avatars, answer(fingerprintPhrase)),
                destinations = AccountDetailDestinations(
                    db = db,
                    getCiphers = answer(ciphers),
                    getSends = answer(flowOf(emptyList<DSend>())),
                    getFolders = answer(flowOf(emptyList<DFolder>())),
                    getCollections = answer(flowOf(emptyList<DCollection>())),
                    getOrganizations = answer(flowOf(emptyList<DOrganization>())),
                    getEquivalentDomains = answer(flowOf(emptyList<DEquivalentDomains>())),
                    getAuthRequests = answer(flowOf(emptyList<DAuthRequest>().right())),
                    vaultRoutes = unusedService(),
                    sendRoutes = unusedService(),
                    collectionsRoutes = unusedService(),
                    foldersRoutes = unusedService(),
                    organizationsRoutes = unusedService(),
                ),
                repairKeePass = RepairKeePassAccount(
                    db,
                    unusedService(),
                    unusedService(),
                    unusedService(),
                    unusedService(),
                    unusedService(),
                    unusedService(),
                    unusedService(),
                    unusedService(),
                ),
            )
        }

        private inline fun <reified T : Any> answer(result: Any): T = keyguardTestProxy { _, _ -> result }
    }
}

private fun Flow<AccountViewState>.data() = mapNotNull { it.content as? Data }

private fun Data.has(id: String) = items.any { it.id == id }

private fun Data.row(id: String) = items.single { it.id == id }

private fun Data.value(id: String) = assertIs<VaultViewItem.Value>(row(id))

private fun Data.count() = assertIs<VaultViewItem.Action>(row(AccountItemIds.CIPHERS)).counter

private fun Data.action(id: String) = actions.filterIsInstance<FlatItemAction>().single { it.id == id }
