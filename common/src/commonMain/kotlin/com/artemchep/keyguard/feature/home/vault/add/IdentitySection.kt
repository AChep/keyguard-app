package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.address1
import com.artemchep.keyguard.common.model.create.address2
import com.artemchep.keyguard.common.model.create.address3
import com.artemchep.keyguard.common.model.create.city
import com.artemchep.keyguard.common.model.create.company
import com.artemchep.keyguard.common.model.create.country
import com.artemchep.keyguard.common.model.create.email
import com.artemchep.keyguard.common.model.create.firstName
import com.artemchep.keyguard.common.model.create.identity
import com.artemchep.keyguard.common.model.create.lastName
import com.artemchep.keyguard.common.model.create.licenseNumber
import com.artemchep.keyguard.common.model.create.middleName
import com.artemchep.keyguard.common.model.create.passportNumber
import com.artemchep.keyguard.common.model.create.phone
import com.artemchep.keyguard.common.model.create.postalCode
import com.artemchep.keyguard.common.model.create.ssn
import com.artemchep.keyguard.common.model.create.state
import com.artemchep.keyguard.common.model.create.title
import com.artemchep.keyguard.common.model.create.username
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.*

internal val identityFields = listOf(
    VaultFieldSpec(
        "identity.title",
        Res.string.identity_title,
        CreateRequest.identity.title,
    ) { it.identity?.title },
    VaultFieldSpec(
        "identity.firstName",
        Res.string.identity_first_name,
        CreateRequest.identity.firstName,
        prefill = { fill, stored -> stored ?: fill.personName },
    ) { it.identity?.firstName },
    VaultFieldSpec(
        "identity.middleName",
        Res.string.identity_middle_name,
        CreateRequest.identity.middleName,
    ) { it.identity?.middleName },
    VaultFieldSpec(
        "identity.lastName",
        Res.string.identity_last_name,
        CreateRequest.identity.lastName,
    ) { it.identity?.lastName },
    VaultFieldSpec(
        "identity.address1",
        Res.string.address1,
        CreateRequest.identity.address1,
    ) { it.identity?.address1 },
    VaultFieldSpec(
        "identity.address2",
        Res.string.address2,
        CreateRequest.identity.address2,
    ) { it.identity?.address2 },
    VaultFieldSpec(
        "identity.address3",
        Res.string.address3,
        CreateRequest.identity.address3,
    ) { it.identity?.address3 },
    VaultFieldSpec(
        "identity.city",
        Res.string.city,
        CreateRequest.identity.city,
    ) { it.identity?.city },
    VaultFieldSpec(
        "identity.state",
        Res.string.state,
        CreateRequest.identity.state,
    ) { it.identity?.state },
    VaultFieldSpec(
        "identity.postalCode",
        Res.string.postal_code,
        CreateRequest.identity.postalCode,
    ) { it.identity?.postalCode },
    VaultFieldSpec(
        "identity.country",
        Res.string.country,
        CreateRequest.identity.country,
    ) { it.identity?.country },
    VaultFieldSpec(
        "identity.email",
        Res.string.email,
        CreateRequest.identity.email,
        VaultFieldSpec.Kind.Email,
        prefill = { fill, stored -> fill.email ?: stored },
    ) { it.identity?.email },
    VaultFieldSpec(
        "identity.phone",
        Res.string.phone_number,
        CreateRequest.identity.phone,
        VaultFieldSpec.Kind.Phone,
        prefill = { fill, stored -> fill.phone ?: stored },
    ) { it.identity?.phone },
    VaultFieldSpec(
        "identity.ssn",
        Res.string.ssn,
        CreateRequest.identity.ssn,
    ) { it.identity?.ssn },
    VaultFieldSpec(
        "identity.username",
        Res.string.username,
        CreateRequest.identity.username,
        prefill = { fill, stored -> fill.username ?: stored },
    ) { it.identity?.username },
    VaultFieldSpec(
        "identity.company",
        Res.string.company,
        CreateRequest.identity.company,
    ) { it.identity?.company },
    VaultFieldSpec(
        "identity.passportNumber",
        Res.string.passport_number,
        CreateRequest.identity.passportNumber,
        VaultFieldSpec.Kind.Code,
    ) { it.identity?.passportNumber },
    VaultFieldSpec(
        "identity.licenseNumber",
        Res.string.license_number,
        CreateRequest.identity.licenseNumber,
    ) { it.identity?.licenseNumber },
)

internal suspend fun RememberStateFlowScope.produceIdentitySection(
    form: VaultForm,
    args: AddRoute.Args,
): List<EditorItem> = buildList {
    for (field in identityFields) {
        when (field.id) {
            "identity.address1" -> add(EditorItem.Section(id = "identity.section.address"))
            "identity.email" -> add(EditorItem.Section(id = "identity.section.misc"))
        }
        addAll(textItems(form, args, field))
    }
}
