package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.PremiumException
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.imports.ImportFormatId
import com.artemchep.keyguard.common.service.imports.lastPassNoteCsv
import com.artemchep.keyguard.common.service.imports.lastPassSshNote
import com.artemchep.keyguard.common.service.imports.metadataExport
import com.artemchep.keyguard.common.service.imports.metadataPasskey
import com.artemchep.keyguard.common.service.imports.parseImportPlan
import com.artemchep.keyguard.common.service.sshagent.SshAgentRequestProcessor
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_USER_CERTIFICATE
import com.artemchep.keyguard.common.service.sshagent.certificateSignRequest
import com.artemchep.keyguard.common.service.sshagent.certificateTestProcessor
import com.artemchep.keyguard.common.service.sshagent.unlockedVaultSession
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.crypto.NativeSshCertificateParser
import com.artemchep.keyguard.crypto.NativeSshKeyImportService
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.TEST_BANK_ACCOUNT
import com.artemchep.keyguard.provider.bitwarden.sync.v2.TEST_DRIVERS_LICENSE
import com.artemchep.keyguard.provider.bitwarden.sync.v2.TEST_PASSPORT
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestCipherCodec
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.local
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.request
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/**
 * A save takes over the files its caller staged: it keeps them if it writes
 * the cipher, and deletes them if it fails before that, however it fails.
 */
@Suppress("TooManyFunctions")
class AddCipherStagedAttachmentTest {
    @Test
    fun `existing element IDs round trip through an edit and stay behind on creation`() = runTest {
        AddCipherFixture().use { fixture ->
            val input = request().copy(
                type = DSecret.Type.Login,
                fields = persistentListOf(
                    DSecret.Field("name", "value", type = DSecret.Field.Type.Text, elementId = ElementId("field")),
                ),
                uris = persistentListOf(DSecret.Uri("https://example.com", elementId = ElementId("uri"))),
                fido2Credentials = persistentListOf(metadataPasskey("first").copy(elementId = ElementId("credential"))),
            )
            fixture.create(input)
            val created = fixture.rows().single().data_
            assertTrue(created.fields.single().elementId.isEmpty())
            val login = requireNotNull(created.login)
            assertTrue(login.uris.single().elementId.isEmpty())
            assertTrue(login.fido2Credentials.single().elementId.isEmpty())
            fixture.insert(
                created.copy(
                    fields = listOf(created.fields.single().copy(elementId = ElementId("field"))),
                    login = login.copy(
                        uris = listOf(login.uris.single().copy(elementId = ElementId("uri"))),
                        fido2Credentials = listOf(
                            login.fido2Credentials.single().copy(elementId = ElementId("credential")),
                        ),
                    ),
                ),
            )
            val row = fixture.rows().single()
            val edit = input.copy(
                title = "Edited",
                expectedVersion = CipherVersion(row.accountId, row.cipherId, row.dataRevCounter),
            )
            fixture.save(mapOf(row.cipherId to edit))
            val saved = fixture.rows().single().data_.toDomain(UploadTestPasswordStrength)
            assertEquals("field", saved.fields.single().elementId.value)
            assertEquals("uri", saved.uris.single().elementId.value)
            assertEquals("credential", saved.login?.fido2Credentials?.single()?.elementId?.value)
        }
    }

