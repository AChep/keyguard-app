package com.artemchep.keyguard.common.usecase.impl

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DAppUpdate
import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.service.permission.Permission
import com.artemchep.keyguard.common.service.permission.PermissionService
import com.artemchep.keyguard.common.service.permission.PermissionState
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppUpdate
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetLocalNetworkAccessHint
import com.artemchep.keyguard.common.usecase.GetMetas
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.feature.send.failedSendsRoute
import com.artemchep.keyguard.test.createSend
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class GetSyncStatusImplTest {
    private val failedService = BitwardenService(
        error = BitwardenService.Error(
            code = 400,
            revisionDate = TEST_INSTANT,
        ),
    )

    @Test
    fun `sync all is available only if at least one account can be retried`() = runTest {
        val env = Env()
        env.accounts.value = listOf(createAccount(ACCOUNT_A, AccountType.BITWARDEN))
        val signedOut = DMeta.LastSyncResult.Failure(TEST_INSTANT, recovery = SyncRecovery.SIGN_IN)
        env.metas.value = listOf(DMeta(AccountId(ACCOUNT_A), lastSyncResult = signedOut))
        val status = env.collect(this)
        assertFalse(status().canSyncAll)
        env.accounts.value += createAccount(ACCOUNT_B, AccountType.BITWARDEN)
        assertTrue(status().canSyncAll)
        assertEquals(listOf(AccountId(ACCOUNT_B)), status().manualSyncAccountIds)
    }

    @Test
    fun `incompatible provider actions fall back to review`() = runTest {
        val env = Env()
        val id = AccountId(ACCOUNT_A)
        env.accounts.value = listOf(createAccount(ACCOUNT_A, AccountType.KEEPASS))
        env.metas.value = listOf(
            DMeta(id, lastSyncResult = DMeta.LastSyncResult.Failure(TEST_INSTANT, recovery = SyncRecovery.SIGN_IN)),
        )
        val status = env.collect(this)
        assertEquals(
            listOf(DSyncStatus.Issue.SyncFailed(id, reason = null, recovery = SyncRecovery.REVIEW)),
            status().issues,
        )
    }

    @Test
    fun `Send review matches the badge and excludes other accounts and edited Sends`() = runTest {
        val env = Env()
        val failed = createSend(accountId = ACCOUNT_A).copy(service = failedService, synced = false)
        val sends = listOf(
            failed,
            failed.copy(id = "edited", revisionDate = TEST_INSTANT + 1.seconds),
            failed.copy(id = "other", accountId = ACCOUNT_B),
            createSend(id = "clean", accountId = ACCOUNT_A),
        )
        env.sends.value = sends
        val status = env.collect(this)
        assertEquals(
            listOf(
                DSyncStatus.Issue.FailedSends(AccountId(ACCOUNT_A), 1),
                DSyncStatus.Issue.FailedSends(AccountId(ACCOUNT_B), 1),
            ),
            status().issues,
        )
        val route = failedSendsRoute(ACCOUNT_A, "Sends")
        val predicate = requireNotNull(route.args.filter).prepare(sends)
        assertEquals(listOf(failed), sends.filter(predicate))
    }

    @Test
    fun `an account without problems is up to date`() = runTest {
        val env = Env()
        env.metas.value = listOf(DMeta(AccountId(ACCOUNT_A), lastSyncTimestamp = SYNCED_AT))

        val status = env.collect(this)

        assertEquals(DSyncStatus.State.UP_TO_DATE, status().state)
        assertEquals(SYNCED_AT, status().lastSyncTimestamp)
        assertEquals(emptyList(), status().issues)
        val account = status().accounts.first { it.id == AccountId(ACCOUNT_A) }
        assertEquals("User $ACCOUNT_A", account.title)
        assertEquals("vault.example.com", account.host)
        assertEquals(DSyncStatus.Account.Status.UP_TO_DATE, account.status)
    }

    @Test
    fun `a passive wait survives a sync and never counts as an upload or failure`() = runTest {
        val env = Env()
        env.accounts.value = listOf(
            createAccount(ACCOUNT_A, AccountType.NATIVE),
            createAccount(ACCOUNT_B, AccountType.KEEPASS),
        )
        env.waits.value = null
        val status = env.collect(this)
        assertEquals(DSyncStatus.State.CHECKING, status().state)
        env.waits.value = DItemWaits.Waiting(2, true, true, false)
        runCurrent()
        assertEquals(DSyncStatus.State.WAITING, status().state)
        assertEquals(1, status().waitingAccountCount)
        assertEquals(0, status().pendingCount)
        assertEquals(0, status().problemCount)
        assertEquals(DSyncStatus.Account.Status.WAITING, status().accounts.first().status)
        assertEquals(DSyncStatus.Account.Status.UP_TO_DATE, status().accounts.last().status)
        env.syncing.value = setOf(AccountId(ACCOUNT_A))
        runCurrent()
        assertEquals(DSyncStatus.State.SYNCING, status().state)
        env.syncing.value = emptySet()
        runCurrent()
        assertEquals(DSyncStatus.State.WAITING, status().state)
        env.waits.value = DItemWaits.Unavailable
        runCurrent()
        assertEquals(DSyncStatus.State.UNAVAILABLE, status().state)
        env.waits.value = DItemWaits.None
        runCurrent()
        assertEquals(DSyncStatus.State.UP_TO_DATE, status().state)
    }

    @Test
    fun `a native account does not move the last sync of the others`() = runTest {
        val env = Env()
        env.accounts.value = listOf(
            createAccount(ACCOUNT_A, AccountType.BITWARDEN),
            createAccount(ACCOUNT_B, AccountType.NATIVE),
        )
        env.metas.value = listOf(
            DMeta(AccountId(ACCOUNT_A), lastSyncTimestamp = SYNCED_AT),
            DMeta(AccountId(ACCOUNT_B), lastSyncTimestamp = SYNCED_AT + 5.hours),
        )
        env.presence(ACCOUNT_B).value = mapOf(PIXEL to NativePeerPresence(connected = true, lastMet = SYNCED_AT))

        val status = env.collect(this)

        assertEquals(SYNCED_AT, status().lastSyncTimestamp)
        // The others have a last sync, so the whole vault has it too.
        assertNull(status().exchange)
        assertEquals(listOf(SYNCED_AT, null), status().accounts.map { it.lastSyncTimestamp })
        assertEquals(listOf(null, DSyncStatus.Exchange.Connected), status().accounts.map { it.exchange })
        // Only a native account has other devices to ask for.
        assertEquals(listOf(ACCOUNT_B), env.presenceReads)
    }

    @Test
    fun `a vault with only native accounts says how it last exchanged`() = runTest {
        val env = Env()
        env.accounts.value = listOf(
            createAccount(ACCOUNT_A, AccountType.NATIVE),
            createAccount(ACCOUNT_B, AccountType.NATIVE),
        )
        env.metas.value = listOf(DMeta(AccountId(ACCOUNT_A), lastSyncTimestamp = SYNCED_AT))

        // The first status does not wait for the presence, which waits for the vault's lock.
        val status = env.collect(this)
        fun exchange(): DSyncStatus.Exchange? {
            runCurrent()
            assertNull(status().lastSyncTimestamp)
            return status().exchange
        }
        assertEquals(DSyncStatus.Exchange.Unknown, exchange())
        assertEquals(List(2) { DSyncStatus.Exchange.Unknown }, status().accounts.map { it.exchange })

        // The other account can still have met a device.
        env.presence(ACCOUNT_A).value = emptyMap()
        assertEquals(DSyncStatus.Exchange.Unknown, exchange())
        env.presence(ACCOUNT_B).value = emptyMap()
        assertEquals(DSyncStatus.Exchange.Never, exchange())

        env.presence(ACCOUNT_A).value = mapOf(
            PIXEL to NativePeerPresence(connected = false, lastMet = SYNCED_AT),
            LAPTOP to NativePeerPresence(connected = false, lastMet = SYNCED_AT + 1.hours),
        )
        assertEquals(DSyncStatus.Exchange.Met(SYNCED_AT + 1.hours), exchange())
        env.presence(ACCOUNT_B).value = mapOf(
            PIXEL to NativePeerPresence(connected = false, lastMet = SYNCED_AT + 2.hours),
        )
        assertEquals(DSyncStatus.Exchange.Met(SYNCED_AT + 2.hours), exchange())

        env.presence(ACCOUNT_A).value = mapOf(PIXEL to NativePeerPresence(connected = true, lastMet = SYNCED_AT))
        assertEquals(DSyncStatus.Exchange.Connected, exchange())
    }

    @Test
    fun `a change of the accounts does not ask for their devices again`() = runTest {
        val env = Env()
        env.accounts.value = listOf(createAccount(ACCOUNT_A, AccountType.NATIVE))
        val status = env.collect(this)
        env.presence(ACCOUNT_A).value = mapOf(PIXEL to NativePeerPresence(connected = false, lastMet = SYNCED_AT))

        env.syncing.value = setOf(AccountId(ACCOUNT_A))
        runCurrent()
        env.metas.value = listOf(DMeta(AccountId(ACCOUNT_A), lastSyncTimestamp = SYNCED_AT))
        env.accounts.value = env.accounts.value.map { it.copy(username = "renamed@example.com") }
        env.ciphers.value = listOf(createSecret("1", accountId = ACCOUNT_A, synced = false))
        runCurrent()
        env.accounts.value += createAccount(ACCOUNT_B, AccountType.BITWARDEN)
        runCurrent()

        assertEquals(listOf(DSyncStatus.Exchange.Met(SYNCED_AT), null), status().accounts.map { it.exchange })
        assertEquals(listOf(ACCOUNT_A), env.presenceReads)
    }

    @Test
    fun deviceWarningsClearWithoutCountingAsUploadsOrFailures() = runTest {
        val env = Env()
        env.accounts.value = listOf(
            createAccount(ACCOUNT_A, AccountType.BITWARDEN),
            createAccount(ACCOUNT_B, AccountType.NATIVE),
        )
        env.affected.value = 2
        val status = env.collect(this)
        runCurrent()
        assertEquals(DSyncStatus.State.DEVICE_ATTENTION, status().state)
        assertEquals(2, status().affectedDeviceCount)
        assertEquals(0, status().pendingCount)
        assertEquals(0, status().problemCount)
        assertEquals(DSyncStatus.Account.Status.UP_TO_DATE, status().accounts.first().status)
        assertEquals(DSyncStatus.Account.Status.DEVICE_ATTENTION, status().accounts.last().status)

        env.syncing.value = setOf(AccountId(ACCOUNT_B))
        runCurrent()
        assertEquals(DSyncStatus.State.SYNCING, status().state)
        env.syncing.value = emptySet()
        env.waits.value = DItemWaits.Waiting(1, true, false, false)
        runCurrent()
        assertEquals(DSyncStatus.State.WAITING, status().state)
        env.waits.value = DItemWaits.None
        env.affected.value = null
        runCurrent()
        assertEquals(DSyncStatus.State.UNAVAILABLE, status().state)
        env.affected.value = 0
        runCurrent()
        assertEquals(DSyncStatus.State.UP_TO_DATE, status().state)
    }

    @Test
    fun `a native account that cannot be read does not stop the status`() = runTest {
        val env = Env()
        env.accounts.value = listOf(
            createAccount(ACCOUNT_A, AccountType.BITWARDEN),
            createAccount(ACCOUNT_B, AccountType.NATIVE),
        )
        env.brokenPresences += ACCOUNT_B
        env.metas.value = listOf(DMeta(AccountId(ACCOUNT_A), lastSyncTimestamp = SYNCED_AT))
        val status = env.collect(this)
        assertEquals(listOf(null, DSyncStatus.Exchange.Unknown), status().accounts.map { it.exchange })

        env.metas.value = listOf(DMeta(AccountId(ACCOUNT_A), lastSyncTimestamp = SYNCED_AT + 1.hours))
        runCurrent()
        assertEquals(SYNCED_AT + 1.hours, status().lastSyncTimestamp)
    }

    @Test
    fun `each problem is one issue so the badge matches the list`() = runTest {
        val env = Env()
        env.ciphers.value = listOf(
            createSecret("1", accountId = ACCOUNT_A, service = failedService),
            createSecret("2", accountId = ACCOUNT_A, service = failedService),
            createSecret("3", accountId = ACCOUNT_A, service = failedService),
        )
        env.metas.value = listOf(
            DMeta(
                accountId = AccountId(ACCOUNT_B),
                lastSyncResult = DMeta.LastSyncResult.Failure(
                    timestamp = TEST_INSTANT,
                    recovery = SyncRecovery.SIGN_IN,
                ),
            ),
        )

        val status = env.collect(this)

        assertEquals(DSyncStatus.State.FAILED, status().state)
        assertEquals(2, status().problemCount)
        assertEquals(
            listOf(DSyncStatus.Account.Status.FAILED, DSyncStatus.Account.Status.SIGNED_OUT),
            status().accounts.map { it.status },
        )
        assertEquals(
            listOf(
                DSyncStatus.Issue.FailedItems(AccountId(ACCOUNT_A), count = 3),
                DSyncStatus.Issue.SignIn(AccountId(ACCOUNT_B)),
            ),
            status().issues,
        )
    }

    @Test
    fun `file access failures preserve the recovery action without requiring sign in`() = runTest {
        val env = Env()
        val id = AccountId(ACCOUNT_A)
        env.accounts.value = listOf(createAccount(ACCOUNT_A, AccountType.KEEPASS))
        env.metas.value = listOf(
            DMeta(
                accountId = id,
                lastSyncResult = DMeta.LastSyncResult.Failure(
                    timestamp = TEST_INSTANT,
                    recovery = SyncRecovery.RESTORE_DATABASE_ACCESS,
                ),
            ),
        )
        val status = env.collect(this)
        assertEquals(
            listOf(DSyncStatus.Issue.SyncFailed(id, reason = null, recovery = SyncRecovery.RESTORE_DATABASE_ACCESS)),
            status().issues,
        )
    }

    @Test
    fun `a running sync hides the old failure but not the sign in`() = runTest {
        val env = Env()
        env.metas.value = listOf(
            DMeta(
                accountId = AccountId(ACCOUNT_A),
                lastSyncResult = DMeta.LastSyncResult.Failure(timestamp = TEST_INSTANT, reason = "timeout"),
            ),
            DMeta(
                accountId = AccountId(ACCOUNT_B),
                lastSyncResult = DMeta.LastSyncResult.Failure(
                    timestamp = TEST_INSTANT,
                    recovery = SyncRecovery.SIGN_IN,
                ),
            ),
        )

        val status = env.collect(this)
        assertEquals(
            listOf(
                DSyncStatus.Issue.SyncFailed(AccountId(ACCOUNT_A), reason = "timeout"),
                DSyncStatus.Issue.SignIn(AccountId(ACCOUNT_B)),
            ),
            status().issues,
        )

        env.syncing.value = setOf(AccountId(ACCOUNT_A), AccountId(ACCOUNT_B))
        runCurrent()
        assertEquals(DSyncStatus.State.SYNCING, status().state)
        assertEquals(listOf<DSyncStatus.Issue>(DSyncStatus.Issue.SignIn(AccountId(ACCOUNT_B))), status().issues)
    }

    @Test
    fun `changes that wait for upload count as syncing`() = runTest {
        val env = Env()
        env.ciphers.value = listOf(
            createSecret("1", accountId = ACCOUNT_A, synced = false),
            createSecret("2", accountId = ACCOUNT_B, synced = false),
        )
        env.folders.value = listOf(folder("f", accountId = ACCOUNT_A, synced = false))

        val status = env.collect(this)

        assertEquals(DSyncStatus.State.SYNCING, status().state)
        assertEquals(3, status().pendingCount)
        assertEquals(listOf(2, 1), status().accounts.map { it.pendingCount })
    }

    @Test
    fun `a running sync counts the uploaded changes`() = runTest {
        val env = Env()
        fun pending(count: Int) = List(count) {
            createSecret("$it", accountId = ACCOUNT_A, synced = false)
        }
        env.ciphers.value = pending(4)

        val status = env.collect(this)
        // Changes that wait for a sync are not being uploaded yet.
        assertEquals(null, status().uploadProgress)

        env.syncing.value = setOf(AccountId(ACCOUNT_A))
        runCurrent()
        assertEquals(0f, status().uploadProgress)

        env.ciphers.value = pending(1)
        runCurrent()
        assertEquals(4, status().pendingTotal)
        assertEquals(0.75f, status().uploadProgress)

        env.ciphers.value = pending(0)
        runCurrent()
        assertEquals(1f, status().uploadProgress)

        env.syncing.value = emptySet()
        runCurrent()
        assertEquals(null, status().uploadProgress)
        assertEquals(0, status().pendingTotal)
    }

    @Test
    fun `permission hints follow grants and the local network hint`() = runTest {
        val env = Env()
        env.localNetwork.value = declined(Permission.LOCAL_NETWORK)
        env.notifications.value = declined(Permission.POST_NOTIFICATIONS)

        val status = env.collect(this)
        fun permissions() = status().issues
            .filterIsInstance<DSyncStatus.Issue.Permission>()
            .map { it.state.permission }

        assertEquals(listOf(Permission.LOCAL_NETWORK, Permission.POST_NOTIFICATIONS), permissions())
        assertEquals(0, status().problemCount)
        assertEquals(DSyncStatus.State.UP_TO_DATE, status().state)

        env.localNetwork.value = PermissionState.Granted
        runCurrent()
        assertEquals(listOf(Permission.POST_NOTIFICATIONS), permissions())

        env.localNetwork.value = declined(Permission.LOCAL_NETWORK)
        env.showLocalNetworkHint.value = false
        runCurrent()
        assertEquals(listOf(Permission.POST_NOTIFICATIONS), permissions())
    }

    @Test
    fun `an app update is a suggestion`() = runTest {
        val env = Env()
        env.localNetwork.value = declined(Permission.LOCAL_NETWORK)
        val update = DAppUpdate(version = "3.8.2", url = null, eligibleTag = "r20261116")
        env.appUpdate.value = update

        val status = env.collect(this)

        // The update comes after the permission hints.
        val issue = status().issues.last()
        assertEquals(DSyncStatus.Issue.AppUpdate(update), issue)
        assertEquals(0, status().problemCount)
        assertEquals(DSyncStatus.State.UP_TO_DATE, status().state)

        env.appUpdate.value = null
        runCurrent()
        assertEquals(emptyList<DSyncStatus.Issue>(), status().issues.filterIsInstance<DSyncStatus.Issue.AppUpdate>())
    }

    private class Env {
        val accounts = MutableStateFlow(
            listOf(
                createAccount(ACCOUNT_A, AccountType.BITWARDEN),
                createAccount(ACCOUNT_B, AccountType.BITWARDEN),
            ),
        )
        val waits = MutableStateFlow<DItemWaits?>(DItemWaits.None)
        val profiles = MutableStateFlow(listOf(createProfile(ACCOUNT_A), createProfile(ACCOUNT_B)))
        val metas = MutableStateFlow<List<DMeta>>(emptyList())
        val ciphers = MutableStateFlow<List<DSecret>>(emptyList())
        val folders = MutableStateFlow<List<DFolder>>(emptyList())
        val sends = MutableStateFlow<List<DSend>>(emptyList())
        val syncing = MutableStateFlow<Set<AccountId>>(emptySet())
        val localNetwork = MutableStateFlow<PermissionState>(PermissionState.Granted)
        val notifications = MutableStateFlow<PermissionState>(PermissionState.Granted)
        val showLocalNetworkHint = MutableStateFlow(true)
        val appUpdate = MutableStateFlow<DAppUpdate?>(null)

        /** The accounts whose devices were asked for, once for each time. */
        val presenceReads = mutableListOf<String>()
        val affected = MutableStateFlow<Int?>(0)

        /** The accounts whose devices cannot be read. */
        val brokenPresences = mutableSetOf<String>()
        private val presences = mutableMapOf<String, MutableStateFlow<Map<Id, NativePeerPresence>?>>()

        /** How the account reaches its devices, `null` until it is read. */
        fun presence(accountId: String) = presences.getOrPut(accountId) { MutableStateFlow(null) }

        fun collect(scope: TestScope): () -> DSyncStatus {
            val getStatus = GetSyncStatusImpl(
                permissionService = object : PermissionService {
                    override fun getState(permission: Permission): Flow<PermissionState> = when (permission) {
                        Permission.LOCAL_NETWORK -> localNetwork
                        Permission.POST_NOTIFICATIONS -> notifications
                        else -> flowOf(PermissionState.Granted)
                    }
                },
                getAccounts = object : GetAccounts {
                    override fun invoke(): Flow<List<DAccount>> = accounts
                },
                getProfiles = object : GetProfiles {
                    override fun invoke(): Flow<List<DProfile>> = profiles
                },
                getMetas = object : GetMetas {
                    override fun invoke(): Flow<List<DMeta>> = metas
                },
                getCiphers = object : GetCiphers {
                    override fun invoke(): Flow<List<DSecret>> = ciphers
                },
                getFolders = object : GetFolders {
                    override fun invoke(): Flow<List<DFolder>> = folders
                },
                getSends = object : GetSends {
                    override fun invoke(): Flow<List<DSend>> = sends
                },
                syncSupervisor = object : SupervisorRead {
                    override fun get(): Flow<Map<AccountTask, Set<AccountId>>> =
                        syncing.map { mapOf(AccountTask.SYNC to it) }

                    override fun get(accountTask: AccountTask): Flow<Set<AccountId>> =
                        if (accountTask == AccountTask.SYNC) syncing else flowOf(emptySet())
                },
                getLocalNetworkAccessHint = object : GetLocalNetworkAccessHint {
                    override fun invoke(): Flow<Boolean> = showLocalNetworkHint
                },
                getAppUpdate = object : GetAppUpdate {
                    override fun invoke(): Flow<DAppUpdate?> = appUpdate
                },
                itemWaits = { waits.filterNotNull() },
                affectedDevices = { affected },
                presence = { accountId ->
                    presence(accountId)
                        .filterNotNull()
                        .onStart {
                            presenceReads += accountId
                            check(accountId !in brokenPresences)
                        }
                },
            )
            var status: DSyncStatus? = null
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                getStatus().collect { status = it }
            }
            scope.runCurrent()
            return { assertNotNull(status) }
        }
    }

    private fun folder(
        id: String,
        accountId: String,
        synced: Boolean,
    ) = DFolder(
        id = id,
        accountId = accountId,
        revisionDate = TEST_INSTANT,
        service = BitwardenService(),
        deleted = false,
        synced = synced,
        name = id,
    )

    private fun declined(permission: Permission) = PermissionState.Declined(
        permission = permission,
        ask = {},
        openSettings = {},
    )

    private companion object {
        const val ACCOUNT_A = "account-a"
        const val ACCOUNT_B = "account-b"
        val PIXEL = Id.of(byteArrayOf(1))
        val LAPTOP = Id.of(byteArrayOf(2))
        val SYNCED_AT: Instant = Instant.parse("2024-01-02T00:00:00Z")
    }
}
