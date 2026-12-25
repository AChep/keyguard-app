package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DAppLinkThisDevice
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.service.backup.BackupStatus
import com.artemchep.keyguard.common.usecase.AddNativeAccountParams
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.common.usecase.GetKeyguardNetworkSettings
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestMarkBackupAsDirty
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestUnusedFileService
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWrapPurpose
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.link.relayEndpoint
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementState
import com.artemchep.keyguard.provider.nativeaccount.usecase.AddNativeAccountImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * A new private account, made by [AddNativeAccountImpl] on a real database with the real
 * native library.
 */
class AddNativeAccountImplTest {
    private val crypto = testNativeCrypto
    private val wrapping = NativeKeyWrapping(NoNativeHardwareKey())

    @Test
    fun `a new account is made whole, and every table holds what it is made of`() = runTest(timeout = 5.minutes) {
        val fixture = Fixture()
        val accountId = fixture.useCase(AddNativeAccountParams(name = NAME, password = PASSWORD)).bind()
        val database = fixture.database

        // The account row, with its token.
        val row = database.accountQueries.getByAccountId(accountId.id).executeAsOne()
        val token = assertIs<NativeAccountToken>(row.data_)
        assertEquals(IMPLEMENTED_VERSION, token.format)
        assertEquals(token.account, token.person)
        val account = Id.parseHex(token.account)
        assertNotNull(token.kitCode)
        assertIs<NativeAccountToken.DeviceKeys.InVault>(token.deviceKeys)

        // The statements: genesis, the device's deviceAdd, the collection's create; each signature
        // checks from the stored bytes, and is recorded as checked.
        val rows = database.nativeStatementQueries.getByAccountId(accountId.id).executeAsList()
        assertEquals(setOf("genesis", "deviceAdd", "create"), rows.map { it.kind }.toSet())
        assertTrue(rows.all { it.state == NativeStatementState.HELD && it.personSigned == 1L })
        val read = rows.associate { it.kind to Statements(fixture.primitives).read(checkNotNull(it.bytes)).ok() }
        val genesis = read.getValue("genesis")
        val genesisFields = genesis.fields.kind as GenesisFields
        assertEquals(account, genesis.id)
        assertSignaturesCheck(fixture, read, genesisFields)
        assertEquals(1L, rows.single { it.kind == "deviceAdd" }.deviceSigned)
        assertEquals(token.device, read.getValue("deviceAdd").id.toString())

        val collection = read.getValue("create").id
        assertObjects(fixture, token, genesisFields, collection)
        assertRows(fixture, accountId, account, collection)
        assertWrappings(fixture, token, genesisFields)
    }

    /** The name record, the recovery box, the collection's key, the state, and the facts. */
    private fun assertObjects(
        fixture: Fixture,
        token: NativeAccountToken,
        genesisFields: GenesisFields,
        collection: Id,
    ) {
        val database = fixture.database
        val account = Id.parseHex(token.account)
        val accountId = AccountId(token.id)
        val store = NativeAccountStore(database, token, fixture.primitives)
        assertEquals(NAME, store.personName(account))
        val box = RecoveryKit(fixture.primitives).readBox(
            database.nativeBoxQueries.getByPerson(accountId.id, account.toByteArray()).executeAsOne(),
        ).ok()
        assertTrue(Signatures(fixture.primitives).checkRecoveryBox(box, genesisFields.publicKey))
        val keys = database.nativeKeyQueries.getByAccountId(accountId.id).executeAsList()
        assertEquals(listOf(collection), keys.map { Id.of(it.collection) })

        // The state: the rows were made by this build's model, and three statements were taken.
        val state = database.nativeAccountStateQueries.getByAccountId(accountId.id).executeAsOne()
        assertEquals(NATIVE_ACCOUNT_ROWS_MODEL, state.rowsModel)
        assertEquals(3L, state.stateNumber)
        assertTrue(state.revision >= 1L)

        // The stored facts are those a rebuild of the loaded holdings gives.
        database.transaction {
            val holdings = store.holdings()
            assertEquals(rebuild(holdings).headers, store.heldHeaders().associate { it.header.id to it.facts })
        }
    }

