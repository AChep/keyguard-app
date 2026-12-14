package com.artemchep.keyguard.provider.bitwarden.codec.blob

import com.artemchep.keyguard.common.util.to6DigitsNanosOfSecond
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FieldTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.LinkedIdTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SecureNoteTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.UriMatchTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.domain
import com.artemchep.keyguard.provider.bitwarden.entity.of
import com.artemchep.keyguard.provider.bitwarden.entity.serializer.IntEnum
import kotlin.enums.enumEntries
import kotlin.time.Instant

/**
 * The document that a Bitwarden account of encryption v2 seals for each item
 * of its own, instead of encrypting every field apart:
 *
 * ```
 * {"version": "1", "content": {name, notes, typeData: {type, ..}, fields, passwordHistory}}
 * ```
 *
 * The values are plain and named as in the JSON of a legacy item. `typeData`
 * holds the members of the item type that its `type` names. Enumerations are
 * integers, dates are RFC 3339 text, a missing member is `null` and an empty
 * list is left out.
 *
 * A date is read and written with microseconds at most, as the app keeps a
 * date of an item everywhere else. [carryOver] keeps the text of a date that
 * did not change, in whatever precision it was written.
 *
 * Members may be added to this version; one this app does not know is
 * ignored when it is read, and [carryOver] writes it back unchanged.
 */
@Suppress("TooManyFunctions")
internal object CipherBlob {
    private const val VERSION = "1"

    private const val TYPE_LOGIN = "login"
    private const val TYPE_CARD = "card"
    private const val TYPE_IDENTITY = "identity"
    private const val TYPE_SECURE_NOTE = "secureNote"
    private const val TYPE_SSH_KEY = "sshKey"
    private const val TYPE_BANK_ACCOUNT = "bankAccount"
    private const val TYPE_DRIVERS_LICENSE = "driversLicense"
    private const val TYPE_PASSPORT = "passport"

    private val TYPE = CborValue.Text("type")

    /**
     * Reads [document] into [cipher], which holds what an item keeps outside
     * of its document: the ids, the dates, the key and the attachments.
     */
    fun read(
        document: CborValue,
        cipher: BitwardenCipher,
    ): BitwardenCipher {
        val root = document as? CborValue.Map ?: malformed("document")
        val version = root.text("version")
        require(version == VERSION) { "The item uses the unsupported document version '$version'." }
        val content = root.map("content")
        val typeData = content.map("typeData")
        val common = cipher.copy(
            name = content.text("name"),
            notes = content.textOrNull("notes"),
            fields = content.maps("fields").map(::readField),
            passwordHistory = content.maps("passwordHistory").map(::readPasswordHistory),
            login = null,
            secureNote = null,
            card = null,
            identity = null,
            sshKey = null,
            bankAccount = null,
            driversLicense = null,
            passport = null,
        )
        // The type inside the document is authenticated, the one of the item is not.
        return when (val type = typeData.text("type")) {
            TYPE_LOGIN -> common.copy(
                type = BitwardenCipher.Type.Login,
                login = readLogin(typeData),
            )

            TYPE_CARD -> common.copy(
                type = BitwardenCipher.Type.Card,
                card = readCard(typeData),
            )

            TYPE_IDENTITY -> common.copy(
                type = BitwardenCipher.Type.Identity,
                identity = readIdentity(typeData),
            )

            TYPE_SECURE_NOTE -> common.copy(
                type = BitwardenCipher.Type.SecureNote,
                secureNote = BitwardenCipher.SecureNote(
                    type = enumOf<SecureNoteTypeEntity>(typeData.int("secureNoteType")).domain(),
                ),
            )

            TYPE_SSH_KEY -> common.copy(
                type = BitwardenCipher.Type.SshKey,
                sshKey = readSshKey(typeData),
            )

            TYPE_BANK_ACCOUNT -> common.copy(
                type = BitwardenCipher.Type.BankAccount,
                bankAccount = readBankAccount(typeData),
            )

            TYPE_DRIVERS_LICENSE -> common.copy(
                type = BitwardenCipher.Type.DriversLicense,
                driversLicense = readDriversLicense(typeData),
            )

            TYPE_PASSPORT -> common.copy(
                type = BitwardenCipher.Type.Passport,
                passport = readPassport(typeData),
            )

            else -> throw IllegalArgumentException("The item is of the unsupported type '$type'.")
        }
    }

