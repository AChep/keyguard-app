package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AddCredentialCipherRequest
import com.artemchep.keyguard.common.model.AddCredentialCipherRequestPasskeyData
import com.artemchep.keyguard.common.model.AddCredentialCipherRequestPasswordData
import com.artemchep.keyguard.common.model.AddUriCipherRequest
import com.artemchep.keyguard.common.model.CipherFieldSwitchToggleRequest
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DGpgKeyserverResult
import com.artemchep.keyguard.common.model.DGpgKeyserverUploadResult
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.common.model.FolderOwnership2
import com.artemchep.keyguard.common.model.GpgKeyserverConfig
import com.artemchep.keyguard.common.model.PatchWatchtowerAlertCipherRequest
import com.artemchep.keyguard.common.model.RefreshGpgPublicKeysRequest
import com.artemchep.keyguard.common.model.SearchGpgPublicKeyRequest
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationChange
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationRequest
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationResult
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationService
import com.artemchep.keyguard.common.service.gpgkeyserver.GpgKeyserverClient
import com.artemchep.keyguard.common.service.gpgkeyserver.impl.GpgKeyserverStateRepositoryImpl
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.AddFolder
import com.artemchep.keyguard.common.usecase.AddFolderRequest
import com.artemchep.keyguard.common.usecase.ChangeGpgKeyExpirationByIdRequest
import com.artemchep.keyguard.common.usecase.ChangeGpgKeyExpirationByIdResult
import com.artemchep.keyguard.common.usecase.CipherUrlDuplicateCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import com.artemchep.keyguard.common.usecase.GetGpgKeyserverConfig
import com.artemchep.keyguard.common.usecase.PutGpgKeyserverLastRefresh
import com.artemchep.keyguard.common.usecase.ResolveFolderHierarchyMode
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.crypto.NativeGpgCertificateMaterialReconciler
import com.artemchep.keyguard.crypto.NativeGpgKeyMetadataResolver
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCredentialCipherImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.AddFolderImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.AddUriCipherImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ArchiveCipherByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ChangeCipherNameByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ChangeCipherPasswordByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ChangeCipherTagsByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ChangeGpgKeyExpirationByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherFieldSwitchToggleImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherRemovePasswordHistoryByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherRemovePasswordHistoryImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherUnsecureUrlAutoFixImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.FavouriteCipherByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.MoveCipherToFolderByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.PatchWatchtowerAlertCipherImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.RePromptCipherByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.RefreshGpgPublicKeysImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.RemoveCipherByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.RestoreCipherByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.RetryCipherImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.TrashCipherByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.UnarchiveCipherByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.refreshRevocationCertificates
import com.artemchep.keyguard.provider.bitwarden.usecase.refreshTestCipher
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Every command that ends in [ModifyCipherById] or [ModifyFolderById], run on an item of a
 * native account: the row changes as the command means, and the entries
 * it signed set and delete exactly the parts it means, read back from their stored bytes.
 * Each call ends with the fixture's check against a rebuild.
 */
@Suppress("TooManyFunctions") // One helper for each command's collaborators.
class NativeAccountCommandsTest {
    private val harness = NativeCommandsHarness()
    private val account = harness.account
    private val ids = ItemIds(account.primitives)
    private val modify = harness.modifyCipherById

    private val addFolder = AddFolderImpl(harness.modifyDatabase, CryptoGeneratorJvm(), harness.nativeSave)
    private val hierarchy = object : ResolveFolderHierarchyMode {
        override fun invoke(accountId: AccountId): IO<FolderHierarchyMode> = io(FolderHierarchyMode.ParentId)
    }

    /** A login with an element of its own in every list a command changes. */
    private fun commandRow(): BitwardenCipher {
        val full = fullRow(ids, 1_794_960_000_000uL)
        val elementId = { ElementId(ids.drawn(1_794_960_000_000uL)) }
        val time = Instant.parse("2026-01-02T03:04:05Z")
        return full.copy(
            fields = full.fields + BitwardenCipher.Field(
                name = "On",
                value = "false",
                type = BitwardenCipher.Field.Type.Boolean,
                elementId = elementId(),
            ),
            login = full.login!!.copy(
                uris = full.login!!.uris + BitwardenCipher.Login.Uri(
                    uri = "http://insecure.example",
                    elementId = elementId(),
                ),
            ),
            passwordHistory = full.passwordHistory + BitwardenCipher.Login.PasswordHistory(
                password = "older",
                lastUsedDate = time,
                elementId = elementId(),
            ),
        )
    }