    /** The rows the app reads. */
    private fun assertRows(
        fixture: Fixture,
        accountId: AccountId,
        account: Id,
        collection: Id,
    ) {
        val database = fixture.database
        val profile = database.profileQueries.getByAccountId(accountId.id).executeAsOne()
        assertEquals(account.toString(), profile.profileId)
        assertEquals(NAME, profile.data_.name)
        assertEquals("", profile.data_.email)
        val meta = database.metaQueries.getByAccountId(accountId.id).executeAsOne().data_
        assertEquals(NOW, meta.lastSyncTimestamp)
        assertEquals(BitwardenMeta.LastSyncResult.Success, meta.lastSyncResult)
        val collectionRow = database.collectionQueries.getByAccountId(accountId.id).executeAsOne()
        assertEquals(collection.toString(), collectionRow.collectionId)
        assertEquals("", collectionRow.data_.name)
        assertNull(collectionRow.data_.organizationId)
        // The row stays for the permissions of the account's items; the app hides it.
        assertTrue(collectionRow.data_.toDomain().hidden)
        // A private account has no organization row.
        assertEquals(emptyList(), database.organizationQueries.getByAccountId(accountId.id).executeAsList())
        assertFalse(collectionRow.data_.readOnly)
        assertTrue(collectionRow.revision >= 1L)
        assertEquals(emptyList(), database.cipherQueries.getByAccountId(accountId.id).executeAsList())
        assertEquals(1, fixture.backups)
    }

    /** The wrappings, and what the token prints. */
    private fun assertWrappings(
        fixture: Fixture,
        token: NativeAccountToken,
        genesisFields: GenesisFields,
    ) {
        val account = Id.parseHex(token.account)
        // The wrapped seed opens with the password and not with another; so does the kit's code.
        wrapping.openSigningSeed(token, PASSWORD)!!.use { seed ->
            assertEquals(genesisFields.signKey, PublicBytes(crypto.ed25519PublicKey(seed.secret)))
        }
        assertNull(wrapping.openSigningSeed(token, "not the password"))
        wrapping.open(
            account = account,
            person = account,
            purpose = NativeWrapPurpose.KitCode,
            password = PASSWORD,
            wrapped = checkNotNull(token.kitCode),
        )!!.use { code ->
            assertEquals(genesisFields.kit, RecoveryKit(fixture.primitives).commitment(code.secret))
        }

        // No secret in the token's text.
        val text = token.toString()
        val secrets = listOfNotNull(
            token.sealingSecret,
            token.signingSeed.wrapped,
            token.kitCode?.wrapped,
            (token.deviceKeys as NativeAccountToken.DeviceKeys.InVault).signingSeed,
            (token.deviceKeys as NativeAccountToken.DeviceKeys.InVault).sessionSecret,
        )
        secrets.forEach { assertFalse(it in text, "The token's text holds a secret.") }
        val sealingHex = Base64.decode(token.sealingSecret).toHexString()
        assertFalse(sealingHex in text)
        assertFalse(PASSWORD in AddNativeAccountParams(NAME, PASSWORD).toString())
    }

    @Test
    fun `a new shareable account is made with no collection and one organization row`() = runTest(timeout = 5.minutes) {
        val fixture = Fixture()
        val params = AddNativeAccountParams(name = NAME, password = PASSWORD, type = NativeAccountToken.Type.Shareable)
        val accountId = fixture.useCase(params).bind()
        val database = fixture.database
        val token = fixture.token(accountId)
        assertEquals(NativeAccountToken.Type.Shareable, token.type)
        assertEquals(token.account, token.person)

        // The statements: genesis, of a shareable account, and the device's deviceAdd; no `create`.
        val rows = database.nativeStatementQueries.getByAccountId(accountId.id).executeAsList()
        assertEquals(setOf("genesis", "deviceAdd"), rows.map { it.kind }.toSet())
        val genesis = Statements(fixture.primitives).read(checkNotNull(rows.single { it.kind == "genesis" }.bytes)).ok()
        assertEquals(
            com.artemchep.keyguard.feature.nativeaccount.model.AccountType.Shareable,
            (genesis.fields.kind as GenesisFields).type,
        )

        // The rows: the profile, one organization row named as the account, no collection, no key.
        assertEquals(NAME, database.profileQueries.getByAccountId(accountId.id).executeAsOne().data_.name)
        val organization = database.organizationQueries.getByAccountId(accountId.id).executeAsList().single()
        assertEquals(token.account, organization.organizationId)
        assertEquals(NAME, organization.data_.name)
        assertEquals("", organization.data_.keyBase64)
        assertEquals(emptyList(), database.collectionQueries.getByAccountId(accountId.id).executeAsList())
        assertEquals(emptyList(), database.nativeKeyQueries.getByAccountId(accountId.id).executeAsList())
        assertNotNull(token.kitCode)
        assertFalse(PASSWORD in params.toString())
    }

