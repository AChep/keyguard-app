package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.service.imports.FILE_IMPORT_ONLY_SKIP_REASONS
import com.artemchep.keyguard.common.service.imports.ImportSkipReason
import com.artemchep.keyguard.test.FakeSshKeyImportService
import com.artemchep.keyguard.test.environmentPayload
import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfAccountMapper
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfExportServiceImpl
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfImportServiceImpl
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredentialType
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentFieldReference
import com.artemchep.keyguard.feature.environments.EnvironmentFormat
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.feature.environments.EnvironmentVariable
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenEnvironmentFieldCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The anti-dead-reason guard: a skip reason may not exist before the code that
 * raises it does.
 *
 * Each side keeps a map of one representative input per reason. The test drives
 * the input and asserts the reason fires, **and** asserts the map's keys are the
 * complete enum — so adding a reason without a producer, or without a fixture,
 * fails here rather than shipping as a row the user can never see.
 */
class CxfSkipReasonRegistryTest {
    private val now = Instant.parse("2024-01-30T14:09:33Z")

    private val importService = CxfImportServiceImpl(FakeSshKeyImportService())

    private val exportService = CxfExportServiceImpl(
        sshKeyPkcs8Exporter = FakeSshKeyPkcs8Exporter(byteArrayOf(1, 2, 3, 4, 5, 6)),
    )

