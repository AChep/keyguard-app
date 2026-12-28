package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.provider.bitwarden.usecase.internal.VerifiedLogin
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.MissingTrustedProfileException
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.SignInConflictException
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.UntrustedProfileException
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.ServerHeader
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestMarkBackupAsDirty
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestServer
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createFullSyncFixture
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.VerifyBitwardenLogin
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.SaveBitwardenAccountImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.util.getAndUpdateUserToken
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.KotlinxSerializationConverter
import io.ktor.http.ContentType
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class AccountClientCertificateTest {
    @Test
    fun `cancellation returning from the vault after commit still queues verification`() = runTest {
        val fixture = AccountRecoveryFixture()
        val job = Job()
        val manager = object : VaultDatabaseManager by fixture.manager {
            override fun <T> mutate(tag: String, block: suspend (Database) -> T) = ioEffect {
                val result = block(fixture.database)
                job.cancel()
                currentCoroutineContext().ensureActive()
                result
            }
        }
        val id = AccountId(fixture.initial.id)
        launch(job) {
            manager.commitAccountRepair("Test", id, fixture.queue, UploadTestMarkBackupAsDirty) {
                it.accountQueries.insert(accountId = id.id, data = fixture.initial.copy(token = null))
            }
        }.join()
        assertNull(fixture.current().token)
        assertEquals(listOf(id), fixture.queued)
    }

    @Test
    fun `certificate editor cannot apply a selection to a changed server`() = runTest {
        val fixture = AccountRecoveryFixture()
        val changed = fixture.initial.copy(env = fixture.initial.env.copy(apiUrl = "https://other.example.com"))
        fixture.database.accountQueries.insert(accountId = changed.id, data = changed)
        assertFailsWith<AccountCertificateConflictException> { fixture.save(fixture.first, fixture.second) }
        assertEquals(changed, fixture.current())
    }

    @Test
    fun `failed verification scheduling preserves the certificate and sync failure`() = runTest {
        val fixture = AccountRecoveryFixture()
        val id = fixture.initial.id
        val meta = BitwardenMeta(
            accountId = id,
            lastServerRevisionDate = "before",
            lastSyncResult = BitwardenMeta.LastSyncResult.Failure(Instant.fromEpochSeconds(1)),
        )
        fixture.database.metaQueries.insert(accountId = id, data = meta)
        fixture.failQueue = true
        assertEquals(false, fixture.save(fixture.first, fixture.second))
        assertEquals(listOf(AccountId(id)), fixture.queued)
        assertEquals(fixture.second, fixture.current().env.mutualTls)
        val updated = fixture.database.metaQueries.getByAccountId(id).executeAsOne().data_
        assertEquals(meta.copy(lastServerRevisionDate = null), updated)
    }

    @Test
    fun `offline replacement and removal preserve all other account fields and isolate accounts`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.database.accountQueries.insert(accountId = "another", data = fixture.initial.copy(id = "another"))
        fixture.save(fixture.first, fixture.second)
        assertEquals(
            fixture.initial.copy(env = fixture.initial.env.copy(mutualTls = fixture.second)), fixture.current(),
        )
        val other = fixture.database.accountQueries.getByAccountId("another").executeAsOne().data_ as BitwardenToken
        assertEquals(fixture.first, other.env.mutualTls)
        fixture.save(fixture.second, null)
        assertEquals(fixture.initial.copy(env = fixture.initial.env.copy(mutualTls = null)), fixture.current())
    }

    @Test
    fun `stale editor and removed accounts cannot be overwritten or recreated`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.save(fixture.first, fixture.second)
        assertFailsWith<AccountCertificateConflictException> { fixture.save(fixture.first, null) }
        assertEquals(fixture.second, fixture.current().env.mutualTls)
        fixture.database.accountQueries.deleteByAccountId(fixture.initial.id)
        assertFailsWith<AccountCertificateUnavailableException> { fixture.save(fixture.second, null) }
        assertNull(fixture.database.accountQueries.getByAccountId(fixture.initial.id).executeAsOneOrNull())
    }

    @Test
    fun `certificate changes reconnect only the affected notification worker`() = runTest {
        val fixture = AccountRecoveryFixture()
        val workers = mutableListOf<Job>()
        val controller = NotificationsImpl.ActiveAccountsController(backgroundScope) {
            Job().also(workers::add)
        }
        val other = fixture.initial.copy(id = "another")
        controller.reconcile(listOf(fixture.initial, other))
        val replacement = fixture.initial.copy(env = fixture.initial.env.copy(mutualTls = fixture.second))
        controller.reconcile(listOf(replacement, other))
        assertTrue(workers[0].isCancelled)
        assertFalse(workers[1].isCancelled)
        assertEquals(3, workers.size)
        controller.reconcile(listOf(replacement.copy(env = replacement.env.copy(mutualTls = null)), other))
        assertTrue(workers[2].isCancelled)
        assertFalse(workers[1].isCancelled)
        workers.forEach { it.cancel() }
    }
}