    @Test
    fun `a mistyped password makes nothing`() = runTest {
        val fixture = Fixture()
        val error = assertFailsWith<PasswordMismatchException> {
            fixture.useCase(AddNativeAccountParams(name = NAME, password = "mistyped")).bind()
        }
        assertFalse("mistyped" in error.message.orEmpty())
        assertEquals(emptyList(), fixture.database.accountQueries.get().executeAsList())
        assertEquals(0, fixture.backups)
    }

    @Test
    fun `a name too long makes nothing, and its message holds no secret`() = runTest {
        val fixture = Fixture()
        val error = assertFailsWith<IllegalArgumentException> {
            fixture.useCase(AddNativeAccountParams(name = "x".repeat(300), password = PASSWORD)).bind()
        }
        assertFalse(PASSWORD in error.message.orEmpty())
        assertEquals(emptyList(), fixture.database.accountQueries.get().executeAsList())
    }

    @Test
    fun `a second account needs premium`() = runTest {
        val other = DAccount(
            id = AccountId("other"),
            username = null,
            host = "local",
            webVaultUrl = null,
            localVaultUrl = null,
            type = AccountType.KEEPASS,
        )
        val fixture = Fixture(purchased = false, accounts = listOf(other, other.copy(id = AccountId("another"))))
        assertFailsWith<Throwable> {
            fixture.useCase(AddNativeAccountParams(name = NAME, password = PASSWORD)).bind()
        }
        assertEquals(emptyList(), fixture.database.accountQueries.get().executeAsList())
    }

    private fun assertSignaturesCheck(
        fixture: Fixture,
        read: Map<String, StatementObject>,
        genesis: GenesisFields,
    ) {
        val signatures = Signatures(fixture.primitives)
        assertTrue(signatures.checkGenesis(read.getValue("genesis")).person)
        val deviceAdd = signatures.checkStatement(read.getValue("deviceAdd"), genesis.publicKey)
        assertTrue(deviceAdd.person && deviceAdd.device)
        assertTrue(read.getValue("deviceAdd").fields.kind is DeviceAddFields)
        assertTrue(signatures.checkStatement(read.getValue("create"), genesis.publicKey).person)
    }

    @Test
    fun `a new account meets its devices through the relay the app's settings name, else the default`() = runTest {
        val network = P2pNetwork(relayUrl = " wss://relay.example.com ", iceUrl = "https://ice.example.com/ice")
        val named = Fixture(network = network)
        val token = named.token(named.useCase(AddNativeAccountParams(name = NAME, password = PASSWORD)).bind())
        assertEquals("wss://relay.example.com", token.relayUrl)
        // Relay storage is the person's choice, on unless they turn it off.
        assertTrue(token.relayStorage)
        val off = Fixture(network = network)
        val params = AddNativeAccountParams(name = NAME, password = PASSWORD, relayStorage = false)
        assertFalse(off.token(off.useCase(params).bind()).relayStorage)
        assertEquals("https://ice.example.com/ice", token.iceUrl)
        val endpoint = assertNotNull(token.relayEndpoint())
        val relay = KeyguardRelayDefaults.endpoint("wss://relay.example.com", null)
        assertEquals(relay.webSocketUrl, endpoint.webSocketUrl)
        assertEquals("https://ice.example.com/ice", endpoint.iceServersUrl)

        // None named, or no settings at all: the relay Keyguard hosts.
        val default = KeyguardRelayDefaults.endpoint(relayUrl = null, iceUrl = null)
        listOf(Fixture(network = P2pNetwork(relayUrl = "  ")), Fixture(network = null)).forEach { fixture ->
            val made = fixture.token(fixture.useCase(AddNativeAccountParams(name = NAME, password = PASSWORD)).bind())
            assertNull(made.relayUrl)
            assertNull(made.iceUrl)
            val reached = assertNotNull(made.relayEndpoint())
            assertEquals(default.webSocketUrl, reached.webSocketUrl)
            assertEquals(default.iceServersUrl, reached.iceServersUrl)
        }
    }

