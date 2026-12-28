package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapCertificateFingerprint
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapImportCertificateFingerprint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The android-app certificate fingerprint inside the `scope` member. It is the
 * one place where the exporter and the importer have to agree on a *validator*,
 * so both directions are covered here rather than beside their own credential
 * mappers.
 */
class CxfScopeCertificateTest {
    @Test
    fun `certificate fingerprint export and import are inverses`() {
        // Every spelling the exporter accepts comes back as the canonical
        // upper-case colon-separated form, so the two validators cannot diverge.
        val canonical = cxfCertFingerprint()
        listOf(canonical, canonical.lowercase(), canonical.replace(":", ""))
            .forEach { spelling ->
                val wire = mapCertificateFingerprint(DSecret.Uri.Signature(spelling))
                assertNotNull(wire, spelling)
                assertEquals(
                    canonical,
                    mapImportCertificateFingerprint(wire)?.certFingerprintSha256,
                    spelling,
                )
            }
    }
}