    /**
     * Builds the document of [cipher], whose content is plain and shaped as it
     * goes on the wire: Keyguard's own data is in its custom fields.
     */
    fun build(cipher: BitwardenCipher): CborValue.Map {
        val content = buildList {
            add("name" to CborValue.Text(cipher.name.orEmpty()))
            add("notes" to text(cipher.notes))
            add("typeData" to buildTypeData(cipher))
            addList("fields", cipher.fields.map(::buildField))
            addList("passwordHistory", cipher.passwordHistory.map(::buildPasswordHistory))
        }
        return CborValue.map(
            "version" to CborValue.Text(VERSION),
            "content" to CborValue.map(*content.toTypedArray()),
        )
    }

    /**
     * Writes [fresh] over [base] and keeps everything that did not change
     * exactly as it was. [projected] is what [build] gives for [base] as it
     * was read, so whatever differs between it and [fresh] is a change, and
     * whatever [base] has beyond it is a member this app has no model for.
     *
     * An element of a list that changed is written anew, without the unknown
     * members it may have had. So is a member whose `type` changed, such as
     * the `typeData` of an item of another type: none of the members of the
     * old type are kept.
     */
    fun carryOver(
        base: CborValue,
        projected: CborValue,
        fresh: CborValue,
    ): CborValue = when {
        fresh == projected -> base

        base is CborValue.Map &&
            projected is CborValue.Map &&
            fresh is CborValue.Map &&
            projected.member(TYPE) == fresh.member(TYPE) ->
            carryOverMap(base, projected, fresh)

        base is CborValue.Array &&
            projected is CborValue.Array &&
            fresh is CborValue.Array &&
            base.items.size == projected.items.size ->
            carryOverArray(base, projected, fresh)

        else -> fresh
    }

    private fun carryOverMap(
        base: CborValue.Map,
        projected: CborValue.Map,
        fresh: CborValue.Map,
    ): CborValue.Map {
        val entries = mutableListOf<Pair<CborValue, CborValue>>()
        val written = mutableSetOf<CborValue>()
        for ((key, value) in base.entries) {
            val freshValue = fresh.entries.firstOrNull { it.first == key }?.second
            val projectedValue = projected.entries.firstOrNull { it.first == key }?.second
            when {
                freshValue != null -> {
                    written += key
                    entries += key to if (projectedValue != null) {
                        carryOver(value, projectedValue, freshValue)
                    } else {
                        freshValue
                    }
                }

                // The member was read and is not written anymore: it was removed.
                projectedValue != null -> Unit

                // A member this app has no model for.
                else -> entries += key to value
            }
        }
        fresh.entries.filterNotTo(entries) { it.first in written }
        return CborValue.Map(entries)
    }

    private fun CborValue.Map.member(key: CborValue): CborValue? =
        entries.firstOrNull { it.first == key }?.second

    private fun carryOverArray(
        base: CborValue.Array,
        projected: CborValue.Array,
        fresh: CborValue.Array,
    ): CborValue.Array {
        val unused = BooleanArray(projected.items.size) { true }
        val items = fresh.items.map { item ->
            val index = projected.items.indices
                .firstOrNull { unused[it] && projected.items[it] == item }
                ?: return@map item
            unused[index] = false
            base.items[index]
        }
        return CborValue.Array(items)
    }

    //
    // Read
    //

    private fun readField(field: CborValue.Map) = BitwardenCipher.Field(
        name = field.textOrNull("name"),
        value = field.textOrNull("value"),
        type = enumOf<FieldTypeEntity>(field.int("type")).domain(),
        linkedId = field.intOrNull("linkedId")
            ?.let { enumOf<LinkedIdTypeEntity>(it).domain() },
    )

    private fun readPasswordHistory(entry: CborValue.Map) = BitwardenCipher.Login.PasswordHistory(
        password = entry.text("password"),
        lastUsedDate = entry.instant("lastUsedDate"),
    )

