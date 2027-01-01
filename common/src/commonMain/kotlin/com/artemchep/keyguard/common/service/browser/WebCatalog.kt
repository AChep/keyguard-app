package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString

/** Never serialize a DSecret. Only approved fields leave the owner, in catalog order. */
internal class WebPart(
    val label: String,
    val value: String,
    val concealed: Boolean,
    val file: DSecret.Attachment.Remote? = null,
    val kind: String? = null,
) {
    fun sameAs(other: WebPart) = label == other.label && value == other.value && concealed == other.concealed &&
        file == other.file && kind == other.kind
}

internal class WebCatalog {
    private val parts = mutableListOf<WebPart>()

    suspend fun build(item: DSecret): List<WebPart> {
        check(parts.isEmpty())
        field(Res.string.generic_name, item.name, "title")
        addTypedFields(item)
        field(Res.string.notes, item.notes, "notes", concealed = true)
        val uriKind = "login.uri".takeIf { item.type == DSecret.Type.Login }
        item.uris.forEach { field(Res.string.uri, it.uri, uriKind) }
        item.fields.forEach { custom ->
            val kind = when (custom.type) {
                DSecret.Field.Type.Linked -> return@forEach
                DSecret.Field.Type.Boolean -> "custom.boolean"
                DSecret.Field.Type.Hidden -> "custom.hidden"
                DSecret.Field.Type.Text -> "custom.text"
            }
            if (custom.value != null) {
                val label = custom.name?.takeIf { it.isNotBlank() } ?: getString(Res.string.custom_field)
                parts += WebPart(label, custom.value, custom.type == DSecret.Field.Type.Hidden, kind = kind)
            }
        }
        item.attachments.filterIsInstance<DSecret.Attachment.Remote>().forEach {
            parts += WebPart(it.fileName, "", false, it)
        }
        return parts.toList()
    }

    private suspend fun addTypedFields(item: DSecret) {
        when (item.type) {
            DSecret.Type.Login -> addLogin(item.login)
            DSecret.Type.Card -> addCard(item.card)
            DSecret.Type.Identity -> addIdentity(item.identity)
            DSecret.Type.SshKey -> addSshKey(item.sshKey)
            DSecret.Type.GpgKey -> addGpgKey(item.gpgKey)
            DSecret.Type.BankAccount -> addBankAccount(item.bankAccount)
            DSecret.Type.DriversLicense -> addDriversLicense(item.driversLicense)
            DSecret.Type.Passport -> addPassport(item.passport)
            DSecret.Type.SecureNote -> Unit
            DSecret.Type.Environment -> parts += item.environment.webParts()
            DSecret.Type.None -> error("Unsupported item")
        }
    }

    private suspend fun field(
        label: StringResource,
        value: String?,
        kind: String? = null,
        concealed: Boolean = false,
    ) {
        if (!value.isNullOrEmpty()) parts += WebPart(getString(label), value, concealed, kind = kind)
    }

    private suspend fun addLogin(source: DSecret.Login?) {
        val data = source ?: return
        field(Res.string.username, data.username, "login.username")
        field(Res.string.password, data.password, "login.password", concealed = true)
    }

    private suspend fun addCard(source: DSecret.Card?) {
        val data = source ?: return
        field(Res.string.cardholder_name, data.cardholderName, "card.cardholderName")
        field(Res.string.card_type, data.brand, "card.brand")
        field(Res.string.card_number, data.number, "card.number", concealed = true)
        // The item editor only has an expiry control. Keep start dates as literal fields.
        field(Res.string.card_valid_from_month, data.fromMonth)
        field(Res.string.card_valid_from_year, data.fromYear)
        field(Res.string.card_expiry_month, data.expMonth, "card.exp.month")
        field(Res.string.card_expiry_year, data.expYear, "card.exp.year")
        field(Res.string.card_cvv, data.code, "card.code", concealed = true)
    }

    private suspend fun addIdentity(source: DSecret.Identity?) {
        val data = source ?: return
        field(Res.string.identity_title, data.title, "identity.title")
        field(Res.string.identity_first_name, data.firstName, "identity.firstName")
        field(Res.string.identity_middle_name, data.middleName, "identity.middleName")
        field(Res.string.identity_last_name, data.lastName, "identity.lastName")
        field(Res.string.address1, data.address1, "identity.address1")
        field(Res.string.address2, data.address2, "identity.address2")
        field(Res.string.address3, data.address3, "identity.address3")
        field(Res.string.city, data.city, "identity.city")
        field(Res.string.state, data.state, "identity.state")
        field(Res.string.postal_code, data.postalCode, "identity.postalCode")
        field(Res.string.country, data.country, "identity.country")
        field(Res.string.company, data.company, "identity.company")
        field(Res.string.email, data.email, "identity.email")
        field(Res.string.phone, data.phone, "identity.phone")
        field(Res.string.ssn, data.ssn, "identity.ssn", concealed = true)
        field(Res.string.username, data.username, "identity.username")
        field(Res.string.passport_number, data.passportNumber, "identity.passportNumber", concealed = true)
        field(Res.string.license_number, data.licenseNumber, "identity.licenseNumber", concealed = true)
    }

