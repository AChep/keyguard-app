package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.export.impl.JsonExportServiceImpl
import com.artemchep.keyguard.feature.imports.ImportState
import com.artemchep.keyguard.feature.imports.toUiCounts
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

/**
 * A bank account imports as a bank account, with every value as written: an
 * account number keeps its leading zeros and an account type Keyguard does not
 * list stays as it is.
 */
class BitwardenJsonBankAccountImportTest {
    @Test
    fun `a bank account imports with all its values`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"id": "b1", "type": 6, "name": "Savings", "notes": "note",
                   "fields": [{"name": "Extra", "value": "1", "type": 0}],
                   "bankAccount": {
                     "bankName": "Bank",
                     "nameOnAccount": "Alice",
                     "accountType": "Joint savings",
                     "accountNumber": "000123",
                     "routingNumber": "011000015",
                     "branchNumber": "0042",
                     "pin": "0007",
                     "swiftCode": "DEUTDEFF",
                     "iban": "DE89370400440532013000",
                     "bankContactPhone": "+1 555 0100"
                   }},
                  {"id": "l1", "type": 1, "name": "Site", "login": {"username": "u", "password": "p"}}
                ]}
            """.trimIndent(),
        )
        plan.assertVaultStorable()
        val request = plan.items
            .single { it.request.title == "Savings" }
            .request
        assertEquals(DSecret.Type.BankAccount, request.type)
        assertEquals("note", request.note)
        assertEquals(listOf("Extra"), request.fields.map { it.name })
        assertEquals(ALL_VALUES, request.bankAccount)
        assertEquals(importSkips(), plan.skips)
        assertEquals(
            ImportState.Counts(
                loginCount = 1,
                bankAccountCount = 1,
            ),
            plan.toUiCounts(),
        )
    }

    @Test
    fun `a bank account without some values imports with the ones it has`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"id": "b1", "type": 6, "name": "Partial", "bankAccount": {"accountNumber": "000123"}},
                  {"id": "b2", "type": 6, "name": "Empty"}
                ]}
            """.trimIndent(),
        )
        plan.assertVaultStorable()
        val byTitle = plan.items.associate { it.request.title to it.request }
        assertEquals(DSecret.Type.BankAccount, byTitle.getValue("Partial").type)
        assertEquals(
            CreateRequest.BankAccount(accountNumber = "000123"),
            byTitle.getValue("Partial").bankAccount,
        )
        assertEquals(DSecret.Type.BankAccount, byTitle.getValue("Empty").type)
        assertEquals(CreateRequest.BankAccount(), byTitle.getValue("Empty").bankAccount)
        assertEquals(importSkips(), plan.skips)
    }

    @Test
    fun `a keyguard export of a bank account imports back with all its values`() = runTest {
        val exported = JsonExportServiceImpl(Json).export(
            organizations = emptyList(),
            collections = emptyList(),
            folders = emptyList(),
            ciphers = listOf(
                createSecret(
                    id = "bank",
                    name = "Savings",
                    type = DSecret.Type.BankAccount,
                ).copy(
                    bankAccount = ALL_SECRET_VALUES,
                ),
                createSecret(
                    id = "login",
                    name = "Login",
                    login = DSecret.Login(username = "u", password = "p"),
                ),
            ),
        )

        val plan = parseImportPlan(ImportFormatId.Bitwarden, exported)
        plan.assertVaultStorable()
        assertEquals(setOf("Savings", "Login"), plan.items.map { it.request.title }.toSet())
        val request = plan.items
            .single { it.request.title == "Savings" }
            .request
        assertEquals(DSecret.Type.BankAccount, request.type)
        assertEquals(ALL_VALUES, request.bankAccount)
        assertEquals(importSkips(), plan.skips)
    }
}

private val ALL_VALUES = CreateRequest.BankAccount(
    bankName = "Bank",
    nameOnAccount = "Alice",
    accountType = "Joint savings",
    accountNumber = "000123",
    routingNumber = "011000015",
    branchNumber = "0042",
    pin = "0007",
    swiftCode = "DEUTDEFF",
    iban = "DE89370400440532013000",
    bankContactPhone = "+1 555 0100",
)

private val ALL_SECRET_VALUES = DSecret.BankAccount(
    bankName = ALL_VALUES.bankName,
    nameOnAccount = ALL_VALUES.nameOnAccount,
    accountType = ALL_VALUES.accountType,
    accountNumber = ALL_VALUES.accountNumber,
    routingNumber = ALL_VALUES.routingNumber,
    branchNumber = ALL_VALUES.branchNumber,
    pin = ALL_VALUES.pin,
    swiftCode = ALL_VALUES.swiftCode,
    iban = ALL_VALUES.iban,
    bankContactPhone = ALL_VALUES.bankContactPhone,
)