    private fun readLogin(login: CborValue.Map) = BitwardenCipher.Login(
        username = login.textOrNull("username"),
        password = login.textOrNull("password"),
        passwordRevisionDate = login.instantOrNull("passwordRevisionDate"),
        uris = login.maps("uris").map { uri ->
            BitwardenCipher.Login.Uri(
                uri = uri.textOrNull("uri"),
                match = uri.intOrNull("match")
                    ?.let { enumOf<UriMatchTypeEntity>(it).domain() },
            )
        },
        totp = login.textOrNull("totp"),
        fido2Credentials = login.maps("fido2Credentials").map { credential ->
            BitwardenCipher.Login.Fido2Credentials(
                credentialId = credential.text("credentialId"),
                keyType = credential.text("keyType"),
                keyAlgorithm = credential.text("keyAlgorithm"),
                keyCurve = credential.textOrNull("keyCurve").orEmpty(),
                keyValue = credential.text("keyValue"),
                rpId = credential.text("rpId"),
                rpName = credential.textOrNull("rpName"),
                // A legacy item keeps both as text.
                counter = credential.int("counter").toString(),
                userHandle = credential.textOrNull("userHandle"),
                userName = credential.textOrNull("userName"),
                userDisplayName = credential.textOrNull("userDisplayName"),
                discoverable = credential.boolean("discoverable").toString(),
                creationDate = credential.instant("creationDate"),
            )
        },
    )

    private fun readCard(card: CborValue.Map) = BitwardenCipher.Card(
        cardholderName = card.textOrNull("cardholderName"),
        brand = card.textOrNull("brand"),
        number = card.textOrNull("number"),
        expMonth = card.textOrNull("expMonth"),
        expYear = card.textOrNull("expYear"),
        code = card.textOrNull("code"),
    )

    private fun readIdentity(identity: CborValue.Map) = BitwardenCipher.Identity(
        title = identity.textOrNull("title"),
        firstName = identity.textOrNull("firstName"),
        middleName = identity.textOrNull("middleName"),
        lastName = identity.textOrNull("lastName"),
        address1 = identity.textOrNull("address1"),
        address2 = identity.textOrNull("address2"),
        address3 = identity.textOrNull("address3"),
        city = identity.textOrNull("city"),
        state = identity.textOrNull("state"),
        postalCode = identity.textOrNull("postalCode"),
        country = identity.textOrNull("country"),
        company = identity.textOrNull("company"),
        email = identity.textOrNull("email"),
        phone = identity.textOrNull("phone"),
        ssn = identity.textOrNull("ssn"),
        username = identity.textOrNull("username"),
        passportNumber = identity.textOrNull("passportNumber"),
        licenseNumber = identity.textOrNull("licenseNumber"),
    )

    private fun readBankAccount(bankAccount: CborValue.Map) = BitwardenCipher.BankAccount(
        bankName = bankAccount.textOrNull("bankName"),
        nameOnAccount = bankAccount.textOrNull("nameOnAccount"),
        accountType = bankAccount.textOrNull("accountType"),
        accountNumber = bankAccount.textOrNull("accountNumber"),
        routingNumber = bankAccount.textOrNull("routingNumber"),
        branchNumber = bankAccount.textOrNull("branchNumber"),
        pin = bankAccount.textOrNull("pin"),
        swiftCode = bankAccount.textOrNull("swiftCode"),
        iban = bankAccount.textOrNull("iban"),
        bankContactPhone = bankAccount.textOrNull("bankContactPhone"),
    )

    private fun readSshKey(sshKey: CborValue.Map) = BitwardenCipher.SshKey(
        privateKey = sshKey.text("privateKey"),
        publicKey = sshKey.text("publicKey"),
        fingerprint = sshKey.text("fingerprint"),
    )