    private fun known(row: BitwardenCipher): Set<String> = buildSet {
        row.fields.forEach { add(it.elementId.value) }
        row.passwordHistory.forEach { add(it.elementId.value) }
        row.login?.uris?.forEach { add(it.elementId.value) }
        row.login?.fido2Credentials?.forEach { add(it.elementId.value) }
    }

    private fun secretOf(cipherId: String): DSecret = runBlocking {
        harness.stored(cipherId).toDomain(UploadTestPasswordStrength)
    }

    /** A command, the row it runs on, what it must sign, and what the row must show after. */
    private class Case(
        val name: String,
        val set: (BitwardenCipher) -> Set<String>,
        val deleted: (BitwardenCipher) -> Set<String> = { emptySet() },
        val row: () -> BitwardenCipher,
        val check: (before: BitwardenCipher, after: BitwardenCipher) -> Unit,
        val run: suspend (cipherId: String) -> Unit,
    )

    private val cases: List<Case> = listOf(
        Case(
            name = "FavouriteCipherById",
            set = { setOf("/favorite") },
            row = ::commandRow,
            check = { _, after -> assertEquals(false, after.favorite) },
            run = { FavouriteCipherByIdImpl(modify)(setOf(it), false).bind() },
        ),
        Case(
            name = "TrashCipherById",
            set = { setOf("/deletedDate") },
            row = ::commandRow,
            check = { _, after -> assertNotNull(after.deletedDate) },
            run = { TrashCipherByIdImpl(modify)(setOf(it)).bind() },
        ),
        Case(
            name = "RestoreCipherById",
            set = { emptySet() },
            deleted = { setOf("/deletedDate") },
            row = { commandRow().copy(deletedDate = Instant.parse("2026-03-01T00:00:00Z")) },
            check = { _, after -> assertNull(after.deletedDate) },
            run = { RestoreCipherByIdImpl(modify)(setOf(it)).bind() },
        ),
        Case(
            name = "ArchiveCipherById",
            set = { setOf("/archivedDate") },
            row = { commandRow().copy(archivedDate = null) },
            check = { _, after -> assertNotNull(after.archivedDate) },
            run = { ArchiveCipherByIdImpl(modify)(setOf(it)).bind() },
        ),
        Case(
            name = "UnarchiveCipherById",
            set = { emptySet() },
            deleted = { setOf("/archivedDate") },
            row = ::commandRow,
            check = { _, after -> assertNull(after.archivedDate) },
            run = { UnarchiveCipherByIdImpl(modify)(setOf(it)).bind() },
        ),
        Case(
            name = "MoveCipherToFolderById, to a folder that is there",
            set = { setOf("/folderId") },
            row = ::commandRow,
            check = { _, after -> assertNotNull(after.folderId) },
            run = { cipherId ->
                MoveCipherToFolderByIdImpl(modify, addFolder, hierarchy)(
                    setOf(cipherId),
                    FolderOwnership2(account.accountId, FolderInfo.Id(workFolderId)),
                ).bind()
            },
        ),
        Case(
            name = "PatchWatchtowerAlertCipher",
            set = { setOf("/ignoredAlerts/${alertName(BitwardenCipher.IgnoreAlertType.PWNED_PASSWORD)}") },
            row = ::commandRow,
            check = { _, after ->
                assertTrue(BitwardenCipher.IgnoreAlertType.PWNED_PASSWORD in after.ignoredAlerts)
            },
            run = { cipherId ->
                PatchWatchtowerAlertCipherImpl(modify)(
                    PatchWatchtowerAlertCipherRequest(
                        mapOf(cipherId to mapOf(DWatchtowerAlertType.PWNED_PASSWORD to true)),
                    ),
                ).bind()
            },
        ),
        Case(
            name = "ChangeCipherNameById",
            set = { setOf("/name") },
            row = ::commandRow,
            check = { _, after -> assertEquals("Renamed", after.name) },
            run = { ChangeCipherNameByIdImpl(modify)(mapOf(it to "Renamed")).bind() },
        ),
        Case(
            name = "RePromptCipherById",
            set = { setOf("/reprompt") },
            row = ::commandRow,
            check = { _, after -> assertEquals(BitwardenCipher.RepromptType.Password, after.reprompt) },
            run = { RePromptCipherByIdImpl(modify)(setOf(it), true).bind() },
        ),
        Case(
            name = "ChangeCipherPasswordById",
            set = { setOf("/login/password", "/login/passwordRevisionDate", "/passwordHistory/+") },
            row = ::commandRow,
            check = { before, after ->
                assertEquals("changed", after.login!!.password)
                assertEquals(before.passwordHistory.size + 1, after.passwordHistory.size)
                // Worked out by the device after the save, signed by none.
                assertEquals("changed", after.login!!.passwordStrength?.password)
            },
            run = { ChangeCipherPasswordByIdImpl(modify, UploadTestPasswordStrength)(mapOf(it to "changed")).bind() },
        ),
        Case(
            name = "CipherRemovePasswordHistory",
            set = { emptySet() },
            deleted = { row -> row.passwordHistory.mapTo(mutableSetOf()) { "/passwordHistory/${it.elementId}" } },
            row = ::commandRow,
            check = { _, after -> assertEquals(emptyList(), after.passwordHistory) },
            run = { CipherRemovePasswordHistoryImpl(modify)(it).bind() },
        ),
        Case(
            name = "CipherRemovePasswordHistoryById",
            set = { emptySet() },
            deleted = { row -> setOf("/passwordHistory/${row.passwordHistory.first().elementId}") },
            row = ::commandRow,
            check = { before, after -> assertEquals(before.passwordHistory.drop(1), after.passwordHistory) },
            run = { cipherId ->
                val first = harness.stored(cipherId).passwordHistory.first()
                CipherRemovePasswordHistoryByIdImpl(modify)(cipherId, listOf(first.id)).bind()
            },
        ),
        Case(
            name = "ChangeCipherTagsById",
            set = { setOf("/tags/+") },
            deleted = { setOf("/tags/+") },
            row = ::commandRow,
            check = { _, after -> assertEquals(listOf("work", "new"), after.tags.map { it.name }) },
            // "work" is named as the row holds it; "home" goes and "new" comes.
            run = { ChangeCipherTagsByIdImpl(modify)(mapOf(it to listOf(" work ", "new"))).bind() },
        ),
        Case(
            name = "CipherFieldSwitchToggle",
            set = { row -> setOf("/fields/${row.fields.last().elementId}") },
            row = ::commandRow,
            check = { _, after -> assertEquals("true", after.fields.last().value) },
            run = { cipherId ->
                val fields = harness.stored(cipherId).fields
                CipherFieldSwitchToggleImpl(modify)(
                    mapOf(cipherId to listOf(CipherFieldSwitchToggleRequest(fields.lastIndex, "On", true))),
                ).bind()
            },
        ),
        Case(
            name = "AddUriCipher",
            set = { setOf("/login/uris/+") },
            row = ::commandRow,
            check = { before, after ->
                assertEquals(before.login!!.uris.size + 1, after.login!!.uris.size)
                assertEquals("https://new.example", after.login!!.uris.last().uri)
            },
            run = { cipherId ->
                addUri()(AddUriCipherRequest(cipherId, webDomain = "new.example", webScheme = "https")).bind()
            },
        ),
        Case(
            name = "CipherUnsecureUrlAutoFix",
            set = { row -> setOf("/login/uris/${row.login!!.uris.last().elementId}") },
            row = ::commandRow,
            check = { _, after -> assertEquals("https://insecure.example", after.login!!.uris.last().uri) },
            run = { cipherId ->
                val client = HttpClient(MockEngine { respondOk() })
                CipherUnsecureUrlAutoFixImpl(client, modify)(mapOf(cipherId to setOf("http://insecure.example")))
                    .bind()
            },
        ),
        Case(
            name = "AddCredentialCipher, a passkey",
            set = { setOf("/login/fido2Credentials/+") },
            row = ::commandRow,
            check = { before, after ->
                assertEquals(before.login!!.fido2Credentials.size + 1, after.login!!.fido2Credentials.size)
            },
            run = { cipherId ->
                addCredential()(
                    AddCredentialCipherRequest(
                        cipherId = cipherId,
                        data = AddCredentialCipherRequestPasskeyData(
                            credentialId = "new",
                            keyType = "public-key",
                            keyAlgorithm = "ECDSA",
                            keyCurve = "P-256",
                            keyValue = "value",
                            rpId = "new.example",
                            rpName = null,
                            counter = 0,
                            userHandle = "user",
                            userName = null,
                            userDisplayName = null,
                            discoverable = true,
                        ),
                    ),
                ).bind()
            },
        ),
        Case(
            name = "AddCredentialCipher, a password",
            set = { setOf("/login/password", "/login/passwordRevisionDate") },
            row = ::commandRow,
            check = { _, after -> assertEquals("from-app", after.login!!.password) },
            run = { cipherId ->
                addCredential()(
                    AddCredentialCipherRequest(
                        cipherId = cipherId,
                        data = AddCredentialCipherRequestPasswordData(
                            id = "me",
                            password = "from-app",
                            callingAppInfo = AddCredentialCipherRequestPasswordData.CallingAppInfo("", ""),
                        ),
                    ),
                ).bind()
            },
        ),
        Case(
            name = "RefreshGpgPublicKeys",
            set = { setOf("/gpgKey") },
            row = { refreshRow() },
            check = { before, after ->
                assertTrue(before.gpgKey!!.publicKeyArmored != after.gpgKey!!.publicKeyArmored)
                // Worked out by the device after the save, signed by none.
                assertNotNull(after.gpgKey!!.metadata)
            },
            run = { cipherId -> refreshGpg(cipherId) },
        ),
        Case(
            name = "ChangeGpgKeyExpirationById",
            set = { setOf("/gpgKey") },
            row = { refreshRow() },
            check = { _, after -> assertEquals("expires later", after.gpgKey!!.publicKeyArmored) },
            run = { cipherId -> changeExpiration(cipherId) },
        ),
    )

