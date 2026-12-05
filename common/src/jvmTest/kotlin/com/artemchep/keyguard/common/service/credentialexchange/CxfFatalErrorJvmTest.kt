package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfExportServiceImpl
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfImportServiceImpl
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfSecretMapper
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredentialType
import com.artemchep.keyguard.common.service.imports.ImportError
import com.artemchep.keyguard.common.service.imports.ImportResult
import com.artemchep.keyguard.test.FakeSshKeyImportService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.time.Instant

/**
 * The credential exchange cases that raise `OutOfMemoryError` or
 * `StackOverflowError`. Neither has a common-stdlib name, so they live apart
 * from the rest of their suites, which also run on Apple.
 */
class CxfFatalErrorJvmTest {
    private val fixedDer = byteArrayOf(1, 2, 3, 4, 5, 6)

    private val now = Instant.parse("2024-01-30T14:09:33Z")

    private fun serviceWithSshError(error: Throwable) = CxfExportServiceImpl(
        sshKeyPkcs8Exporter = FakeSshKeyPkcs8Exporter(error = error),
    )

    private val sshKeySecret = cxfSecret(
        id = "ssh-1",
        type = DSecret.Type.SshKey,
        sshKey = DSecret.SshKey(privateKey = "pem", publicKey = "ssh-ed25519 AAAA"),
    )

    private fun serviceRaising(error: Throwable) =
        CxfExportServiceImpl(mapper = RaisingAccountMapper(error))

    private fun CxfExportService.build() = buildAccountResult(
        profile = cxfProfile(),
        ciphers = listOf(cxfLoginSecret(login = DSecret.Login(password = "s3cr3t"))),
        allowedTypes = CxfCredentialType.ALL,
    )

    // From CxfExportBinaryNormalizationTest.

    @Test
    fun `a fatal passkey backend failure is not absorbed by the passkey seam`() {
        // The export input is the user's own vault, so a blown heap is the
        // process breaking, not a hostile member: `runCatchingNonFatal` must
        // let it through where it folds an IllegalStateException into a skip.
        assertFailsWith<OutOfMemoryError> {
            CxfSecretMapper(
                passkeyCrypto = ThrowingPasskeyCrypto(OutOfMemoryError("heap")),
                sshKeyPkcs8Exporter = FakeSshKeyPkcs8Exporter(fixedDer),
            ).mapPasskey(cxfFido2Credential())
        }
    }

    // From CxfExportSkipAccountingTest.

    @Test
    fun `a fatal error from the ssh seam is not swallowed`() {
        assertFailsWith<OutOfMemoryError> {
            serviceWithSshError(OutOfMemoryError("heap")).buildAccountResult(
                profile = cxfProfile(),
                ciphers = listOf(sshKeySecret),
                allowedTypes = CxfCredentialType.ALL,
            )
        }
    }

    // From CxfImportHostileDocumentTest.

    @Test
    fun `an out of memory during planning fails the parse instead of crashing`() {
        // Another app's file can be arbitrarily large, so a blown heap here is
        // the document being hostile, not the process being broken: the parse
        // boundary must still answer, and the half-built plan dies with it. See
        // `runCatchingUntrustedInput`.
        val service = CxfImportServiceImpl(
            sshKeyImportService = FakeSshKeyImportService(error = OutOfMemoryError("heap")),
        )
        val result = service.parse(
            payload = documentWithItems(itemWithCredentials(VALID_SSH_KEY)),
            now = now,
        )
        val failure = assertIs<ImportResult.Failure>(result)
        assertEquals(ImportError.Parse, failure.error)
    }

    // From CxfExportServiceTotalityTest.

    @Test
    fun `the totality boundary still lets a fatal error through`() {
        // A blown stack from a pathological folder chain is the process
        // breaking, not a document being hostile: the export input is the
        // user's own vault, so this must not be absorbed.
        assertFailsWith<StackOverflowError> {
            serviceRaising(StackOverflowError("deep")).build()
        }
    }
}