    private fun readDriversLicense(driversLicense: CborValue.Map) = BitwardenCipher.DriversLicense(
        firstName = driversLicense.textOrNull("firstName"),
        middleName = driversLicense.textOrNull("middleName"),
        lastName = driversLicense.textOrNull("lastName"),
        dateOfBirth = driversLicense.textOrNull("dateOfBirth"),
        licenseNumber = driversLicense.textOrNull("licenseNumber"),
        issuingCountry = driversLicense.textOrNull("issuingCountry"),
        issuingState = driversLicense.textOrNull("issuingState"),
        issueDate = driversLicense.textOrNull("issueDate"),
        expirationDate = driversLicense.textOrNull("expirationDate"),
        issuingAuthority = driversLicense.textOrNull("issuingAuthority"),
        licenseClass = driversLicense.textOrNull("licenseClass"),
    )

    private fun readPassport(passport: CborValue.Map) = BitwardenCipher.Passport(
        surname = passport.textOrNull("surname"),
        givenName = passport.textOrNull("givenName"),
        dateOfBirth = passport.textOrNull("dateOfBirth"),
        sex = passport.textOrNull("sex"),
        birthPlace = passport.textOrNull("birthPlace"),
        nationality = passport.textOrNull("nationality"),
        issuingCountry = passport.textOrNull("issuingCountry"),
        passportNumber = passport.textOrNull("passportNumber"),
        passportType = passport.textOrNull("passportType"),
        nationalIdentificationNumber = passport.textOrNull("nationalIdentificationNumber"),
        issuingAuthority = passport.textOrNull("issuingAuthority"),
        issueDate = passport.textOrNull("issueDate"),
        expirationDate = passport.textOrNull("expirationDate"),
    )

    //
    // Build
    //

    private fun buildTypeData(cipher: BitwardenCipher): CborValue.Map =
        when (val type = CipherTypeEntity.of(cipher.type)) {
            CipherTypeEntity.Login -> buildLogin(
                cipher.login ?: BitwardenCipher.Login(uris = emptyList()),
            )

            CipherTypeEntity.Card -> buildCard(cipher.card ?: BitwardenCipher.Card())
            CipherTypeEntity.Identity -> buildIdentity(cipher.identity ?: BitwardenCipher.Identity())

            // An environment and a GPG key are secure notes that carry
            // their data in the custom fields.
            CipherTypeEntity.SecureNote -> CborValue.map(
                "type" to CborValue.Text(TYPE_SECURE_NOTE),
                "secureNoteType" to integer(
                    SecureNoteTypeEntity.of(
                        cipher.secureNote?.type ?: BitwardenCipher.SecureNote.Type.Generic,
                    ).int,
                ),
            )

            CipherTypeEntity.SshKey -> CborValue.map(
                "type" to CborValue.Text(TYPE_SSH_KEY),
                "privateKey" to CborValue.Text(cipher.sshKey?.privateKey.orEmpty()),
                "publicKey" to CborValue.Text(cipher.sshKey?.publicKey.orEmpty()),
                "fingerprint" to CborValue.Text(cipher.sshKey?.fingerprint.orEmpty()),
            )

            CipherTypeEntity.BankAccount -> buildBankAccount(
                cipher.bankAccount ?: BitwardenCipher.BankAccount(),
            )

            CipherTypeEntity.DriversLicense -> buildDriversLicense(
                cipher.driversLicense ?: BitwardenCipher.DriversLicense(),
            )

            CipherTypeEntity.Passport -> buildPassport(
                cipher.passport ?: BitwardenCipher.Passport(),
            )

            CipherTypeEntity.Unknown -> throw IllegalArgumentException(
                "The item is of the unsupported type '$type'.",
            )
        }

    private fun buildLogin(login: BitwardenCipher.Login): CborValue.Map {
        val entries = buildList {
            add("type" to CborValue.Text(TYPE_LOGIN))
            add("username" to text(login.username))
            add("password" to text(login.password))
            add("passwordRevisionDate" to instant(login.passwordRevisionDate))
            addList("uris", login.uris.map(::buildUri))
            add("totp" to text(login.totp))
            addList("fido2Credentials", login.fido2Credentials.map(::buildFido2Credential))
        }
        return CborValue.map(*entries.toTypedArray())
    }

    private fun buildUri(uri: BitwardenCipher.Login.Uri) = CborValue.map(
        "uri" to text(uri.uri),
        "match" to (uri.match?.let { integer(UriMatchTypeEntity.of(it).int) } ?: CborValue.Null),
    )