    /** A folder that is there before the commands run. */
    private val workFolderId: String by lazy {
        runBlocking {
            val request = AddFolderRequest(
                accountId = AccountId(account.accountId),
                name = "Work",
                hierarchyMode = FolderHierarchyMode.ParentId,
            )
            addFolder(listOf(request)).bind().single()
        }
    }

    @Test
    fun `every command signs exactly the parts it means`() = runBlocking {
        checkNotNull(workFolderId)
        cases.forEach { case ->
            val before = harness.add(case.row())
            val signed = harness.signed { case.run(before.cipherId) }
            val after = harness.stored(before.cipherId)
            try {
                signed.assertParts(case.set(before), case.deleted(before), known(before))
                case.check(before, after)
            } catch (e: AssertionError) {
                throw AssertionError("${case.name}: ${e.message}", e)
            }
        }
    }

    @Test
    fun `a tag the dialog spells otherwise is named as the row holds it`() = runBlocking {
        val row = harness.add(commandRow().copy(tags = listOf(BitwardenCipher.Tag("Work "))))
        val signed = harness.signed {
            ChangeCipherTagsByIdImpl(modify)(mapOf(row.cipherId to listOf("Work"))).bind()
        }
        assertEquals(emptyList(), signed, "A tag that stays is not signed.")
        assertEquals(listOf("Work "), harness.stored(row.cipherId).tags.map { it.name })
    }

