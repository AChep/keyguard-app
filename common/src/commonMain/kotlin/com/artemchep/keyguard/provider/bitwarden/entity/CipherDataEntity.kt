package com.artemchep.keyguard.provider.bitwarden.entity

import kotlin.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

private const val FORMAT_VERSION_KEY = "format_version"
private const val WRAPPED_CEK_KEY = "wrapped_cek"
private const val ENVELOPE_KEY = "envelope"

/**
 * The data of a cipher. It holds the content of the item once more, or in an
 * account of encryption v2 all of it, as one sealed document.
 */
sealed interface CipherData

@Serializable
data class CipherDataEntity(
    @JsonNames("name")
    @SerialName("Name")
    val name: String? = null,
    @JsonNames("notes")
    @SerialName("Notes")
    val notes: String? = null,
    @JsonNames("fields")
    @SerialName("Fields")
    val fields: List<FieldEntity>? = null,
    @JsonNames("passwordHistory")
    @SerialName("PasswordHistory")
    val passwordHistory: List<PasswordHistoryEntity>? = null,

    // Login
    @JsonNames("uris")
    @SerialName("Uris")
    val uris: List<LoginUriEntity>? = null,
    @JsonNames("username")
    @SerialName("Username")
    val username: String? = null,
    @JsonNames("password")
    @SerialName("Password")
    val password: String? = null,
    @JsonNames("passwordRevisionDate")
    @SerialName("PasswordRevisionDate")
    val passwordRevisionDate: Instant? = null,
    @JsonNames("totp")
    @SerialName("Totp")
    val totp: String? = null,
    @JsonNames("fido2Credentials")
    @SerialName("Fido2Credentials")
    val fido2Credentials: List<LoginFido2CredentialsEntity>? = null,

    // Secure note
    @JsonNames("type")
    @SerialName("Type")
    val secureNoteType: SecureNoteTypeEntity? = null,

    // Card
    @JsonNames("cardholderName")
    @SerialName("CardholderName")
    val cardholderName: String? = null,
    @JsonNames("brand")
    @SerialName("Brand")
    val brand: String? = null,
    @JsonNames("number")
    @SerialName("Number")
    val number: String? = null,
    @JsonNames("expMonth")
    @SerialName("ExpMonth")
    val expMonth: String? = null,
    @JsonNames("expYear")
    @SerialName("ExpYear")
    val expYear: String? = null,
    @JsonNames("code")
    @SerialName("Code")
    val code: String? = null,

    // Identity
    @JsonNames("title")
    @SerialName("Title")
    val title: String? = null,
    @JsonNames("firstName")
    @SerialName("FirstName")
    val firstName: String? = null,
    @JsonNames("middleName")
    @SerialName("MiddleName")
    val middleName: String? = null,
    @JsonNames("lastName")
    @SerialName("LastName")
    val lastName: String? = null,
    @JsonNames("address1")
    @SerialName("Address1")
    val address1: String? = null,
    @JsonNames("address2")
    @SerialName("Address2")
    val address2: String? = null,
    @JsonNames("address3")
    @SerialName("Address3")
    val address3: String? = null,
    @JsonNames("city")
    @SerialName("City")
    val city: String? = null,
    @JsonNames("state")
    @SerialName("State")
    val state: String? = null,
    @JsonNames("postalCode")
    @SerialName("PostalCode")
    val postalCode: String? = null,
    @JsonNames("country")
    @SerialName("Country")
    val country: String? = null,
    @JsonNames("company")
    @SerialName("Company")
    val company: String? = null,
    @JsonNames("email")
    @SerialName("Email")
    val email: String? = null,
    @JsonNames("phone")
    @SerialName("Phone")
    val phone: String? = null,
    @JsonNames("ssn")
    @SerialName("SSN")
    val ssn: String? = null,
    @JsonNames("passportNumber")
    @SerialName("PassportNumber")
    val passportNumber: String? = null,
    @JsonNames("licenseNumber")
    @SerialName("LicenseNumber")
    val licenseNumber: String? = null,

    // SSH key
    @JsonNames("privateKey")
    @SerialName("PrivateKey")
    val privateKey: String? = null,
    @JsonNames("publicKey")
    @SerialName("PublicKey")
    val publicKey: String? = null,
    @JsonNames("keyFingerprint")
    @SerialName("KeyFingerprint")
    val keyFingerprint: String? = null,

    // Bank account
    @JsonNames("bankName")
    @SerialName("BankName")
    val bankName: String? = null,
    @JsonNames("nameOnAccount")
    @SerialName("NameOnAccount")
    val nameOnAccount: String? = null,
    @JsonNames("accountType")
    @SerialName("AccountType")
    val accountType: String? = null,
    @JsonNames("accountNumber")
    @SerialName("AccountNumber")
    val accountNumber: String? = null,
    @JsonNames("routingNumber")
    @SerialName("RoutingNumber")
    val routingNumber: String? = null,
    @JsonNames("branchNumber")
    @SerialName("BranchNumber")
    val branchNumber: String? = null,
    @JsonNames("pin")
    @SerialName("Pin")
    val pin: String? = null,
    @JsonNames("swiftCode")
    @SerialName("SwiftCode")
    val swiftCode: String? = null,
    @JsonNames("iban")
    @SerialName("Iban")
    val iban: String? = null,
    @JsonNames("bankContactPhone")
    @SerialName("BankContactPhone")
    val bankContactPhone: String? = null,

    // Driver's license: the names and the license number are the identity's
    // members above. The passport shares the dates, the issuing country and
    // the issuing authority below.
    @JsonNames("dateOfBirth")
    @SerialName("DateOfBirth")
    val dateOfBirth: String? = null,
    @JsonNames("issuingCountry")
    @SerialName("IssuingCountry")
    val issuingCountry: String? = null,
    @JsonNames("issuingState")
    @SerialName("IssuingState")
    val issuingState: String? = null,
    @JsonNames("issueDate")
    @SerialName("IssueDate")
    val issueDate: String? = null,
    @JsonNames("expirationDate")
    @SerialName("ExpirationDate")
    val expirationDate: String? = null,
    @JsonNames("issuingAuthority")
    @SerialName("IssuingAuthority")
    val issuingAuthority: String? = null,
    @JsonNames("licenseClass")
    @SerialName("LicenseClass")
    val licenseClass: String? = null,

    // Passport: the passport number is the identity's member above.
    @JsonNames("surname")
    @SerialName("Surname")
    val surname: String? = null,
    @JsonNames("givenName")
    @SerialName("GivenName")
    val givenName: String? = null,
    @JsonNames("sex")
    @SerialName("Sex")
    val sex: String? = null,
    @JsonNames("birthPlace")
    @SerialName("BirthPlace")
    val birthPlace: String? = null,
    @JsonNames("nationality")
    @SerialName("Nationality")
    val nationality: String? = null,
    @JsonNames("passportType")
    @SerialName("PassportType")
    val passportType: String? = null,
    @JsonNames("nationalIdentificationNumber")
    @SerialName("NationalIdentificationNumber")
    val nationalIdentificationNumber: String? = null,
) : CipherData