class AccountLoginPersistenceTest {
    @Test
    fun `stored accounts without a login generation decode and preserve later replacements`() {
        val original = AccountRecoveryFixture().initial
        val serializer = BitwardenToken.serializer()
        val legacy = Json.encodeToString(serializer, original)
        assertFalse("loginGeneration" in legacy)
        assertEquals(0L, Json.decodeFromString(serializer, legacy).loginGeneration)
        val updated = original.copy(loginGeneration = 2)
        assertEquals(updated, Json.decodeFromString(serializer, Json.encodeToString(serializer, updated)))
    }

    @Test
    fun `new login succeeds even if notifying backups fails after commit`() = runTest {
        val fixture = AccountRecoveryFixture(object : MarkBackupAsDirty {
            override fun invoke() = ioEffect<Nothing> { error("Backup unavailable") }
        })
        val account = fixture.initial.copy(id = "new-account")
        assertEquals(AccountId(account.id), fixture.saveAccount(io(account), null).bind())
        assertEquals(account, fixture.database.accountQueries.getByAccountId(account.id).executeAsOne().data_)
    }

    @Test
    fun `a certificate changed before submitting the form reports a readable conflict`() = runTest {
        val fixture = AccountRecoveryFixture()
        val oldForm = fixture.initial
        fixture.save(fixture.first, fixture.second)
        assertFailsWith<SignInConflictException> { fixture.saveAccount(io(oldForm), oldForm.id).bind() }
        assertEquals(fixture.second, fixture.current().env.mutualTls)
        assertTrue(fixture.server.requests.isEmpty())
    }
}