    @Test
    fun `a command that did not change the password does not fill in its date`() = runBlocking {
        val row = harness.add(loginRow("Login", password = "pw"))
        assertNull(row.login!!.passwordRevisionDate)
        val signed = harness.signed { FavouriteCipherByIdImpl(modify)(setOf(row.cipherId), true).bind() }
        signed.assertParts(setOf("/favorite"))
        assertNull(harness.stored(row.cipherId).login!!.passwordRevisionDate)
    }

    @Test
    fun `retry and the mark of a delete leave a native row as it is`() = runBlocking {
        val row = harness.add(commandRow())
        val revision = checkNotNull(account.cipher(row.cipherId)).dataRevCounter
        val signed = harness.signed {
            RetryCipherImpl(modify)(setOf(row.cipherId)).bind()
            removeCipherById().invoke(setOf(row.cipherId)).bind()
        }
        assertEquals(emptyList(), signed)
        assertEquals(revision, checkNotNull(account.cipher(row.cipherId)).dataRevCounter)
        assertEquals(false, harness.stored(row.cipherId).service.deleted)
    }

    // ---------------------------------------------------------------- helpers

    private val certificates by lazy { refreshRevocationCertificates() }

    private fun refreshRow(): BitwardenCipher = refreshTestCipher(
        id = newCipherId(),
        publicKey = certificates.original,
        fingerprint = certificates.fingerprint,
    ).copy(accountId = "")

    private fun getCiphers() = object : GetCiphers {
        override fun invoke(): Flow<List<DSecret>> = kotlinx.coroutines.flow.flow {
            val rows = account.database.cipherQueries.get().executeAsList()
            emit(rows.map { it.data_.toDomain(UploadTestPasswordStrength) })
        }
    }