    /**
     * One CXF document per import reason, chosen to be the smallest input that
     * raises it.
     */
    private val importFixtures: Map<ImportSkipReason, String> = mapOf(
        ImportSkipReason.Passkey to
            documentWithItems(
                registryItem(cxfPasskeyCredentialJson(credentialId = "###"), REGISTRY_BASIC_AUTH),
            ),
        ImportSkipReason.Otp to
            documentWithItems(registryItem(cxfTotpCredentialJson(digits = 10), REGISTRY_BASIC_AUTH)),
        ImportSkipReason.SshKey to
            documentWithItems(registryItem(cxfSshKeyCredentialJson(privateKey = "not base64url!"))),
        ImportSkipReason.Environment to
            documentWithItems(registryItem(registryEnvironmentFields("""{"version": 2, "variables": []}"""))),
        ImportSkipReason.UnknownCredential to
            documentWithItems(registryItem(REGISTRY_WIFI, REGISTRY_BASIC_AUTH)),
        ImportSkipReason.DuplicateCredential to
            documentWithItems(registryItem(REGISTRY_BASIC_AUTH, REGISTRY_BASIC_AUTH)),
        ImportSkipReason.EnvironmentReference to
            documentWithItems(
                registryItem(
                    registryEnvironmentFields(
                        EnvironmentFormat.encode(EnvironmentDefinition(listOf(REGISTRY_REFERENCE_VARIABLE))),
                    ),
                ),
            ),
        ImportSkipReason.Item to documentWithItems(""""not-an-item""""),
        ImportSkipReason.Collection to documentWithAccount(
            collectionsJson = """[{"id": "YmFk", "title": 42, "items": []}]""",
            itemsJson = "[]",
        ),
        ImportSkipReason.Account to documentWithAccount(
            collectionsJson = "[]",
            itemsJson = "null",
        ),
    )

    /**
     * A service that always raises while mapping, so the one export reason the
     * mapper can never produce still has a producer to point at.
     */
    private val raisingExportService = CxfExportServiceImpl(
        mapper = object : CxfAccountMapper {
            override fun buildAccountResult(
                profile: DProfile,
                ciphers: List<DSecret>,
                allowedTypes: Set<CxfCredentialType>,
                folders: List<DFolder>,
            ): CxfAccountResult = error("mapping is broken")
        },
    )

    /**
     * One export run per export reason, each the smallest input that raises it.
     *
     * Most entries drive the ordinary service over one vault item, because the
     * *mapper* is what raises them. [CxfExportSkipReason.Account] is the
     * exception and is deliberately shaped differently: it is raised at the
     * `CxfExportService` boundary and the mapper never can raise it, so its
     * fixture swaps the mapper for one that fails rather than swapping the vault
     * item. Any future reason raised above the mapper belongs here in the same
     * shape.
     */
    private val exportFixtures: Map<CxfExportSkipReason, () -> CxfAccountResult> = mapOf(
        CxfExportSkipReason.Passkey to {
            exportOf(
                cxfLoginSecret(
                    login = DSecret.Login(
                        password = "s3cr3t",
                        fido2Credentials = listOf(cxfFido2Credential(userHandle = "###")),
                    ),
                ),
            )
        },
        CxfExportSkipReason.Otp to {
            exportOf(cxfLoginSecret(login = DSecret.Login(password = "s3cr3t", totp = cxfHotpAuth())))
        },
        CxfExportSkipReason.SshKey to {
            exportOf(
                cxfSecret(
                    type = DSecret.Type.SshKey,
                    sshKey = DSecret.SshKey(privateKey = "pem", publicKey = null),
                ),
            )
        },
        CxfExportSkipReason.SshCertificate to {
            exportOf(
                cxfSecret(
                    type = DSecret.Type.SshKey,
                    sshKey = DSecret.SshKey(
                        privateKey = "pem",
                        publicKey = "ssh-ed25519 AAAA",
                        certificate = "ssh-ed25519-cert-v01@openssh.com AAAA",
                    ),
                ),
            )
        },
        CxfExportSkipReason.GpgKey to {
            exportOf(cxfSecret(type = DSecret.Type.GpgKey).copy(gpgKey = cxfGpgKey()))
        },
        CxfExportSkipReason.Attachment to {
            exportOf(cxfSecret().copy(attachments = listOf(cxfAttachment())))
        },
        CxfExportSkipReason.PasswordHistory to {
            exportOf(cxfSecret().copy(passwordHistory = listOf(cxfPasswordHistory())))
        },
        CxfExportSkipReason.EnvironmentReference to {
            exportOf(cxfSecret(type = DSecret.Type.Environment).copy(
                environment = environmentPayload(EnvironmentDefinition(listOf(REGISTRY_REFERENCE_VARIABLE))),
            ))
        },
        CxfExportSkipReason.Archived to {
            exportOf(
                cxfLoginSecret(login = DSecret.Login(password = "s3cr3t"))
                    .copy(archivedDate = Instant.parse("2024-02-01T00:00:00Z")),
            )
        },
        CxfExportSkipReason.Item to { exportOf(cxfSecret(type = DSecret.Type.GpgKey)) },
        CxfExportSkipReason.Account to {
            raisingExportService.buildAccountResult(
                profile = cxfProfile(),
                ciphers = listOf(cxfLoginSecret(login = DSecret.Login(password = "s3cr3t"))),
                allowedTypes = CxfCredentialType.ALL,
            )
        },
    )

    private fun exportOf(secret: DSecret): CxfAccountResult = exportService.buildAccountResult(
        profile = cxfProfile(),
        ciphers = listOf(secret),
        allowedTypes = CxfCredentialType.ALL,
    )

    @Test
    fun `every import skip reason is produced by a fixture`() {
        assertEquals(
            ImportSkipReason.entries.toSet() - FILE_IMPORT_ONLY_SKIP_REASONS,
            importFixtures.keys,
            "every import reason needs a fixture that proves something raises it",
        )
        importFixtures.forEach { (reason, payload) ->
            val plan = importService.parseSuccessPlan(payload = payload, now = now)
            assertTrue(
                plan.skips[reason] > 0,
                "$reason was not raised by its fixture; tally was ${plan.skips}",
            )
        }
    }

    @Test
    fun `every export skip reason is produced by a fixture`() {
        assertEquals(
            CxfExportSkipReason.entries.toSet(),
            exportFixtures.keys,
            "every export reason needs a fixture that proves something raises it",
        )
        exportFixtures.forEach { (reason, run) ->
            val result = run()
            assertTrue(
                result.skips[reason] > 0,
                "$reason was not raised by its fixture; tally was ${result.skips}",
            )
        }
    }

    @Test
    fun `the two reason sets differ only where the direction forces it`() {
        // Import is the wider vocabulary, and export stays a subset of it for
        // every reason that describes a *credential* that could not be
        // represented: export authors its own credential list, so it can never
        // see an unknown or duplicated credential, and it builds its collection
        // tree from vault folders it already holds, so nothing there can fail to
        // be read. Such an export-only reason would mean a loss the import
        // screen has no sentence for.
        //
        // `Archived` is one deliberate exception, and it is exempt because it is
        // not a representability failure at all: it is Keyguard choosing to
        // withhold an item it could encode perfectly well. The asymmetry is
        // forced by the format, which has no archive member — so an incoming
        // document can never say "this item was archived", and the import screen
        // has nothing to report.
        //
        // `GpgKey`, `Attachment` and `PasswordHistory` are exempt on the same
        // grounds one step down: each names a *member of a vault item* rather
        // than a source credential, so only the outgoing direction can meet one.
        // CXF spells no OpenPGP key and no password history at all, so an
        // incoming document cannot carry either; a `file` credential is the one
        // incoming shape that corresponds to an attachment, and the import side
        // already counts it as `UnknownCredential` along with every other kind it
        // does not model, so it is owed no row of its own. `Attachment` and
        // `PasswordHistory` are import reasons too, but only a file import
        // raises them (`FILE_IMPORT_ONLY_SKIP_REASONS`), never a CXF document.
        //
        // `SshCertificate` is a member of an exported SSH key rather than a
        // credential of its own: CXF spells no certificate, so an incoming
        // ssh-key credential can never carry one for import to lose.
        //
        // Anything added here needs the same argument written down, not just a
        // new entry.
        val exportOnly = setOf(
            CxfExportSkipReason.Archived.name,
            CxfExportSkipReason.SshCertificate.name,
            CxfExportSkipReason.GpgKey.name,
            CxfExportSkipReason.Attachment.name,
            CxfExportSkipReason.PasswordHistory.name,
        )
        assertTrue(
            CxfExportSkipReason.entries.all {
                it.name in exportOnly ||
                    it.name in ImportSkipReason.entries.map(Enum<*>::name)
            },
        )
    }
}

private const val REGISTRY_BASIC_AUTH =
    """{"type": "basic-auth", "username": {"fieldType": "string", "value": "alice"}}"""

private const val REGISTRY_WIFI =
    """{"type": "wifi", "ssid": {"fieldType": "string", "value": "g"}}"""

private val REGISTRY_REFERENCE_VARIABLE = EnvironmentVariable(
    name = "PASSWORD",
    source = EnvironmentValueSource.Reference(
        cipherId = "00000000-0000-0000-0000-000000000001",
        field = EnvironmentFieldReference.Password,
    ),
)

/** A custom-fields credential carrying the [document], as Keyguard exports an environment. */
private fun registryEnvironmentFields(
    document: String,
): String = BitwardenEnvironmentFieldCodec
    .encode(BitwardenCipher.Environment(document = document))
    .joinToString(prefix = """{"type": "custom-fields", "fields": [""", postfix = "]}") { field ->
        buildJsonObject {
            put("fieldType", "concealed-string")
            put("label", field.name)
            put("value", field.value)
        }.toString()
    }

private fun registryItem(
    vararg credentialsJson: String,
): String = """
    {
      "id": "aXRlbTAx",
      "title": "Item",
      "credentials": [${credentialsJson.joinToString(separator = ",")}]
    }
""".trimIndent()