/**
 * The sealed document of an item, as an account of encryption v2 keeps the
 * content of each item of its own. Such an item has no content outside of it.
 */
@Serializable
data class SealedCipherDataEntity(
    /** The version of the sealed format, or `null` if it is not a number. No client opens that. */
    @SerialName(FORMAT_VERSION_KEY)
    val formatVersion: Int?,
    /** The key of [envelope], wrapped by the key of the item. */
    @SerialName(WRAPPED_CEK_KEY)
    val wrappedCek: String? = null,
    @SerialName(ENVELOPE_KEY)
    val envelope: String? = null,
) : CipherData

// In Vaultwarden it seems like we are using the nested JSON object:
// https://github.com/dani-garcia/vaultwarden/issues/6988
//
// however the official server seem to output it as a string instead.
object CipherDataSerializer : KSerializer<CipherData?> {
    private val fallbackJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    override val descriptor: SerialDescriptor =
        CipherDataEntity.serializer().nullable.descriptor

    override fun deserialize(decoder: Decoder): CipherData? {
        val jsonDecoder = decoder as? JsonDecoder
            ?: return runCatching {
                decoder.decodeSerializableValue(CipherDataEntity.serializer())
            }.getOrNull()
        return jsonDecoder.decodeJsonElement().decodeOrNull(jsonDecoder.json)
    }

    override fun serialize(encoder: Encoder, value: CipherData?) {
        val json = (encoder as? JsonEncoder)?.json ?: fallbackJson
        val data = when (value) {
            null -> {
                encoder.encodeNull()
                return
            }

            is CipherDataEntity -> json.encodeToString(CipherDataEntity.serializer(), value)
            is SealedCipherDataEntity -> json.encodeToString(SealedCipherDataEntity.serializer(), value)
        }
        encoder.encodeString(data)
    }

    private fun JsonElement.decodeOrNull(json: Json): CipherData? =
        when (this) {
            JsonNull -> null
            is JsonObject -> decodeObjectOrNull(json, this)
            is JsonPrimitive -> decodePrimitiveOrNull(json, this)
            else -> null
        }

    private fun decodePrimitiveOrNull(
        json: Json,
        primitive: JsonPrimitive,
    ): CipherData? {
        val data = primitive.content
            .takeIf { primitive.isString && it.isNotBlank() }
            ?: return null
        // The data of an item that is not sealed is decoded as it streams
        // in. Only what may be a sealed document is read as a tree first.
        return runCatching {
            if (FORMAT_VERSION_KEY in data) {
                (json.parseToJsonElement(data) as? JsonObject)
                    ?.let { obj -> decodeObjectOrNull(json, obj) }
            } else {
                json.decodeFromString(
                    deserializer = CipherDataEntity.serializer(),
                    string = data,
                )
            }
        }.getOrNull()
    }

    private fun decodeObjectOrNull(
        json: Json,
        obj: JsonObject,
    ): CipherData? =
        decodeSealedOrNull(obj)
            ?: runCatching {
                json.decodeFromJsonElement(
                    deserializer = CipherDataEntity.serializer(),
                    element = obj,
                )
            }.getOrNull()

    /**
     * An object with a format version is treated as a sealed document. It must
     * never read as the data of a legacy item, which would show an empty item:
     * whatever else is wrong with it is found when the document is opened.
     */
    private fun decodeSealedOrNull(obj: JsonObject): SealedCipherDataEntity? {
        val formatVersion = obj[FORMAT_VERSION_KEY]
            ?: return null
        return SealedCipherDataEntity(
            formatVersion = (formatVersion as? JsonPrimitive)
                ?.takeUnless { it.isString }
                ?.intOrNull,
            wrappedCek = obj[WRAPPED_CEK_KEY].stringOrNull(),
            envelope = obj[ENVELOPE_KEY].stringOrNull(),
        )
    }

    private fun JsonElement?.stringOrNull(): String? =
        (this as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
}