    private fun buildFido2Credential(
        credential: BitwardenCipher.Login.Fido2Credentials,
    ) = CborValue.map(
        "credentialId" to CborValue.Text(credential.credentialId.orEmpty()),
        "keyType" to CborValue.Text(credential.keyType),
        "keyAlgorithm" to CborValue.Text(credential.keyAlgorithm),
        "keyCurve" to CborValue.Text(credential.keyCurve),
        "keyValue" to CborValue.Text(credential.keyValue),
        "rpId" to CborValue.Text(credential.rpId),
        "userHandle" to text(credential.userHandle),
        "userName" to text(credential.userName),
        // A counter that is not a number is written as zero.
        "counter" to CborValue.Integer(credential.counter.toULongOrNull() ?: 0uL),
        "rpName" to text(credential.rpName),
        "userDisplayName" to text(credential.userDisplayName),
        "discoverable" to CborValue.of(credential.discoverable == "true"),
        "creationDate" to date(credential.creationDate),
    )

    private fun buildCard(card: BitwardenCipher.Card) = CborValue.map(
        "type" to CborValue.Text(TYPE_CARD),
        "cardholderName" to text(card.cardholderName),
        "expMonth" to text(card.expMonth),
        "expYear" to text(card.expYear),
        "code" to text(card.code),
        "brand" to text(card.brand),
        "number" to text(card.number),
    )

    private fun buildIdentity(identity: BitwardenCipher.Identity) = CborValue.map(
        "type" to CborValue.Text(TYPE_IDENTITY),
        "title" to text(identity.title),
        "firstName" to text(identity.firstName),
        "middleName" to text(identity.middleName),
        "lastName" to text(identity.lastName),
        "address1" to text(identity.address1),
        "address2" to text(identity.address2),
        "address3" to text(identity.address3),
        "city" to text(identity.city),
        "state" to text(identity.state),
        "postalCode" to text(identity.postalCode),
        "country" to text(identity.country),
        "company" to text(identity.company),
        "email" to text(identity.email),
        "phone" to text(identity.phone),
        "ssn" to text(identity.ssn),
        "username" to text(identity.username),
        "passportNumber" to text(identity.passportNumber),
        "licenseNumber" to text(identity.licenseNumber),
    )

    private fun buildBankAccount(bankAccount: BitwardenCipher.BankAccount) = CborValue.map(
        "type" to CborValue.Text(TYPE_BANK_ACCOUNT),
        "bankName" to text(bankAccount.bankName),
        "nameOnAccount" to text(bankAccount.nameOnAccount),
        "accountType" to text(bankAccount.accountType),
        "accountNumber" to text(bankAccount.accountNumber),
        "routingNumber" to text(bankAccount.routingNumber),
        "branchNumber" to text(bankAccount.branchNumber),
        "pin" to text(bankAccount.pin),
        "swiftCode" to text(bankAccount.swiftCode),
        "iban" to text(bankAccount.iban),
        "bankContactPhone" to text(bankAccount.bankContactPhone),
    )

    private fun buildDriversLicense(driversLicense: BitwardenCipher.DriversLicense) = CborValue.map(
        "type" to CborValue.Text(TYPE_DRIVERS_LICENSE),
        "firstName" to text(driversLicense.firstName),
        "middleName" to text(driversLicense.middleName),
        "lastName" to text(driversLicense.lastName),
        "dateOfBirth" to text(driversLicense.dateOfBirth),
        "licenseNumber" to text(driversLicense.licenseNumber),
        "issuingCountry" to text(driversLicense.issuingCountry),
        "issuingState" to text(driversLicense.issuingState),
        "issueDate" to text(driversLicense.issueDate),
        "expirationDate" to text(driversLicense.expirationDate),
        "issuingAuthority" to text(driversLicense.issuingAuthority),
        "licenseClass" to text(driversLicense.licenseClass),
    )