    private suspend fun refreshGpg(cipherId: String) {
        val refresh = RefreshGpgPublicKeysImpl(
            getCiphers = getCiphers(),
            getGpgKeyserverConfig = object : GetGpgKeyserverConfig {
                override fun invoke() = flowOf(GpgKeyserverConfig())
            },
            putGpgKeyserverLastRefresh = object : PutGpgKeyserverLastRefresh {
                override fun invoke(value: Instant?): IO<Unit> = io(Unit)
            },
            keyserverClient = object : GpgKeyserverClient {
                override fun getByFingerprint(
                    fingerprint: String,
                    config: GpgKeyserverConfig,
                ): IO<DGpgKeyserverResult?> =
                    io(DGpgKeyserverResult(fingerprint, publicKeyArmored = certificates.retired))

                override fun search(
                    request: SearchGpgPublicKeyRequest,
                    config: GpgKeyserverConfig,
                ): IO<List<DGpgKeyserverResult>> = error("Unexpected search")

                override fun canServeSearch(
                    request: SearchGpgPublicKeyRequest,
                    config: GpgKeyserverConfig,
                ) = false

                override fun getByEmail(
                    email: String,
                    config: GpgKeyserverConfig,
                ): IO<List<DGpgKeyserverResult>> = error("Unexpected email lookup")

                override fun upload(
                    publicKeyArmored: String,
                    config: GpgKeyserverConfig,
                ): IO<DGpgKeyserverUploadResult> = error("Unexpected upload")

                override fun requestVerify(
                    token: String,
                    addresses: Collection<String>,
                    config: GpgKeyserverConfig,
                ): IO<DGpgKeyserverUploadResult> = error("Unexpected verification request")
            },
            keyserverStateRepository = GpgKeyserverStateRepositoryImpl(harness.manager, Dispatchers.Unconfined),
            modifyCipherById = modify,
            gpgKeyMetadataResolver = NativeGpgKeyMetadataResolver,
            certificateMaterialReconciler = NativeGpgCertificateMaterialReconciler,
        )
        val result = refresh(RefreshGpgPublicKeysRequest(setOf(cipherId))).bind()
        assertEquals(1, result.refreshed, "Refreshed: $result")
    }

    private suspend fun changeExpiration(cipherId: String) {
        val secret = secretOf(cipherId)
        val service = object : GpgKeyExpirationService {
            override fun update(request: GpgKeyExpirationRequest): GpgKeyExpirationResult =
                GpgKeyExpirationResult.Success(request.key.copy(publicKeyArmored = "expires later"))
        }
        val useCase = ChangeGpgKeyExpirationByIdImpl(getCiphers(), modify, service)
        val result = useCase(
            ChangeGpgKeyExpirationByIdRequest(
                cipherId = cipherId,
                expectedPublicKeyArmored = secret.gpgKey!!.publicKeyArmored.orEmpty(),
                expectedKeyFingerprint = secret.gpgKey!!.fingerprint,
                change = GpgKeyExpirationChange(expiresAt = null, componentFingerprints = emptySet()),
            ),
        ).bind()
        assertEquals(ChangeGpgKeyExpirationByIdResult.Success, result)
    }

    private fun addUri() = AddUriCipherImpl(
        modifyCipherById = modify,
        getAutofillDefaultMatchDetection = object : GetAutofillDefaultMatchDetection {
            override fun invoke() = flowOf(DSecret.Uri.MatchType.Domain)
        },
        cipherUrlDuplicateCheck = object : CipherUrlDuplicateCheck {
            override fun invoke(
                p1: DSecret.Uri,
                p2: DSecret.Uri,
                p3: DSecret.Uri.MatchType,
                p4: EquivalentDomains,
            ): IO<DSecret.Uri?> = io(null)
        },
        equivalentDomainsBuilderFactory = EquivalentDomainsBuilderFactory(
            logRepository = SilentLog,
            getEquivalentDomains = object : GetEquivalentDomains {
                override fun invoke(): Flow<List<DEquivalentDomains>> = flowOf(emptyList())
            },
        ),
    )

    private fun addCredential() = AddCredentialCipherImpl(
        modifyCipherById = modify,
        cryptoGenerator = CryptoGeneratorJvm(),
        base64Service = Base64ServiceJvm(),
        getPasswordStrength = UploadTestPasswordStrength,
    )

    private fun removeCipherById() = RemoveCipherByIdImpl(
        modifyCipherById = modify,
        nativeHost = NativeHostStatements(
            db = harness.manager,
            crypto = testNativeCrypto,
            wrapping = NativeKeyWrapping(NoNativeHardwareKey()),
            clock = harness.clock,
            blobs = harness.blobs,
            sessions = NativeSessions(harness.manager, testNativeCrypto, harness.clock),
        ),
        db = harness.manager,
    )

    private fun alertName(type: BitwardenCipher.IgnoreAlertType): String =
        json(BitwardenCipher.IgnoreAlertType.serializer(), type).trim('"')

    private object SilentLog : LogRepository {
        override fun post(
            tag: String,
            message: String,
            level: LogLevel,
        ) = Unit

        override suspend fun add(
            tag: String,
            message: String,
            level: LogLevel,
        ) = Unit
    }
}