class AccountReauthenticationTest {
    @Test
    fun `routine refresh cannot invalidate a verified login`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.trustProfile()
        val original = fixture.initial
        val candidate = original.copy(token = original.token!!.copy(accessToken = "new-login"))
        fixture.server.beforeResponse = {
            val refreshed = original.copy(token = original.token.copy(accessToken = "routine-refresh"))
            fixture.database.accountQueries.insert(accountId = original.id, data = refreshed)
        }
        fixture.saveAccount(io(candidate), original.id).bind()
        assertEquals(candidate.copy(loginGeneration = 1), fixture.current())
    }

    @Test
    fun `refresh preserves certificate changed during the HTTP request`() = runTest {
        val fixture = AccountRecoveryFixture()
        val refreshed = fixture.refresh { fixture.save(fixture.first, fixture.second) }
        assertEquals("refreshed", refreshed.token?.accessToken)
        assertEquals(fixture.second, refreshed.env.mutualTls)
        assertEquals(refreshed, fixture.current())
    }

    @Test
    fun `refresh preserves newer login credentials and never resurrects a removed account`() = runTest {
        val fixture = AccountRecoveryFixture()
        val newer = fixture.initial.copy(token = fixture.initial.token!!.copy(accessToken = "new-login"))
        val refreshed = fixture.refresh { fixture.database.accountQueries.insert(accountId = newer.id, data = newer) }
        assertEquals(newer, refreshed)
        fixture.database.accountQueries.insert(accountId = fixture.initial.id, data = fixture.initial)
        assertFailsWith<IllegalStateException> {
            fixture.refresh { fixture.database.accountQueries.deleteByAccountId(fixture.initial.id) }
        }
        assertNull(fixture.database.accountQueries.getByAccountId(fixture.initial.id).executeAsOneOrNull())
    }

    @Test
    fun `reauthentication saves credentials into latest environment and fails after account removal`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.trustProfile()
        val staleLogin = fixture.initial.copy(token = fixture.initial.token!!.copy(accessToken = "new-login"))
        fixture.saveAccount(ioEffect {
            fixture.save(fixture.first, fixture.second)
            staleLogin
        }, fixture.initial.id).bind()
        assertEquals(
            staleLogin.copy(env = fixture.initial.env.copy(mutualTls = fixture.second), loginGeneration = 1),
            fixture.current(),
        )
        fixture.database.accountQueries.deleteByAccountId(fixture.initial.id)
        assertFailsWith<IllegalStateException> { fixture.saveAccount(io(staleLogin), fixture.initial.id).bind() }
        assertNull(fixture.database.accountQueries.getByAccountId(fixture.initial.id).executeAsOneOrNull())
    }

    @Test
    fun `password login must verify the original identity keys and trust before replacing credentials`() = runTest {
        val fixture = AccountRecoveryFixture()
        val original = fixture.initial
        val candidate = original.copy(token = original.token!!.copy(accessToken = "new-login"))
        suspend fun save() = fixture.saveAccount(io(candidate), original.id).bind()

        assertFailsWith<MissingTrustedProfileException> { save() } // Legacy account without a trusted remote ID.
        fixture.trustProfile()
        val profile = fixture.full.profile
        fixture.server.profile = profile.copy(id = "another-profile")
        assertFailsWith<UntrustedProfileException> { save() }
        fixture.server.profile = profile.copy(securityStamp = "changed")
        assertFailsWith<UntrustedProfileException> { save() }
        fixture.server.profile = profile.copy(key = "unusable")
        assertFailsWith<Exception> { save() }
        fixture.server.profile = profile
        fixture.trustProfile(securityVersion = 2)
        assertFailsWith<UntrustedProfileException> { save() }
        assertEquals(original, fixture.current())

        fixture.server.requests.clear()
        val wrongHost = candidate.copy(env = candidate.env.copy(apiUrl = "https://different.example.com"))
        assertFailsWith<IllegalArgumentException> { fixture.saveAccount(io(wrongHost), original.id).bind() }
        assertTrue(fixture.server.requests.isEmpty())
        assertEquals(original, fixture.current())
    }

    @Test
    fun `only a fresh login with the trusted user key can rotate a stamp and advance the floor`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.trustProfile(securityVersion = 2)
        val account = fixture.initial
        val profiles = fixture.database.profileQueries
        val original = profiles.getByAccountId(account.id).executeAsOne().data_.copy(keyBase64 = "vault-key")
        fun login(key: String, fresh: Boolean, version: Long = 4) =
            VerifiedLogin(
                original.copy(securityStamp = "rotated", securityVersion = version, keyBase64 = key),
                fresh,
            )
        assertFailsWith<UntrustedProfileException> { login("other", true).requireMatches(account, original) }
        assertFailsWith<UntrustedProfileException> { login("vault-key", false).requireMatches(account, original) }
        val latest = login("vault-key", true).requireMatches(account, original)
        assertEquals("rotated", latest.securityStamp)
        assertEquals(4L, latest.securityVersion)
        assertFailsWith<UntrustedProfileException> { login("vault-key", true, 3).requireMatches(account, latest) }
        profiles.insert(accountId = account.id, profileId = latest.profileId, data = latest)
        fixture.manager.updateProfileField(original) { it.copy(name = "Edited") }
        assertEquals(latest.copy(name = "Edited"), profiles.getByAccountId(account.id).executeAsOne().data_)
    }

    @Test
    fun `failed queue after reauthentication does not undo the saved login`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.trustProfile()
        fixture.failQueue = true
        val candidate = fixture.initial.copy(token = fixture.initial.token!!.copy(accessToken = "fresh"))
        fixture.saveAccount(io(candidate), candidate.id).bind()
        assertEquals(candidate.copy(loginGeneration = 1), fixture.current())
        assertEquals(listOf(AccountId(candidate.id)), fixture.queued)
    }

    @Test
    fun `verified replacement resets the revision and clears the rejected login`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.trustProfile()
        val initial = fixture.initial
        val candidate = initial.copy(token = initial.token!!.copy(accessToken = "new-login"))
        val meta = BitwardenMeta(
            accountId = initial.id,
            lastServerRevisionDate = "before",
            lastSyncResult = BitwardenMeta.LastSyncResult.Failure(
                Instant.fromEpochSeconds(1),
                causeCode = "refresh_rejected",
            ),
        )
        fixture.database.metaQueries.insert(accountId = initial.id, data = meta)
        fixture.saveAccount(io(candidate), initial.id).bind()
        assertEquals(candidate.copy(loginGeneration = 1), fixture.current())
        assertEquals("new-login", fixture.server.requests.single().bearerToken())
        val updated = fixture.database.metaQueries.getByAccountId(initial.id).executeAsOne().data_
        assertEquals(meta.copy(lastServerRevisionDate = null, lastSyncResult = null), updated)
    }

    @Test
    fun `verified sign in can rotate the stamp with the same decoded user key`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.trustProfile()
        val account = fixture.initial
        val profiles = fixture.database.profileQueries
        val stored = profiles.getByAccountId(account.id).executeAsOne().data_
        val key = fixture.full.crypto.keyring.userKey.encoded
        val trusted = stored.copy(keyBase64 = Base64ServiceImpl().encodeToString(key))
        profiles.insert(accountId = account.id, profileId = trusted.profileId, data = trusted)
        fixture.server.profile = fixture.full.profile.copy(securityStamp = "rotated")
        val replacement = account.copy(token = requireNotNull(account.token).copy(accessToken = "fresh"))
        fixture.saveAccount(io(replacement), account.id).bind()
        assertEquals(replacement.copy(loginGeneration = 1), fixture.current())
        assertEquals("rotated", profiles.getByAccountId(account.id).executeAsOne().data_.securityStamp)
    }

    @Test
    fun `late verification cannot replace a newer login`() = runTest {
        val fixture = AccountRecoveryFixture()
        fixture.trustProfile()
        val first = fixture.initial
        val newer = first.copy(token = first.token!!.copy(accessToken = "newer-login"), loginGeneration = 1)
        fixture.server.beforeResponse = {
            fixture.database.accountQueries.insert(accountId = first.id, data = newer)
        }
        assertFailsWith<IllegalStateException> { fixture.saveAccount(io(first), first.id).bind() }
        assertEquals(newer, fixture.current())
    }
}