    private suspend fun addSshKey(source: DSecret.SshKey?) {
        val data = source ?: return
        field(Res.string.public_key, data.publicKey)
        field(Res.string.fingerprint, data.fingerprint)
        field(Res.string.ssh_certificate, data.certificate)
    }

    private suspend fun addGpgKey(source: DSecret.GpgKey?) {
        val data = source ?: return
        field(Res.string.public_key, data.publicKeyArmored)
        field(Res.string.fingerprint, data.fingerprint)
    }

    private suspend fun addBankAccount(source: DSecret.BankAccount?) {
        val data = source ?: return
        field(Res.string.bank_account_bank_name, data.bankName, "bankAccount.bankName")
        field(Res.string.bank_account_name_on_account, data.nameOnAccount, "bankAccount.nameOnAccount")
        field(Res.string.bank_account_type, data.accountType, "bankAccount.accountType")
        field(Res.string.bank_account_number, data.accountNumber, "bankAccount.accountNumber", concealed = true)
        field(Res.string.bank_account_routing_number, data.routingNumber, "bankAccount.routingNumber")
        field(Res.string.bank_account_branch_number, data.branchNumber, "bankAccount.branchNumber")
        field(Res.string.bank_account_pin, data.pin, "bankAccount.pin", concealed = true)
        field(Res.string.bank_account_swift_code, data.swiftCode, "bankAccount.swiftCode")
        field(Res.string.bank_account_iban, data.iban, "bankAccount.iban", concealed = true)
        field(Res.string.bank_account_phone, data.bankContactPhone, "bankAccount.bankContactPhone")
    }

    private suspend fun addDriversLicense(source: DSecret.DriversLicense?) {
        val data = source ?: return
        field(Res.string.identity_first_name, data.firstName, "driversLicense.firstName")
        field(Res.string.identity_middle_name, data.middleName, "driversLicense.middleName")
        field(Res.string.identity_last_name, data.lastName, "driversLicense.lastName")
        field(Res.string.date_of_birth, data.dateOfBirth, "driversLicense.dateOfBirth")
        field(Res.string.license_number, data.licenseNumber, "driversLicense.licenseNumber", concealed = true)
        field(Res.string.issuing_country, data.issuingCountry, "driversLicense.issuingCountry")
        field(Res.string.drivers_license_issuing_state, data.issuingState, "driversLicense.issuingState")
        field(Res.string.issue_date, data.issueDate, "driversLicense.issueDate")
        field(Res.string.expiration_date, data.expirationDate, "driversLicense.expirationDate")
        field(Res.string.issuing_authority, data.issuingAuthority, "driversLicense.issuingAuthority")
        field(Res.string.drivers_license_class, data.licenseClass, "driversLicense.licenseClass")
    }

    private suspend fun addPassport(source: DSecret.Passport?) {
        val data = source ?: return
        field(Res.string.identity_last_name, data.surname, "passport.surname")
        field(Res.string.identity_first_name, data.givenName, "passport.givenName")
        field(Res.string.date_of_birth, data.dateOfBirth, "passport.dateOfBirth")
        field(Res.string.passport_sex, data.sex, "passport.sex")
        field(Res.string.passport_birth_place, data.birthPlace, "passport.birthPlace")
        field(Res.string.passport_nationality, data.nationality, "passport.nationality")
        field(Res.string.issuing_country, data.issuingCountry, "passport.issuingCountry")
        field(Res.string.passport_number, data.passportNumber, "passport.passportNumber", concealed = true)
        field(Res.string.passport_type, data.passportType, "passport.passportType")
        field(
            Res.string.passport_national_identification_number,
            data.nationalIdentificationNumber,
            "passport.nationalIdentificationNumber",
            concealed = true,
        )
        field(Res.string.issuing_authority, data.issuingAuthority, "passport.issuingAuthority")
        field(Res.string.issue_date, data.issueDate, "passport.issueDate")
        field(Res.string.expiration_date, data.expirationDate, "passport.expirationDate")
    }
}

private fun EnvironmentPayload?.webParts(): List<WebPart> {
    val payload = this as? EnvironmentPayload.Decoded ?: return emptyList()
    return payload.definition.variables.mapNotNull { variable ->
        val literal = variable.source as? EnvironmentValueSource.Literal ?: return@mapNotNull null
        WebPart(variable.name, literal.value, true)
    }
}
