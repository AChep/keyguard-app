package com.artemchep.keyguard.common.service.imports.impl.keepass

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.KEEPASS_FILE_UPLOAD_MAX_BYTES
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.crypto.SshKeyImportService
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.ImportSkipReason
import com.artemchep.keyguard.common.service.imports.impl.ImportPlanBuilder
import com.artemchep.keyguard.common.service.imports.impl.bitwarden.importedSshKey
import com.artemchep.keyguard.common.service.imports.impl.importedTotpOrCount
import com.artemchep.keyguard.common.service.imports.impl.item
import com.artemchep.keyguard.common.service.imports.mapping.ImportedItemMeta
import com.artemchep.keyguard.common.service.imports.mapping.importedKeyguardTypeOrNull
import com.artemchep.keyguard.common.service.imports.mapping.importedLogin
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenTransportFields
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import kotlin.time.Instant
import kotlinx.collections.immutable.toPersistentList

/**
 * Plans the item a KeePass entry, already decoded into a [cipher], imports
 * as. What a new item can not carry is counted: the password history, an
 * environment the vault would not write, its references to other items, and
 * an attachment over the upload limit. The links to other items are dropped,
 * as they point at entries of the database, not at the imported items.
 */
internal fun ImportPlanBuilder.keePassItem(
    cipher: BitwardenCipher,
    now: Instant,
    folderKey: String?,
    trashed: Boolean,
    sshKeyImportService: SshKeyImportService,
) {
    val title = cipher.name
    // An entry that holds an environment or a GPG key is one of these types
    // already, so its own decoding stays as it is.
    val keyguard = importedKeyguardTypeOrNull(
        decoded = BitwardenTransportFields.Decoded(
            type = cipher.type,
            fields = cipher.fields,
            environment = cipher.environment,
            gpgKey = cipher.gpgKey,
        ),
    )
    if (keyguard == null) {
        skip(ImportSkipReason.Environment, title)
        return
    }
    skip(ImportSkipReason.EnvironmentReference, title, count = keyguard.clearedReferenceCount)
    skip(ImportSkipReason.PasswordHistory, title, count = cipher.passwordHistory.size)
    if (cipher.iconImage != null && cipher.iconImage.png == null) {
        skip(ImportSkipReason.ItemIcon, title)
    }

    val sshKey = importedSshKey(
        sshKey = cipher.sshKey.toCreateRequest(),
        title = title,
        type = keyguard.type,
        sshKeyImportService = sshKeyImportService,
    )
    val login = cipher.login
    item(
        meta = cipher.importedMeta(
            now = now,
            folderKey = folderKey,
            trashed = trashed,
        ),
        type = sshKey.type,
        fields = sshKey.fields + keyguard.fields.map(BitwardenCipher.Field::toDomain),
        attachments = plannedAttachments(cipher),
    ) {
        copy(
            customIcon = cipher.customIcon,
            iconImage = cipher.iconImage,
            fido2Credentials = login?.fido2Credentials.orEmpty()
                .map { it.toDomain() }
                .toPersistentList(),
            login = importedLogin(
                username = login?.username,
                password = login?.password,
                totp = importedTotpOrCount(login?.totp, title),
            ),
            card = cipher.card?.toCreateRequest() ?: CreateRequest.Card(),
            identity = cipher.identity?.toCreateRequest() ?: CreateRequest.Identity(),
            bankAccount = cipher.bankAccount?.toCreateRequest() ?: CreateRequest.BankAccount(),
            driversLicense = cipher.driversLicense?.toCreateRequest() ?: CreateRequest.DriversLicense(),
            passport = cipher.passport?.toCreateRequest() ?: CreateRequest.Passport(),
            sshKey = sshKey.sshKey,
            gpgKey = keyguard.gpgKey,
            environment = keyguard.environment,
        )
    }
}

private fun BitwardenCipher.importedMeta(
    now: Instant,
    folderKey: String?,
    trashed: Boolean,
) = ImportedItemMeta(
    now = now,
    title = name,
    note = notes,
    favorite = favorite,
    reprompt = reprompt == BitwardenCipher.RepromptType.Password,
    uris = login?.uris.orEmpty()
        .map { it.toDomain().let { uri -> uri.copy(uri = uri.uri.trim()) } }
        .filter { it.uri.isNotEmpty() },
    tags = tags.map { it.name },
    folderKey = folderKey,
    archived = archivedDate != null,
    trashed = trashed || deletedDate != null,
)

/**
 * The attachments of the [cipher], addressed by the URL the codec gives
 * them. One over the upload limit is counted.
 */
private fun ImportPlanBuilder.plannedAttachments(
    cipher: BitwardenCipher,
): List<ImportPlan.Attachment> = cipher.attachments.mapNotNull { attachment ->
    val remote = attachment as? BitwardenCipher.Attachment.Remote
    val ref = remote?.url
    // The vault does not stage a file over the upload limit.
    if (ref == null || remote.size > KEEPASS_FILE_UPLOAD_MAX_BYTES) {
        skip(ImportSkipReason.Attachment, cipher.name)
        return@mapNotNull null
    }
    ImportPlan.Attachment(
        ref = ref,
        name = remote.fileName,
        size = remote.size,
    )
}

private fun BitwardenCipher.SshKey?.toCreateRequest() = CreateRequest.SshKey(
    privateKey = this?.privateKey,
    publicKey = this?.publicKey,
    fingerprint = this?.fingerprint,
    certificate = this?.certificate,
    bookmarks = this?.bookmarks.orEmpty()
        .map { bookmark ->
            DSecret.SshKey.Bookmark(
                name = bookmark.name,
                url = bookmark.url,
            )
        }
        .toPersistentList(),
)

private fun BitwardenCipher.Card.toCreateRequest() = CreateRequest.Card(
    cardholderName = cardholderName,
    brand = brand,
    number = number,
    expMonth = expMonth,
    expYear = expYear,
    code = code,
)

private fun BitwardenCipher.Identity.toCreateRequest() = CreateRequest.Identity(
    title = title,
    firstName = firstName,
    middleName = middleName,
    lastName = lastName,
    address1 = address1,
    address2 = address2,
    address3 = address3,
    city = city,
    state = state,
    postalCode = postalCode,
    country = country,
    company = company,
    email = email,
    phone = phone,
    ssn = ssn,
    username = username,
    passportNumber = passportNumber,
    licenseNumber = licenseNumber,
)

private fun BitwardenCipher.BankAccount.toCreateRequest() = CreateRequest.BankAccount(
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

private fun BitwardenCipher.DriversLicense.toCreateRequest() = CreateRequest.DriversLicense(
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

private fun BitwardenCipher.Passport.toCreateRequest() = CreateRequest.Passport(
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