    @Test
    fun `LastPass native mappings survive vault save and KeePass round trip`() = runTest {
        val key = requireNotNull(javaClass.getResourceAsStream("/ssh-import-corpus/openssh/id_ed25519"))
            .bufferedReader().use { it.readText() }.trimEnd()
        val notes = listOf(
            lastPassSshNote(key, passphrase = "   "),
            "NoteType:Credit Card\nExpiration Date:January,\nNotes:",
            "NoteType:Credit Card\nExpiration Date:,2029\nNotes:",
        )
        val requests = notes.mapIndexed { index, note ->
            parseImportPlan(
                ImportFormatId.LastPass,
                lastPassNoteCsv(note),
                sshKeyImportService = NativeSshKeyImportService,
            ).items.single().request.copy(
                title = "LastPass $index",
                ownership2 = CreateRequest.Ownership2("account", FolderInfo.None, null, emptySet()),
            )
        }
        AddCipherFixture().use { fixture ->
            fixture.create(*requests.toTypedArray())
            val stored = fixture.rows().map { it.data_ }.sortedBy { it.name }
            assertEquals(requests[0].sshKey.privateKey, stored[0].sshKey?.privateKey)
            assertEquals(requests[0].sshKey.publicKey, stored[0].sshKey?.publicKey)
            assertEquals(requests[0].sshKey.fingerprint, stored[0].sshKey?.fingerprint)
            assertEquals("   ", stored[0].fields.single { it.name == "Passphrase" }.value)
            assertEquals("1", stored[1].card?.expMonth)
            assertNull(stored[1].card?.expYear)
            assertNull(stored[2].card?.expMonth)
            assertEquals("2029", stored[2].card?.expYear)

            val codec = createTestCipherCodec()
            for (cipher in stored) {
                val encoded = codec.encode(cipher, remote = null, existingBinaries = emptyMap())
                val decoded = codec.decode(
                    accountId = cipher.accountId,
                    folderId = null,
                    cipherId = cipher.cipherId,
                    remote = encoded.entry,
                    local = null,
                    revisionDate = cipher.revisionDate,
                    binaries = encoded.binaryAdditions,
                )
                assertEquals(cipher.type, decoded.type)
                assertEquals(cipher.sshKey, decoded.sshKey)
                assertEquals(cipher.card, decoded.card)
                if (cipher.sshKey != null) {
                    assertEquals("   ", decoded.fields.single { it.name == "Passphrase" }.value)
                }
            }
        }
    }

    @Test
    fun `exported metadata is available in the saved vault before sync`() = runTest {
        val plan = parseImportPlan(ImportFormatId.Bitwarden, metadataExport())
        AddCipherFixture().use { fixture ->
            val requests = plan.items.map { item ->
                item.request.copy(ownership2 = CreateRequest.Ownership2("account", FolderInfo.None, null, emptySet()))
            }
            fixture.create(*requests.toTypedArray())
            val stored = fixture.rows().map { it.data_ }
            val ssh = stored.single { it.type == BitwardenCipher.Type.SshKey }
            assertEquals(TEST_ED25519_USER_CERTIFICATE, ssh.sshKey?.certificate)
            assertEquals(KeePassIcon.TerminalEncrypted, ssh.customIcon)
            assertEquals(listOf("native", "transport"), ssh.tags.map { it.name })
            val processor = certificateTestProcessor(
                unlockedVaultSession(ssh.toDomain(UploadTestPasswordStrength)),
                parser = NativeSshCertificateParser,
            )
            val signed = processor.signData(certificateSignRequest(TEST_ED25519_USER_CERTIFICATE))
            val success = assertIs<SshAgentRequestProcessor.SignDataResult.Success>(signed)
            assertEquals(64, success.response.signature.size)
            val passkey = stored.single { it.type == BitwardenCipher.Type.Login }.login!!.fido2Credentials.single()
            assertEquals(metadataPasskey("first"), passkey.toDomain())
        }
    }

