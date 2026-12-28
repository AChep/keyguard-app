package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfExportServiceImpl
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfImportServiceImpl
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredentialType
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.ImportResult
import com.artemchep.keyguard.test.FakeSshKeyImportService
import com.artemchep.keyguard.test.fakeSshKeyPair
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The two round-trip facts [CxfRoundTripView] cannot model.
 *
 * Item-level fidelity lives in `CxfRoundTripViewTest`, which compares whole
 * projected views instead of hand-picked members. What is left here is the pair
 * the view has no place for: the *seam* an ssh key crosses (both legs are fakes,
 * so the only real assertion is which PEM was handed over), and the shape of the
 * folder tree, which is a property of the plan rather than of any one item.
 */
class CxfRoundTripTest {
    private val now = Instant.parse("2024-01-30T14:09:33Z")

    private val exportService = CxfExportServiceImpl(
        sshKeyPkcs8Exporter = FakeSshKeyPkcs8Exporter(byteArrayOf(1, 2, 3, 4, 5, 6)),
    )

    private val sshKeyImportService = FakeSshKeyImportService()

    private val importService = CxfImportServiceImpl(
        sshKeyImportService = sshKeyImportService,
    )

    private fun roundTrip(
        ciphers: List<DSecret>,
        folders: List<com.artemchep.keyguard.common.model.DFolder> = emptyList(),
    ): ImportPlan {
        val document = exportService.buildDocument(
            accounts = listOfNotNull(
                exportService.buildAccount(
                    profile = cxfProfile(),
                    ciphers = ciphers,
                    allowedTypes = CxfCredentialType.ALL,
                    folders = folders,
                ),
            ),
            exporterRpId = "com.artemchep.keyguard",
            exporterDisplayName = "Keyguard",
            timestamp = now,
        )
        val payload = exportService.encode(document)
        val result = importService.parse(
            payload = payload,
            now = now,
        )
        return assertIs<ImportResult.Success>(result).plan
    }

    @Test
    fun `ssh key item round-trips through the pkcs8 conversion seam`() {
        val original = cxfSecret(
            type = DSecret.Type.SshKey,
            sshKey = DSecret.SshKey(
                privateKey = """
                    -----BEGIN OPENSSH PRIVATE KEY-----
                    fake
                    -----END OPENSSH PRIVATE KEY-----
                """.trimIndent() + "\n",
                publicKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFake test@example.com",
                fingerprint = "SHA256:fakefingerprint",
            ),
        )
        val plan = roundTrip(listOf(original))
        val request = plan.items.single().request
        assertEquals(DSecret.Type.SshKey, request.type)
        // The export side produced the fake DER; the import side must have
        // handed exactly that DER (PEM-wrapped) to the conversion seam.
        val pem = sshKeyImportService.lastRequest?.content?.decodeToString().orEmpty()
        assertTrue(pem.startsWith("-----BEGIN PRIVATE KEY-----\n"))
        assertTrue(pem.contains("AQIDBAUG"))
        assertEquals(fakeSshKeyPair().privateKey.ssh, request.sshKey.privateKey)
        assertEquals(fakeSshKeyPair().publicKey.ssh, request.sshKey.publicKey)
        assertEquals(fakeSshKeyPair().publicKey.fingerprint, request.sshKey.fingerprint)
    }

    @Test
    fun `duplicate path folder names round-trip as two folders`() {
        val plan = roundTrip(
            ciphers = listOf(
                cxfLoginSecret(id = "i1", folderId = "w1", login = DSecret.Login(username = "a")),
                cxfLoginSecret(id = "i2", folderId = "w2", login = DSecret.Login(username = "b")),
            ),
            folders = listOf(
                cxfFolder(id = "w1", name = "Work"),
                cxfFolder(id = "w2", name = "Work"),
            ),
        )
        // Two rows in, two folders out — every folder row is its own hierarchy
        // node, exactly as the vault's own browser lists them, so the round trip
        // neither merges the duplicates nor moves an item between them.
        val work = plan.folders.filter { it.title == "Work" }
        assertEquals(2, work.size)
        assertEquals(2, plan.folders.size)
        assertEquals(2, plan.items.size)
        // Each duplicate keeps exactly its own item.
        assertEquals(
            work.map { it.key }.toSet(),
            plan.items.map { it.folderKey }.toSet(),
        )
    }

    @Test
    fun `a path folder with no parent row round-trips with its path intact`() {
        // The deliberate no-synthesis decision: N folders in, N folders out, so
        // a re-export is idempotent. Nobody may "fix" this into a synthesized
        // "A" parent.
        val plan = roundTrip(
            ciphers = listOf(
                cxfLoginSecret(folderId = "ab", login = DSecret.Login(username = "alice")),
            ),
            folders = listOf(cxfFolder(id = "ab", name = "A/B")),
        )
        assertEquals("A/B", plan.folders.single().title)
    }
}