    @Test
    fun `the new device's deviceAdd carries the name linked devices know it by, and its platform`() = runTest {
        val platform = CurrentPlatform.keyguardPlatformName()
        listOf(
            // Trimmed, as Settings › Linked devices saves a name.
            "  Ann's laptop  " to "Ann's laptop",
            // A name that is not a valid label of a device, and no name at all: none.
            "Ann\u0007s laptop" to null,
            null to null,
        ).forEach { (given, label) ->
            val fixture = Fixture(deviceLabel = given)
            val accountId = fixture.useCase(AddNativeAccountParams(name = NAME, password = PASSWORD)).bind()
            val row = fixture.database.nativeStatementQueries.getByAccountId(accountId.id).executeAsList()
                .single { it.kind == "deviceAdd" }
            val read = Statements(fixture.primitives).read(checkNotNull(row.bytes)).ok()
            val fields = assertIs<DeviceAddFields>(read.fields.kind)
            assertEquals(label to platform, fields.label to fields.platform, "given $given")
            // The people of the account show it.
            val people = NativeAccountPeople(SerializedTestDatabaseManager(fixture.database), crypto)
            val device = people.people(accountId.id).first().single().devices.single()
            assertEquals(label to platform, device.label to device.platform, "given $given")
        }
    }

    private inner class Fixture(
        purchased: Boolean = true,
        accounts: List<DAccount> = emptyList(),
        /** The network settings of linked devices; null where the app has none. */
        network: P2pNetwork? = null,
        /** The name linked devices know this device by; null where the app gives none. */
        deviceLabel: String? = null,
    ) {
        fun token(accountId: AccountId): NativeAccountToken =
            assertIs<NativeAccountToken>(database.accountQueries.getByAccountId(accountId.id).executeAsOne().data_)

        val database = createUploadTestDatabase()
        val factory = NativeAccountFactory(crypto, wrapping)
        val primitives = factory.primitives
        var backups = 0
        val useCase = AddNativeAccountImpl(
            getPurchased = object : GetPurchased {
                override fun invoke() = flowOf(if (purchased) Premium.PURCHASED else Premium.NONE)
            },
            getAccounts = object : GetAccounts {
                override fun invoke() = flowOf(accounts)
            },
            confirmAccessByPassword = object : ConfirmAccessByPasswordUseCase {
                override fun invoke(password: String): IO<Boolean> = io(password == PASSWORD)
            },
            db = SerializedTestDatabaseManager(database),
            factory = factory,
            cleanup = NativeAccountCleanup(
                db = SerializedTestDatabaseManager(database),
                fileService = UploadTestUnusedFileService,
                hardwareKey = NoNativeHardwareKey(),
                blobs = testNativeBlobStore(SerializedTestDatabaseManager(database)),
            ),
            markBackupAsDirty = object : MarkBackupAsDirty {
                override fun invoke(): IO<BackupStatus> {
                    backups += 1
                    return UploadTestMarkBackupAsDirty()
                }
            },
            clock = object : Clock {
                override fun now(): Instant = NOW
            },
            getNetworkSettings = object : GetKeyguardNetworkSettings {
                override fun invoke(groupId: P2pGroupId) = flowOf(network)
            },
            getAppLinkThisDevice = deviceLabel?.let { label ->
                object : GetAppLinkThisDevice {
                    override fun invoke() = flowOf(DAppLinkThisDevice(label, P2pNetwork()))
                }
            },
        )
    }

    private companion object {
        const val NAME = "Me"
        const val PASSWORD = "correct horse battery staple"
        val NOW = TEST_NOW
    }
}
