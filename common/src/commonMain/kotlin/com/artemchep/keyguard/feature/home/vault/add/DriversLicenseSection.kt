package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.dateOfBirth
import com.artemchep.keyguard.common.model.create.driversLicense
import com.artemchep.keyguard.common.model.create.expirationDate
import com.artemchep.keyguard.common.model.create.firstName
import com.artemchep.keyguard.common.model.create.issueDate
import com.artemchep.keyguard.common.model.create.issuingAuthority
import com.artemchep.keyguard.common.model.create.issuingCountry
import com.artemchep.keyguard.common.model.create.issuingState
import com.artemchep.keyguard.common.model.create.lastName
import com.artemchep.keyguard.common.model.create.licenseClass
import com.artemchep.keyguard.common.model.create.licenseNumber
import com.artemchep.keyguard.common.model.create.middleName
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.*

internal val driversLicenseFields = listOf(
    VaultFieldSpec(
        "driversLicense.firstName",
        Res.string.identity_first_name,
        CreateRequest.driversLicense.firstName,
    ) { it.driversLicense?.firstName },
    VaultFieldSpec(
        "driversLicense.middleName",
        Res.string.identity_middle_name,
        CreateRequest.driversLicense.middleName,
    ) { it.driversLicense?.middleName },
    VaultFieldSpec(
        "driversLicense.lastName",
        Res.string.identity_last_name,
        CreateRequest.driversLicense.lastName,
    ) { it.driversLicense?.lastName },
    VaultFieldSpec(
        "driversLicense.licenseNumber",
        Res.string.license_number,
        CreateRequest.driversLicense.licenseNumber,
        VaultFieldSpec.Kind.Code,
    ) { it.driversLicense?.licenseNumber },
    VaultFieldSpec(
        "driversLicense.dateOfBirth",
        Res.string.date_of_birth,
        CreateRequest.driversLicense.dateOfBirth,
        VaultFieldSpec.Kind.Date,
    ) { it.driversLicense?.dateOfBirth },
    VaultFieldSpec(
        "driversLicense.issuingCountry",
        Res.string.issuing_country,
        CreateRequest.driversLicense.issuingCountry,
    ) { it.driversLicense?.issuingCountry },
    VaultFieldSpec(
        "driversLicense.issuingState",
        Res.string.drivers_license_issuing_state,
        CreateRequest.driversLicense.issuingState,
    ) { it.driversLicense?.issuingState },
    VaultFieldSpec(
        "driversLicense.issuingAuthority",
        Res.string.issuing_authority,
        CreateRequest.driversLicense.issuingAuthority,
    ) { it.driversLicense?.issuingAuthority },
    VaultFieldSpec(
        "driversLicense.issueDate",
        Res.string.issue_date,
        CreateRequest.driversLicense.issueDate,
        VaultFieldSpec.Kind.Date,
    ) { it.driversLicense?.issueDate },
    VaultFieldSpec(
        "driversLicense.expirationDate",
        Res.string.expiration_date,
        CreateRequest.driversLicense.expirationDate,
        VaultFieldSpec.Kind.Date,
    ) { it.driversLicense?.expirationDate },
    VaultFieldSpec(
        "driversLicense.licenseClass",
        Res.string.drivers_license_class,
        CreateRequest.driversLicense.licenseClass,
        VaultFieldSpec.Kind.Code,
    ) { it.driversLicense?.licenseClass },
)

internal suspend fun RememberStateFlowScope.produceDriversLicenseSection(
    form: VaultForm,
    args: AddRoute.Args,
    dateFormatter: DateFormatter,
): List<EditorItem> = driversLicenseFields.flatMap { field ->
    if (field.kind == VaultFieldSpec.Kind.Date) {
        listOf(dateItem(form, field, dateFormatter))
    } else {
        textItems(form, args, field)
    }
}