private class AccountRecoveryFixture(
    backup: MarkBackupAsDirty = UploadTestMarkBackupAsDirty,
) {
    val first = ServerEnv.MutualTls.ImportedPkcs12("first")
    val second = ServerEnv.MutualTls.ImportedPkcs12("second")
    val server = UploadTestServer()
    val full = createFullSyncFixture(server).also { server.profile = it.profile }
    val database = full.database
    val manager = UploadTestVaultDatabaseManager(database)
    val initial = (database.accountQueries.get().executeAsOne().data_ as BitwardenToken).copy(
        env = BitwardenToken.Environment.of(ServerEnv(
            baseUrl = "https://vault.example.com",
            apiUrl = "https://api.example.com",
            headers = listOf(ServerHeader("X-Access", "header")),
            mutualTls = first,
        )),
        token = BitwardenToken.Token("refresh", "old", Instant.fromEpochSeconds(0)),
    ).also { database.accountQueries.insert(accountId = it.id, data = it) }
    val queued = mutableListOf<AccountId>()
    var failQueue = false
    val queue = object : QueueSyncById {
        override fun invoke(accountId: AccountId) = ioEffect {
            queued += accountId
            check(!failQueue)
        }
    }
    private val scope = object : WindowCoroutineScope {
        override val coroutineContext = Job().apply { cancel() }
    }
    val save = PutAccountMutualTls(manager, UploadTestMarkBackupAsDirty, queue)
    val saveAccount = SaveBitwardenAccountImpl(
        getPurchased = object : GetPurchased { override fun invoke() = flowOf(Premium.INCLUDED) },
        getAccounts = object : GetAccounts {
            override fun invoke() = flowOf(emptyList<com.artemchep.keyguard.common.model.DAccount>())
        },
        queueSyncById = queue,
        windowCoroutineScope = scope,
        logRepository = LogRepositoryBridge(emptyList()),
        db = manager,
        markBackupAsDirty = backup,
        verifyLogin = VerifyBitwardenLogin(
            BitwardenHttpClientProvider { server.client }, full.cipherEncryptor, full.base64Service,
        ),
    )
    fun trustProfile(securityVersion: Long? = null) {
        val profile = BitwardenProfile(
            accountId = initial.id,
            profileId = full.profile.id,
            name = "Test",
            email = initial.user.email,
            keyBase64 = "",
            privateKeyBase64 = "",
            masterPasswordHint = null,
            securityStamp = full.profile.securityStamp,
            securityVersion = securityVersion,
        )
        database.profileQueries.insert(
            accountId = initial.id,
            profileId = profile.profileId,
            data = profile,
        )
    }

    fun current() = database.accountQueries.getByAccountId(initial.id).executeAsOne().data_ as BitwardenToken
    suspend fun save(expected: ServerEnv.MutualTls?, replacement: ServerEnv.MutualTls?) =
        save(AccountId(initial.id), initial.env.copy(mutualTls = expected), replacement).bind()

    suspend fun refresh(duringRequest: suspend () -> Unit): BitwardenToken {
        val client = HttpClient(MockEngine {
            duringRequest()
            respond(
                """{"access_token":"refreshed","refresh_token":"new-refresh",
                    "token_type":"Bearer","expires_in":3600}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }) {
            install(ContentNegotiation) {
                register(ContentType.Application.Json, KotlinxSerializationConverter(Json))
            }
        }
        return try { getAndUpdateUserToken(Base64ServiceImpl(), client, Json, manager, initial) }
        finally { client.close() }
    }
}