    @Test
    fun `editing an item keeps its expiration even before sync`() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val original = fixture.rows().single().data_
            val expiration = Instant.fromEpochSeconds(500L)
            fixture.insert(original.copy(expiredDate = expiration))
            fixture.save(mapOf(original.cipherId to request().copy(title = "Edited")))
            assertEquals(expiration, fixture.rows().single().data_.expiredDate)
        }
    }

    @Test
    fun `edits preserve an unspecified icon and can replace or clear it`() = runTest {
        AddCipherFixture().use { fixture ->
            val image = EntryImage("preview")
            fixture.create(request().copy(customIcon = KeePassIcon.World, iconImage = image))
            val id = fixture.rows().single().cipherId
            fixture.save(mapOf(id to request().copy(title = "Edited")))
            assertEquals(KeePassIcon.World, fixture.rows().single().data_.customIcon)
            assertEquals(image, fixture.rows().single().data_.iconImage)
            fixture.save(mapOf(id to request().copy(customIcon = KeePassIcon.World)))
            assertEquals(EntryImage.None, fixture.rows().single().data_.iconImage)
            fixture.save(mapOf(id to request().copy(customIcon = KeePassIcon.Warning)))
            assertEquals(KeePassIcon.Warning, fixture.rows().single().data_.customIcon)
            fixture.save(mapOf(id to request().copy(customIcon = KeePassIcon.Key)))
            assertNull(fixture.rows().single().data_.customIcon)
            fixture.save(mapOf(id to request().copy(title = "Edited again")))
            assertEquals(EntryImage.None, fixture.rows().single().data_.iconImage)
            assertNull(fixture.rows().single().data_.customIcon)
        }
    }

    @Test
    fun `a new cipher is created archived and trashed in one write and edits keep both`() = runTest {
        AddCipherFixture().use { fixture ->
            val archivedDate = Instant.fromEpochSeconds(2_000L)
            val deletedDate = Instant.fromEpochSeconds(3_000L)
            var mutations = 0
            fixture.afterMutation = { mutations++ }

            fixture.create(
                request().copy(title = "Archived", archivedDate = archivedDate),
                request().copy(title = "Trashed", deletedDate = deletedDate),
                request().copy(title = "Live"),
            )

            assertEquals(1, mutations)
            val stored = fixture.rows().associate { it.data_.name to it.data_ }
            assertEquals(archivedDate, stored.getValue("Archived").archivedDate)
            assertNull(stored.getValue("Archived").deletedDate)
            assertEquals(deletedDate, stored.getValue("Trashed").deletedDate)
            assertNull(stored.getValue("Trashed").archivedDate)
            assertNull(stored.getValue("Live").archivedDate)
            assertNull(stored.getValue("Live").deletedDate)

            val ids = stored.mapValues { it.value.cipherId }
            fixture.save(
                mapOf(
                    ids.getValue("Archived") to request().copy(title = "Archived"),
                    ids.getValue("Trashed") to request().copy(title = "Trashed"),
                ),
            )
            val edited = fixture.rows().associate { it.data_.name to it.data_ }
            assertEquals(archivedDate, edited.getValue("Archived").archivedDate)
            assertEquals(deletedDate, edited.getValue("Trashed").deletedDate)
        }
    }

    @Test
    fun `a bank account is saved from the request on edit and on create`() = runTest {
        AddCipherFixture().use { fixture ->
            val bankAccount = BitwardenCipher(
                accountId = "account",
                cipherId = "bank",
                revisionDate = Instant.fromEpochSeconds(500L),
                service = BitwardenService(),
                name = "Bank",
                notes = null,
                favorite = false,
                reprompt = BitwardenCipher.RepromptType.None,
                type = BitwardenCipher.Type.BankAccount,
                bankAccount = BitwardenCipher.BankAccount(accountNumber = "0001234567"),
            )
            fixture.insert(bankAccount)
            val bankAccountRequest = request().copy(
                type = DSecret.Type.BankAccount,
                bankAccount = with(TEST_BANK_ACCOUNT) {
                    CreateRequest.BankAccount(
                        bankName = bankName,
                        nameOnAccount = nameOnAccount,
                        accountType = accountType,
                        accountNumber = accountNumber,
                        routingNumber = routingNumber,
                        branchNumber = branchNumber,
                        pin = pin,
                        swiftCode = swiftCode,
                        iban = iban,
                        bankContactPhone = bankContactPhone,
                    )
                },
            )

            fixture.save(mapOf(bankAccount.cipherId to bankAccountRequest.copy(title = "Edited")))
            val edited = fixture.rows().single().data_
            assertEquals(bankAccount.cipherId, edited.cipherId)
            assertEquals("Edited", edited.name)
            assertEquals(BitwardenCipher.Type.BankAccount, edited.type)
            assertEquals(TEST_BANK_ACCOUNT, edited.bankAccount)

            fixture.create(bankAccountRequest.copy(title = "New"))
            val created = fixture.rows().single { it.cipherId != bankAccount.cipherId }.data_
            assertEquals("New", created.name)
            assertEquals(BitwardenCipher.Type.BankAccount, created.type)
            assertEquals(TEST_BANK_ACCOUNT, created.bankAccount)
        }
    }

    @Test
    fun `a driver's license is saved from the request on edit and on create`() = runTest {
        AddCipherFixture().use { fixture ->
            val driversLicense = BitwardenCipher(
                accountId = "account",
                cipherId = "license",
                revisionDate = Instant.fromEpochSeconds(500L),
                service = BitwardenService(),
                name = "License",
                notes = null,
                favorite = false,
                reprompt = BitwardenCipher.RepromptType.None,
                type = BitwardenCipher.Type.DriversLicense,
                driversLicense = BitwardenCipher.DriversLicense(licenseNumber = "0012345"),
            )
            fixture.insert(driversLicense)
            val driversLicenseRequest = request().copy(
                type = DSecret.Type.DriversLicense,
                driversLicense = with(TEST_DRIVERS_LICENSE) {
                    CreateRequest.DriversLicense(
                        firstName = firstName,
                        middleName = middleName,
                        lastName = lastName,
                        dateOfBirth = dateOfBirth,
                        licenseNumber = licenseNumber,
                        issuingCountry = issuingCountry,
                        issuingState = issuingState,
                        issueDate = issueDate,
                        expirationDate = expirationDate,
                        issuingAuthority = issuingAuthority,
                        licenseClass = licenseClass,
                    )
                },
            )

            fixture.save(mapOf(driversLicense.cipherId to driversLicenseRequest.copy(title = "Edited")))
            val edited = fixture.rows().single().data_
            assertEquals(driversLicense.cipherId, edited.cipherId)
            assertEquals("Edited", edited.name)
            assertEquals(BitwardenCipher.Type.DriversLicense, edited.type)
            assertEquals(TEST_DRIVERS_LICENSE, edited.driversLicense)

            fixture.create(driversLicenseRequest.copy(title = "New"))
            val created = fixture.rows().single { it.cipherId != driversLicense.cipherId }.data_
            assertEquals("New", created.name)
            assertEquals(BitwardenCipher.Type.DriversLicense, created.type)
            assertEquals(TEST_DRIVERS_LICENSE, created.driversLicense)
        }
    }

    @Test
    fun `a passport is saved from the request on edit and on create`() = runTest {
        AddCipherFixture().use { fixture ->
            val passport = BitwardenCipher(
                accountId = "account",
                cipherId = "passport",
                revisionDate = Instant.fromEpochSeconds(500L),
                service = BitwardenService(),
                name = "Passport",
                notes = null,
                favorite = false,
                reprompt = BitwardenCipher.RepromptType.None,
                type = BitwardenCipher.Type.Passport,
                passport = BitwardenCipher.Passport(passportNumber = "P0246813"),
            )
            fixture.insert(passport)
            val passportRequest = request().copy(
                type = DSecret.Type.Passport,
                passport = with(TEST_PASSPORT) {
                    CreateRequest.Passport(
                        surname = surname,
                        givenName = givenName,
                        dateOfBirth = dateOfBirth,
                        sex = sex,
                        birthPlace = birthPlace,
                        nationality = nationality,
                        issuingCountry = issuingCountry,
                        passportNumber = passportNumber,
                        passportType = passportType,
                        nationalIdentificationNumber = nationalIdentificationNumber,
                        issuingAuthority = issuingAuthority,
                        issueDate = issueDate,
                        expirationDate = expirationDate,
                    )
                },
            )

            fixture.save(mapOf(passport.cipherId to passportRequest.copy(title = "Edited")))
            val edited = fixture.rows().single().data_
            assertEquals(passport.cipherId, edited.cipherId)
            assertEquals("Edited", edited.name)
            assertEquals(BitwardenCipher.Type.Passport, edited.type)
            assertEquals(TEST_PASSPORT, edited.passport)

            fixture.create(passportRequest.copy(title = "New"))
            val created = fixture.rows().single { it.cipherId != passport.cipherId }.data_
            assertEquals("New", created.name)
            assertEquals(BitwardenCipher.Type.Passport, created.type)
            assertEquals(TEST_PASSPORT, created.passport)
        }
    }

    @Test
    fun `a saved cipher keeps the file the caller staged`() = runTest {
        AddCipherFixture().use { fixture ->
            val staged = fixture.staged("attachment-1")

            fixture.create(request(staged))

            val attachment = fixture.rows().single().data_.attachments.single()
            assertEquals(staged.file, (attachment as BitwardenCipher.Attachment.Local).pendingUpload)
            fixture.assertSavedFiles(setOf(staged.file.path), cipherCount = 1)
        }
    }

    @Test
    fun `a staged file is deleted when an attachment before it fails to stage`() = runTest {
        AddCipherFixture().use { fixture ->
            val staged = fixture.staged("attachment-1")
            val failure = IllegalStateException("Cannot read attachment")
            fixture.uploads.beforeStage = { throw failure }

            val error = assertFailsWith<IllegalStateException> {
                fixture.create(request(local("missing"), staged))
            }

            assertSame(failure, error)
            fixture.assertDiscarded(setOf(staged.file.path))
        }
    }

    @Test
    fun `a staged file is deleted when building the cipher fails`() = runTest {
        AddCipherFixture().use { fixture ->
            val staged = fixture.staged("attachment-1")

            assertFailsWith<IllegalArgumentException> {
                fixture.create(request(staged).withInvalidBoolean())
            }

            fixture.assertDiscarded(setOf(staged.file.path))
        }
    }

    @Test
    fun `a staged file is deleted when the vault refuses the write`() = runTest {
        AddCipherFixture(canWrite = false).use { fixture ->
            val staged = fixture.staged("attachment-1")

            assertFailsWith<PremiumException> { fixture.create(request(staged)) }

            fixture.assertDiscarded(setOf(staged.file.path))
        }
    }

    @Test
    fun `a staged file is deleted when the save is cancelled before the database is available`() = runTest {
        AddCipherFixture().use { fixture ->
            val staged = fixture.staged("attachment-1")
            val waiting = CompletableDeferred<Unit>()
            fixture.beforeMutation = {
                waiting.complete(Unit)
                awaitCancellation()
            }

            val job = launch { fixture.create(request(staged)) }
            waiting.await()
            job.cancelAndJoin()

            assertTrue(job.isCancelled)
            fixture.assertDiscarded(setOf(staged.file.path))
        }
    }

    @Test
    fun `folder creation failure deletes staged files from every request`() = runTest {
        AddCipherFixture().use { fixture ->
            val first = fixture.staged("first")
            val later = fixture.staged("later")
            val failure = IllegalStateException("Cannot create folder")
            fixture.createFolders = { throw failure }
            val requestWithFolder = request(first).copy(
                ownership2 = CreateRequest.Ownership2("account", FolderInfo.New("Imported"), null, emptySet()),
            )

            val error = assertFailsWith<IllegalStateException> {
                fixture.create(requestWithFolder, request(later))
            }

            assertSame(failure, error)
            assertTrue(fixture.uploads.stagedSources.isEmpty())
            fixture.assertDiscarded(setOf(first.file.path, later.file.path))
        }
    }

    @Test
    fun `invalid later cipher deletes prepared uploads and unvisited staged files`() = runTest {
        AddCipherFixture().use { fixture ->
            val first = fixture.staged("first")
            val invalid = fixture.staged("invalid")
            val unvisited = fixture.staged("unvisited")
            val local = local("first-local")

            assertFailsWith<IllegalArgumentException> {
                fixture.create(
                    request(local, first),
                    request(invalid).withInvalidBoolean(),
                    request(unvisited),
                )
            }

            assertEquals(listOf(local.uri.toString()), fixture.uploads.stagedSources)
            fixture.assertDiscarded(
                setOf(first.file.path, invalid.file.path, unvisited.file.path) + fixture.uploads.stagedPaths,
            )
        }
    }

    @Test
    fun `later staging failure cleans earlier requests and the partially prepared request`() = runTest {
        AddCipherFixture().use { fixture ->
            val first = fixture.staged("first")
            val second = fixture.staged("second")
            val unvisited = fixture.staged("unvisited")
            val firstLocal = local("first-local")
            val secondLocal = local("second-local")
            val missing = local("missing")
            val failure = IllegalStateException("Cannot read later attachment")
            fixture.uploads.beforeStage = { uri ->
                if (uri == missing.uri.toString()) throw failure
            }

            val error = assertFailsWith<IllegalStateException> {
                fixture.create(
                    request(first, firstLocal),
                    request(secondLocal, missing, second),
                    request(unvisited),
                )
            }

            assertSame(failure, error)
            assertEquals(
                listOf(firstLocal.uri.toString(), secondLocal.uri.toString()),
                fixture.uploads.stagedSources,
            )
            fixture.assertDiscarded(
                setOf(first.file.path, second.file.path, unvisited.file.path) + fixture.uploads.stagedPaths,
            )
        }
    }

    @Test
    fun `cancellation during a later request deletes all uncommitted uploads`() = runTest {
        AddCipherFixture().use { fixture ->
            val first = fixture.staged("first")
            val second = fixture.staged("second")
            val unvisited = fixture.staged("unvisited")
            val firstLocal = local("first-local")
            val secondLocal = local("second-local")
            val blocked = local("blocked")
            val waiting = CompletableDeferred<Unit>()
            fixture.uploads.beforeStage = { uri ->
                if (uri == blocked.uri.toString()) {
                    waiting.complete(Unit)
                    awaitCancellation()
                }
            }

            val job = launch {
                fixture.create(
                    request(first, firstLocal),
                    request(secondLocal, blocked, second),
                    request(unvisited),
                )
            }
            waiting.await()
            job.cancelAndJoin()

            assertTrue(job.isCancelled)
            assertEquals(
                listOf(firstLocal.uri.toString(), secondLocal.uri.toString()),
                fixture.uploads.stagedSources,
            )
            fixture.assertDiscarded(
                setOf(first.file.path, second.file.path, unvisited.file.path) + fixture.uploads.stagedPaths,
            )
        }
    }

    @Test
    fun `a failed transaction rolls back the batch and preserves previously saved attachments`() = runTest {
        AddCipherFixture().use { fixture ->
            val old = fixture.staged("old")
            val oldId = fixture.create(request(old)).single()
            val originalRows = fixture.rows()
            val replacement = fixture.staged("replacement")
            val last = fixture.staged("last")
            fixture.driver.execute(
                identifier = null,
                sql = """
                    CREATE TRIGGER reject_later_cipher
                    BEFORE INSERT ON cipher
                    WHEN (SELECT COUNT(*) FROM cipher) = 2
                    BEGIN
                        SELECT RAISE(ABORT, 'forced later insert failure');
                    END;
                """.trimIndent(),
                parameters = 0,
            )

            val error = assertFailsWith<SQLException> {
                fixture.save(
                    linkedMapOf(
                        oldId to request(replacement),
                        "new-first" to request(local("first-local")),
                        "new-last" to request(last),
                    ),
                )
            }

            assertTrue(error.message.orEmpty().contains("forced later insert failure"))
            assertEquals(originalRows, fixture.rows())
            assertEquals(setOf(old.file.path), fixture.uploads.existingPaths)
            assertEquals(
                setOf(replacement.file.path, last.file.path) + fixture.uploads.stagedPaths,
                fixture.uploads.deletedPaths,
            )
        }
    }

    @Test
    fun `an exception after commit keeps every saved attachment`() = runTest {
        AddCipherFixture().use { fixture ->
            val staged = fixture.staged("first")
            val failure = IllegalStateException("Failure after commit")
            fixture.afterMutation = { throw failure }

            val error = assertFailsWith<IllegalStateException> {
                fixture.create(request(staged), request(local("second-local")))
            }

            assertSame(failure, error)
            fixture.assertSavedFiles(setOf(staged.file.path) + fixture.uploads.stagedPaths, cipherCount = 2)
        }
    }

    @Test
    fun `cancellation after commit keeps every saved attachment`() = runTest {
        AddCipherFixture().use { fixture ->
            val staged = fixture.staged("first")
            val committed = CompletableDeferred<Unit>()
            fixture.afterMutation = {
                committed.complete(Unit)
                awaitCancellation()
            }

            val job = launch { fixture.create(request(staged), request(local("second-local"))) }
            committed.await()
            job.cancelAndJoin()

            assertTrue(job.isCancelled)
            fixture.assertSavedFiles(setOf(staged.file.path) + fixture.uploads.stagedPaths, cipherCount = 2)
        }
    }

    private fun CreateRequest.withInvalidBoolean() = copy(
        fields = persistentListOf(DSecret.Field(name = "Flag", value = "yes", type = DSecret.Field.Type.Boolean)),
    )
}
