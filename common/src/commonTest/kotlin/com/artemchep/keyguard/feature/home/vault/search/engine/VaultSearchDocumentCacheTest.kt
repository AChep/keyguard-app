package com.artemchep.keyguard.feature.home.vault.search.engine

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class VaultSearchDocumentCacheTest {
    private val documentIndexer = VaultSearchDocumentIndexer(DefaultSearchTokenizer())

    @Test
    fun `reconcile preserves ids while adding and removing documents`() {
        val alpha = createSecret(id = "alpha", name = "Alpha")
        val beta = createSecret(id = "beta", name = "Beta")
        val gamma = createSecret(id = "gamma", name = "Gamma")
        val initial =
            reconcile(
                items = listOf(alpha, beta),
                dataRevCounters = mapOf(alpha.id to 0L, beta.id to 0L),
            )

        assertEquals(0, initial.reusedDocumentCount)
        assertEquals(2, initial.rebuiltDocumentCount)
        assertEquals(0, initial.removedDocumentCount)
        assertTrue(initial.hasCorpusChanges)
        val betaDocId =
            initial.documentsBySourceId
                .getValue(beta.id)
                .buildResult.document.docId

        val updated =
            reconcile(
                previous = initial.asCachedCorpusState(),
                items = listOf(beta, gamma),
                dataRevCounters = mapOf(beta.id to 0L, gamma.id to 0L),
            )

        assertEquals(1, updated.reusedDocumentCount)
        assertEquals(1, updated.rebuiltDocumentCount)
        assertEquals(1, updated.removedDocumentCount)
        assertEquals(
            betaDocId,
            updated.documentsBySourceId
                .getValue(beta.id)
                .buildResult.document.docId,
        )
        assertEquals(
            initial.nextDocId,
            updated.documentsBySourceId
                .getValue(gamma.id)
                .buildResult.document.docId,
        )
        assertEquals(initial.nextDocId + 1, updated.nextDocId)
    }

    @Test
    fun `reconcile treats reordering as an unchanged corpus`() {
        val alpha = createSecret(id = "alpha", name = "Alpha")
        val beta = createSecret(id = "beta", name = "Beta")
        val revisions = mapOf(alpha.id to 0L, beta.id to 0L)
        val initial =
            reconcile(
                items = listOf(alpha, beta),
                dataRevCounters = revisions,
            )

        val reordered =
            reconcile(
                previous = initial.asCachedCorpusState(),
                items = listOf(beta, alpha),
                dataRevCounters = revisions,
            )

        assertEquals(2, reordered.reusedDocumentCount)
        assertEquals(0, reordered.rebuiltDocumentCount)
        assertEquals(0, reordered.removedDocumentCount)
        assertFalse(reordered.hasCorpusChanges)
        assertEquals(listOf(beta.id, alpha.id), reordered.documentsBySourceId.keys.toList())
        assertEquals(
            initial.documentsBySourceId
                .getValue(alpha.id)
                .buildResult.document.docId,
            reordered.documentsBySourceId
                .getValue(alpha.id)
                .buildResult.document.docId,
        )
        assertEquals(
            initial.documentsBySourceId
                .getValue(beta.id)
                .buildResult.document.docId,
            reordered.documentsBySourceId
                .getValue(beta.id)
                .buildResult.document.docId,
        )
    }

    @Test
    fun `search fingerprint changes when an indexed bank account field changes`() {
        val bankAccount =
            DSecret.BankAccount(
                bankName = "Example Bank",
                nameOnAccount = "Jane Doe",
                accountNumber = "000123456789",
                routingNumber = "110000000",
                branchNumber = "0042",
                swiftCode = "EXAMPLEXXX",
                iban = "DE89370400440532013000",
                bankContactPhone = "+1 555 0100",
            )
        val secret =
            createSecret(
                id = "bank",
                type = DSecret.Type.BankAccount,
            ).copy(bankAccount = bankAccount)
        val fingerprint = searchFingerprint(secret)

        listOf(
            bankAccount.copy(bankName = "Other Bank"),
            bankAccount.copy(nameOnAccount = "Fixture Holder"),
            bankAccount.copy(accountNumber = "000987654321"),
            bankAccount.copy(routingNumber = "011000015"),
            bankAccount.copy(branchNumber = "0043"),
            bankAccount.copy(swiftCode = "OTHERXXX"),
            bankAccount.copy(iban = "GB82WEST12345698765432"),
            bankAccount.copy(bankContactPhone = "+1 555 0199"),
        ).forEach { changed ->
            assertNotEquals(
                fingerprint,
                searchFingerprint(secret.copy(bankAccount = changed)),
                changed.toString(),
            )
        }
    }

    @Test
    fun `search fingerprint changes when an indexed driver's license field changes`() {
        val driversLicense =
            DSecret.DriversLicense(
                firstName = "Jane",
                middleName = "Q",
                lastName = "Doe",
                licenseNumber = "L0246813",
                issuingCountry = "US",
                issuingState = "CA",
                issuingAuthority = "DMV",
                licenseClass = "C",
            )
        val secret =
            createSecret(
                id = "license",
                type = DSecret.Type.DriversLicense,
            ).copy(driversLicense = driversLicense)
        val fingerprint = searchFingerprint(secret)

        listOf(
            driversLicense.copy(firstName = "John"),
            driversLicense.copy(middleName = "R"),
            driversLicense.copy(lastName = "Roe"),
            driversLicense.copy(licenseNumber = "D7654321"),
            driversLicense.copy(issuingCountry = "CA"),
            driversLicense.copy(issuingState = "NY"),
            driversLicense.copy(issuingAuthority = "DOT"),
            driversLicense.copy(licenseClass = "A"),
        ).forEach { changed ->
            assertNotEquals(
                fingerprint,
                searchFingerprint(secret.copy(driversLicense = changed)),
                changed.toString(),
            )
        }
    }

    @Test
    fun `search fingerprint changes when an indexed passport field changes`() {
        val passport =
            DSecret.Passport(
                surname = "Holder",
                givenName = "Fixture",
                sex = "X",
                birthPlace = "Fixture City",
                nationality = "Dutch",
                issuingCountry = "NL",
                passportNumber = "0F1234567",
                passportType = "P",
                nationalIdentificationNumber = "000123456",
                issuingAuthority = "Fixture Passport Office",
            )
        val secret =
            createSecret(
                id = "passport",
                type = DSecret.Type.Passport,
            ).copy(passport = passport)
        val fingerprint = searchFingerprint(secret)

        listOf(
            passport.copy(surname = "Sample"),
            passport.copy(givenName = "Sample"),
            passport.copy(sex = "F"),
            passport.copy(birthPlace = "Sample Town"),
            passport.copy(nationality = "Belgian"),
            passport.copy(issuingCountry = "BE"),
            passport.copy(passportNumber = "P0246813"),
            passport.copy(passportType = "D"),
            passport.copy(nationalIdentificationNumber = "000654321"),
            passport.copy(issuingAuthority = "Sample Passport Office"),
        ).forEach { changed ->
            assertNotEquals(
                fingerprint,
                searchFingerprint(secret.copy(passport = changed)),
                changed.toString(),
            )
        }
    }

    private fun reconcile(
        previous: CachedCorpusState = CachedCorpusState(),
        items: List<DSecret>,
        dataRevCounters: Map<String, Long>,
    ): DocumentCacheUpdate =
        reconcileDocuments(
            previous = previous,
            items = items,
            dataRevCounters = dataRevCounters,
            fingerprintOf = ::searchFingerprint,
            buildDocument = documentIndexer::build,
        )

    private fun DocumentCacheUpdate.asCachedCorpusState(): CachedCorpusState =
        CachedCorpusState(
            nextDocId = nextDocId,
            documentsBySourceId = documentsBySourceId,
        )
}