    private fun buildPassport(passport: BitwardenCipher.Passport) = CborValue.map(
        "type" to CborValue.Text(TYPE_PASSPORT),
        "surname" to text(passport.surname),
        "givenName" to text(passport.givenName),
        "dateOfBirth" to text(passport.dateOfBirth),
        "sex" to text(passport.sex),
        "birthPlace" to text(passport.birthPlace),
        "nationality" to text(passport.nationality),
        "issuingCountry" to text(passport.issuingCountry),
        "passportNumber" to text(passport.passportNumber),
        "passportType" to text(passport.passportType),
        "nationalIdentificationNumber" to text(passport.nationalIdentificationNumber),
        "issuingAuthority" to text(passport.issuingAuthority),
        "issueDate" to text(passport.issueDate),
        "expirationDate" to text(passport.expirationDate),
    )

    private fun buildField(field: BitwardenCipher.Field) = CborValue.map(
        "name" to text(field.name),
        "value" to text(field.value),
        "type" to integer(FieldTypeEntity.of(field.type).int),
        "linkedId" to (
            field.linkedId?.let { integer(LinkedIdTypeEntity.of(it).int) } ?: CborValue.Null
            ),
    )

    private fun buildPasswordHistory(entry: BitwardenCipher.Login.PasswordHistory) = CborValue.map(
        "password" to CborValue.Text(entry.password),
        // The document always holds a date; the epoch stands for none, as it
        // does when the app tells password history entries apart.
        "lastUsedDate" to date(entry.lastUsedDate ?: Instant.fromEpochSeconds(0)),
    )

    private fun text(value: String?): CborValue =
        value?.let(CborValue::Text) ?: CborValue.Null

    private fun date(value: Instant): CborValue =
        CborValue.Text(value.to6DigitsNanosOfSecond().toString())

    private fun instant(value: Instant?): CborValue =
        value?.let(::date) ?: CborValue.Null

    private fun integer(value: Int): CborValue = CborValue.of(value.toLong())

    /** An empty list is left out of the document. */
    private fun MutableList<Pair<String, CborValue>>.addList(
        name: String,
        items: List<CborValue>,
    ) {
        if (items.isNotEmpty()) add(name to CborValue.Array(items))
    }

    //
    // Values
    //

    private fun CborValue.Map.text(name: String): String =
        (get(name) as? CborValue.Text)?.value ?: malformed(name)

    private fun CborValue.Map.textOrNull(name: String): String? =
        when (val value = get(name)) {
            null, CborValue.Null -> null
            is CborValue.Text -> value.value
            else -> malformed(name)
        }

    private fun CborValue.Map.int(name: String): Long =
        intOrNull(name) ?: malformed(name)

    private fun CborValue.Map.intOrNull(name: String): Long? =
        when (val value = get(name)) {
            null, CborValue.Null -> null

            is CborValue.Integer -> {
                if (value.value > Long.MAX_VALUE.toULong()) malformed(name)
                if (value.negative) -1 - value.value.toLong() else value.value.toLong()
            }

            else -> malformed(name)
        }

    private fun CborValue.Map.boolean(name: String): Boolean =
        when (get(name)) {
            CborValue.True -> true
            CborValue.False -> false
            else -> malformed(name)
        }

    private fun CborValue.Map.instant(name: String): Instant =
        instantOrNull(name) ?: malformed(name)

    private fun CborValue.Map.instantOrNull(name: String): Instant? =
        textOrNull(name)?.let { text ->
            runCatching { Instant.parse(text).to6DigitsNanosOfSecond() }
                .getOrElse { malformed(name) }
        }

    private fun CborValue.Map.map(name: String): CborValue.Map =
        get(name) as? CborValue.Map ?: malformed(name)

    /** A list of members; a list that is left out is empty. */
    private fun CborValue.Map.maps(name: String): List<CborValue.Map> =
        when (val value = get(name)) {
            null, CborValue.Null -> emptyList()
            is CborValue.Array -> value.items.map { it as? CborValue.Map ?: malformed(name) }
            else -> malformed(name)
        }

    private inline fun <reified T> enumOf(value: Long): T where T : Enum<T>, T : IntEnum =
        enumEntries<T>().firstOrNull { it.int.toLong() == value }
            ?: throw IllegalArgumentException(
                "The item has the unsupported ${T::class.simpleName} value $value.",
            )

    private fun malformed(name: String): Nothing =
        throw IllegalArgumentException("The item has a malformed '$name'.")
}
