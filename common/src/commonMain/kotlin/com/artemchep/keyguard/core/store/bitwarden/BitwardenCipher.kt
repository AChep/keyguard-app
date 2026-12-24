package com.artemchep.keyguard.core.store.bitwarden

import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentFormat
import com.artemchep.keyguard.feature.environments.EnvironmentMerge
import arrow.optics.Getter
import arrow.optics.Lens
import arrow.optics.optics
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyMetadata
import com.artemchep.keyguard.common.service.patch.ModelDiffUtil.Companion.isSameDiffValueAs
import com.artemchep.keyguard.common.service.patch.ModelDiffUtil.DiffApplierByListValue
import com.artemchep.keyguard.common.service.patch.ModelDiffUtil.DiffApplierBySingleValue
import com.artemchep.keyguard.common.service.patch.ModelDiffUtil.DiffFinder
import com.artemchep.keyguard.common.service.patch.ModelDiffUtil.DiffFinderNode
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher.Login.PasswordHistory
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid

@Serializable
@optics(
    [
        arrow.optics.OpticsTarget.LENS,
        arrow.optics.OpticsTarget.OPTIONAL,
    ],
)
data class BitwardenCipher(
    /**
     * Id of the bitwarden account, generated on
     * login.
     */
    val accountId: String,
    /**
     * Stable local database ID. A cipher without an existing local row must
     * receive a freshly generated ID instead of reusing one from a deleted row.
     */
    val cipherId: String,
    val folderId: String? = null,
    val organizationId: String? = null,
    val collectionIds: Set<String> = emptySet(),
    val revisionDate: Instant,
    val createdDate: Instant? = null,
    val archivedDate: Instant? = null,
    val deletedDate: Instant? = null,
    val expiredDate: Instant? = null,
    // service fields
    override val service: BitwardenService,
    /**
     * If available, contains the entity as last seen
     * by the server. Used to resolve merge conflicts.
     */
    val remoteEntity: BitwardenCipher? = null,
    // common
    val keyBase64: String? = null,
    val name: String?,
    val notes: String?,
    val favorite: Boolean,
    val ignoredAlerts: Map<IgnoreAlertType, IgnoreAlertData> = emptyMap(),
    val tags: List<Tag> = emptyList(),
    val fields: List<Field> = emptyList(),
    val links: List<Link> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val sourceData: CipherSourceData? = null,
    /**
     * The KeePass predefined icon preserved from a KeePass entry. `null` means the
     * default icon and falls through to the regular icon-resolution behavior.
     */
    val customIcon: KeePassIcon? = null,
    val iconImage: EntryImage? = null,
    val reprompt: RepromptType,
    // types
    val type: Type,
    val login: Login? = null,
    val secureNote: SecureNote? = null,
    val card: Card? = null,
    val identity: Identity? = null,
    val sshKey: SshKey? = null,
    val bankAccount: BankAccount? = null,
    val driversLicense: DriversLicense? = null,
    val passport: Passport? = null,
    val gpgKey: GpgKey? = null,
    val environment: Environment? = null,
    // other
    val passwordHistory: List<PasswordHistory> = login?.passwordHistory.orEmpty(),
) : BitwardenService.Has<BitwardenCipher> {
    companion object;

    override fun withService(service: BitwardenService) = copy(service = service)

    @Serializable
    enum class Type(
        val verboseKey: String,
    ) {
        Login("Login"),
        SecureNote("Note"),
        Card("Card"),
        Identity("Identity"),
        SshKey("SSH Key"),
        BankAccount("Bank Account"),
        DriversLicense("Drivers License"),
        Passport("Passport"),
        GpgKey("GPG Key"),
        Environment("Environment"),
    }

    @Serializable
    sealed interface Attachment {
        companion object;

        val id: String
        val url: String?

        @Serializable
        @SerialName("remote")
        data class Remote(
            override val id: String,
            override val url: String?,
            val fileName: String,
            val keyBase64: String? = null,
            val size: Long,
        ) : Attachment {
            companion object
        }

        @Serializable
        @SerialName("local")
        data class Local(
            override val id: String,
            override val url: String,
            val fileName: String,
            val size: Long? = null,
            val keyBase64: String? = null,
            val pendingUpload: PendingUploadFile? = null,
        ) : Attachment {
            companion object
        }
    }

    @Serializable
    data class Tag(
        val name: String,
    )

    /**
     * A link to another cipher of the same account. Encoded into the
     * custom fields when the cipher leaves the app, see
     * [com.artemchep.keyguard.common.service.cipherlink.CipherLinkFields].
     */
    @Serializable
    data class Link(
        val remoteCipherId: String,
    ) {
        companion object
    }

    @OptIn(ExperimentalSerializationApi::class)
    @KeepGeneratedSerializer
    @Serializable(with = Field.Serializer::class)
    data class Field(
        val name: String? = null,
        val value: String? = null,
        val linkedId: LinkedId? = null,
        val type: Type,
        /**
         * The id of the element in a native account, empty for every
         * other account. It takes no part in equality, see [ElementId].
         */
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val elementId: ElementId = ElementId.Empty,
    ) {
        object Serializer : ElementIdOmittingSerializer<Field>(generatedSerializer())

        @Serializable
        enum class Type {
            Text,
            Hidden,
            Boolean,
            Linked,
        }

        @Serializable
        enum class LinkedId {
            Login_Username,
            Login_Password,

            // card
            Card_CardholderName,
            Card_ExpMonth,
            Card_ExpYear,
            Card_Code,
            Card_Brand,
            Card_Number,

            // identity
            Identity_Title,
            Identity_MiddleName,
            Identity_Address1,
            Identity_Address2,
            Identity_Address3,
            Identity_City,
            Identity_State,
            Identity_PostalCode,
            Identity_Country,
            Identity_Company,
            Identity_Email,
            Identity_Phone,
            Identity_Ssn,
            Identity_Username,
            Identity_PassportNumber,
            Identity_LicenseNumber,
            Identity_FirstName,
            Identity_LastName,
            Identity_FullName,
            ;

            companion object
        }
    }

    @Serializable
    enum class RepromptType {
        None,
        Password,
    }

    @Serializable
    enum class IgnoreAlertType {
        @SerialName("reusedPassword")
        REUSED_PASSWORD,
        @SerialName("pwnedPassword")
        PWNED_PASSWORD,
        @SerialName("pwnedWebsite")
        PWNED_WEBSITE,
        @SerialName("unsecureWebsite")
        UNSECURE_WEBSITE,
        @SerialName("twoFaWebsite")
        TWO_FA_WEBSITE,
        @SerialName("twoFaUnusable")
        TWO_FA_UNUSABLE,
        @SerialName("passkeyWebsite")
        PASSKEY_WEBSITE,
        @SerialName("duplicate")
        DUPLICATE,
        @SerialName("duplicate_uris")
        DUPLICATE_URIS,
        @SerialName("broad_uris")
        BROAD_URIS,
        @SerialName("incomplete")
        INCOMPLETE,
        @SerialName("expiring")
        EXPIRING,
        @SerialName("weakSshKey")
        WEAK_SSH_KEY,
        @SerialName("sshCertificateUnusable")
        SSH_CERTIFICATE_UNUSABLE,
        @SerialName("gpgKeyUnusable")
        GPG_KEY_UNUSABLE,
        @SerialName("weakGpgKey")
        WEAK_GPG_KEY,
        @SerialName("gpgKeyPublishing")
        GPG_KEY_PUBLISHING,
    }

    @Serializable
    data class IgnoreAlertData(
        val createdAt: Instant,
    )

    //
    // Types
    //

    @optics
    @Serializable
    data class Login(
        val username: String? = null,
        val password: String? = null,
        val passwordStrength: PasswordStrength? = null,
        val passwordRevisionDate: Instant? = null,
        @Deprecated("Should use the `BitwardenCipher.passwordHistory` instead.")
        val passwordHistory: List<PasswordHistory> = emptyList(),
        val uris: List<Uri>,
        val fido2Credentials: List<Fido2Credentials> = emptyList(),
        val totp: String? = null,
    ) {
        companion object;

        @OptIn(ExperimentalSerializationApi::class)
        @KeepGeneratedSerializer
        @Serializable(with = PasswordHistory.Serializer::class)
        data class PasswordHistory(
            val password: String,
            val lastUsedDate: Instant? = null,
            /**
             * The id of the element in a native account, empty for every
             * other account. It takes no part in equality, see [ElementId].
             */
            @EncodeDefault(EncodeDefault.Mode.ALWAYS)
            val elementId: ElementId = ElementId.Empty,
        ) {
            object Serializer : ElementIdOmittingSerializer<PasswordHistory>(generatedSerializer())

            /** A key worked out from the password and its date, never the element's id. */
            val id = kotlin.run {
                val timestamp = lastUsedDate
                    ?.takeUnless { it.epochSeconds == 0L }
                "$password|timestamp=$timestamp"
            }
        }

        @Serializable
        data class PasswordStrength(
            val password: String,
            val crackTimeSeconds: Long,
            val version: Long,
        )

        @optics
        @OptIn(ExperimentalSerializationApi::class)
        @KeepGeneratedSerializer
        @Serializable(with = Uri.Serializer::class)
        data class Uri(
            val uri: String? = null,
            val uriChecksumBase64: String? = null,
            val match: MatchType? = null,
            val signatures: List<Signature> = emptyList(),
            /**
             * The id of the element in a native account, empty for every
             * other account. It takes no part in equality, see [ElementId].
             */
            @EncodeDefault(EncodeDefault.Mode.ALWAYS)
            val elementId: ElementId = ElementId.Empty,
        ) {
            companion object;

            object Serializer : ElementIdOmittingSerializer<Uri>(generatedSerializer())

            @Serializable
            data class Signature(
                val certFingerprintSha256: String,
            )

            @Serializable
            enum class MatchType(
                val verboseKey: String,
            ) {
                Domain(verboseKey = "Domain"),
                Host(verboseKey = "Host"),
                StartsWith(verboseKey = "Starts With"),
                Exact(verboseKey = "Exact"),
                RegularExpression(verboseKey = "Regular Expression"),
                Never(verboseKey = "Never"),
            }
        }

        @OptIn(ExperimentalSerializationApi::class)
        @KeepGeneratedSerializer
        @Serializable(with = Fido2Credentials.Serializer::class)
        data class Fido2Credentials(
            val credentialId: String? = null,
            val keyType: String,
            val keyAlgorithm: String,
            val keyCurve: String,
            val keyValue: String,
            val rpId: String,
            val rpName: String?,
            val counter: String,
            val userHandle: String? = null,
            val userName: String? = null,
            val userDisplayName: String? = null,
            val discoverable: String,
            val creationDate: Instant,
            /** The base64url secret of the WebAuthn PRF extension. */
            val prfSecret: String? = null,
            /** See [DSecret.Login.Fido2Credentials.prfSecretWithoutUv]. */
            val prfSecretWithoutUv: String? = null,
            /**
             * The id of the element in a native account, empty for every
             * other account. It takes no part in equality, see [ElementId].
             */
            @EncodeDefault(EncodeDefault.Mode.ALWAYS)
            val elementId: ElementId = ElementId.Empty,
        ) {
            object Serializer : ElementIdOmittingSerializer<Fido2Credentials>(generatedSerializer())
        }
    }

    @optics
    @Serializable
    data class Card(
        val cardholderName: String? = null,
        val brand: String? = null,
        val number: String? = null,
        val expMonth: String? = null,
        val expYear: String? = null,
        val code: String? = null,
    ) {
        companion object
    }

    @optics
    @Serializable
    data class Identity(
        val title: String? = null,
        val firstName: String? = null,
        val middleName: String? = null,
        val lastName: String? = null,
        val address1: String? = null,
        val address2: String? = null,
        val address3: String? = null,
        val city: String? = null,
        val state: String? = null,
        val postalCode: String? = null,
        val country: String? = null,
        val company: String? = null,
        val email: String? = null,
        val phone: String? = null,
        val ssn: String? = null,
        val username: String? = null,
        val passportNumber: String? = null,
        val licenseNumber: String? = null,
    ) {
        companion object
    }

    @Serializable
    data class SecureNote(
        val type: Type = Type.Generic,
    ) {
        companion object

        @Serializable
        enum class Type {
            Generic,
        }
    }

    @Serializable
    data class SshKey(
        val privateKey: String? = null,
        val publicKey: String? = null,
        val fingerprint: String? = null,
        /** An OpenSSH certificate line that certifies the [publicKey]. */
        val certificate: String? = null,
        /** The `ssh://` text fields of the item. */
        val bookmarks: List<Bookmark> = emptyList(),
    ) {
        companion object;

        @Serializable
        data class Bookmark(
            val name: String? = null,
            val url: String,
        )
    }

    /**
     * A bank account. Each member is free text, numbers included: an
     * account number may start with zeros.
     */
    @optics
    @Serializable
    data class BankAccount(
        val bankName: String? = null,
        val nameOnAccount: String? = null,
        val accountType: String? = null,
        val accountNumber: String? = null,
        val routingNumber: String? = null,
        val branchNumber: String? = null,
        val pin: String? = null,
        val swiftCode: String? = null,
        val iban: String? = null,
        val bankContactPhone: String? = null,
    ) {
        companion object
    }

    /**
     * A driver's license. Each member is free text: a date is
     * `YYYY-MM-DD`, but is kept as it is written.
     */
    @optics
    @Serializable
    data class DriversLicense(
        val firstName: String? = null,
        val middleName: String? = null,
        val lastName: String? = null,
        val dateOfBirth: String? = null,
        val licenseNumber: String? = null,
        val issuingCountry: String? = null,
        val issuingState: String? = null,
        val issueDate: String? = null,
        val expirationDate: String? = null,
        val issuingAuthority: String? = null,
        val licenseClass: String? = null,
    ) {
        companion object
    }

    /**
     * A passport. Each member is free text: a date is `YYYY-MM-DD`, but is
     * kept as it is written.
     */
    @optics
    @Serializable
    data class Passport(
        val surname: String? = null,
        val givenName: String? = null,
        val dateOfBirth: String? = null,
        val sex: String? = null,
        val birthPlace: String? = null,
        val nationality: String? = null,
        val issuingCountry: String? = null,
        val passportNumber: String? = null,
        val passportType: String? = null,
        val nationalIdentificationNumber: String? = null,
        val issuingAuthority: String? = null,
        val issueDate: String? = null,
        val expirationDate: String? = null,
    ) {
        companion object
    }

    @Serializable
    data class GpgKey(
        val privateKeyArmored: String? = null,
        val publicKeyArmored: String? = null,
        val fingerprint: String? = null,
        val metadata: GpgAgentKeyMetadata? = null,
    ) {
        companion object
    }

    /**
     * Stored as it is synced, so that refactoring the
     * environment model never changes the stored data.
     */
    @Serializable
    data class Environment(
        /**
         * The `EnvironmentFormat` document, exactly as read or last edited, or `null`
         * if nothing is stored: an empty environment.
         */
        val document: String? = null,
    ) {
        override fun toString(): String = "Environment([redacted])"

        companion object
    }
}

/**
 * Returns the [DiffFinderNode.Group] merge rules, using which you can combine
 * ciphers together potentially not loosing any data.
 */
fun BitwardenCipher.Companion.getMergeRules() = kotlin.run {
    DiffFinderNode.Group<BitwardenCipher, BitwardenCipher>(
        lens = Getter.id(),
        identity = {
            val msg = "Can not merge ciphers some of which are null. " +
                    "This is not something that should happen!"
            throw IllegalStateException(msg)
        },
        children = listOf(
            DiffFinderNode.Leaf(BitwardenCipher.name),
            DiffFinderNode.Leaf(BitwardenCipher.notes),
            DiffFinderNode.Leaf(BitwardenCipher.favorite),
            DiffFinderNode.Leaf(cipherIcon),
            DiffFinderNode.Leaf(BitwardenCipher.reprompt),
            DiffFinderNode.Leaf(
                lens = BitwardenCipher.fields,
                finder = DiffApplierByListValue(),
            ),
            DiffFinderNode.Leaf(
                lens = BitwardenCipher.links,
                finder = DiffApplierByListValue(),
            ),
            DiffFinderNode.Leaf(
                lens = BitwardenCipher.tags,
                finder = DiffApplierByListValue(),
            ),
            // Types
            DiffFinderNode.Group(
                lens = BitwardenCipher.login,
                identity = {
                    BitwardenCipher.Login(
                        uris = emptyList(),
                    )
                },
                children = listOf(
                    DiffFinderNode.Leaf(BitwardenCipher.Login.username),
                    DiffFinderNode.Leaf(BitwardenCipher.Login.totp),
                    DiffFinderNode.Leaf(
                        lens = loginPasswordRevision,
                        finder = DiffApplierByLoginPasswordRevision,
                    ),
                    DiffFinderNode.Leaf(
                        lens = BitwardenCipher.Login.uris,
                        finder = DiffApplierByLoginUriList,
                    ),
                    DiffFinderNode.Leaf(
                        lens = BitwardenCipher.Login.fido2Credentials,
                        finder = DiffApplierByListValue(),
                    ),
                ),
            ),
            DiffFinderNode.Group(
                lens = BitwardenCipher.card,
                identity = {
                    BitwardenCipher.Card(
                    )
                },
                children = listOf(
                    DiffFinderNode.Leaf(BitwardenCipher.Card.cardholderName),
                    DiffFinderNode.Leaf(BitwardenCipher.Card.brand),
                    DiffFinderNode.Leaf(BitwardenCipher.Card.number),
                    DiffFinderNode.Leaf(BitwardenCipher.Card.expMonth),
                    DiffFinderNode.Leaf(BitwardenCipher.Card.expYear),
                    DiffFinderNode.Leaf(BitwardenCipher.Card.code),
                ),
            ),
            DiffFinderNode.Group(
                lens = BitwardenCipher.identity,
                identity = {
                    BitwardenCipher.Identity(
                    )
                },
                children = listOf(
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.title),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.firstName),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.middleName),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.lastName),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.address1),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.address2),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.address3),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.city),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.state),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.postalCode),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.country),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.company),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.email),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.phone),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.ssn),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.username),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.passportNumber),
                    DiffFinderNode.Leaf(BitwardenCipher.Identity.licenseNumber),
                ),
            ),
            DiffFinderNode.Leaf(BitwardenCipher.sshKey),
            DiffFinderNode.Group(
                lens = BitwardenCipher.bankAccount,
                identity = {
                    BitwardenCipher.BankAccount()
                },
                children = listOf(
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.bankName),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.nameOnAccount),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.accountType),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.accountNumber),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.routingNumber),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.branchNumber),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.pin),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.swiftCode),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.iban),
                    DiffFinderNode.Leaf(BitwardenCipher.BankAccount.bankContactPhone),
                ),
            ),
            DiffFinderNode.Group(
                lens = BitwardenCipher.driversLicense,
                identity = {
                    BitwardenCipher.DriversLicense()
                },
                children = listOf(
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.firstName),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.middleName),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.lastName),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.dateOfBirth),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.licenseNumber),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.issuingCountry),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.issuingState),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.issueDate),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.expirationDate),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.issuingAuthority),
                    DiffFinderNode.Leaf(BitwardenCipher.DriversLicense.licenseClass),
                ),
            ),
            DiffFinderNode.Group(
                lens = BitwardenCipher.passport,
                identity = {
                    BitwardenCipher.Passport()
                },
                children = listOf(
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.surname),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.givenName),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.dateOfBirth),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.sex),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.birthPlace),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.nationality),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.issuingCountry),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.passportNumber),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.passportType),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.nationalIdentificationNumber),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.issuingAuthority),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.issueDate),
                    DiffFinderNode.Leaf(BitwardenCipher.Passport.expirationDate),
                ),
            ),
            DiffFinderNode.Leaf(BitwardenCipher.gpgKey),
            DiffFinderNode.Leaf(
                lens = BitwardenCipher.environment,
                finder = DiffApplierByEnvironment,
            ),
        ),
    )
}

/**
 * Keeps the changed environment if only one side changed it. If both did,
 * merges them variable by variable, or keeps one complete environment if the
 * variables conflict or a document is not read losslessly.
 */
private object DiffApplierByEnvironment : DiffFinder<BitwardenCipher.Environment?> {
    private val environmentApplier = DiffApplierBySingleValue<BitwardenCipher.Environment?>()

    override fun compare(
        base: BitwardenCipher.Environment?,
        a: BitwardenCipher.Environment?,
        b: BitwardenCipher.Environment?,
    ): BitwardenCipher.Environment? {
        val bothChanged = !isSameDiffValueAs(a, base) && !isSameDiffValueAs(b, base) && !isSameDiffValueAs(a, b)
        val merged = if (bothChanged) merge(base, a, b) else null
        return merged ?: environmentApplier.compare(base, a, b)
    }

    private fun merge(
        base: BitwardenCipher.Environment?,
        local: BitwardenCipher.Environment?,
        remote: BitwardenCipher.Environment?,
    ): BitwardenCipher.Environment? {
        val baseDefinition = base.losslessDefinition()
        val localDefinition = local.losslessDefinition()
        val remoteDefinition = remote.losslessDefinition()
        if (baseDefinition == null || localDefinition == null || remoteDefinition == null) return null
        return EnvironmentMerge.merge(baseDefinition, localDefinition, remoteDefinition)
            ?.let { BitwardenCipher.Environment(document = EnvironmentFormat.encode(it)) }
    }

    private fun BitwardenCipher.Environment?.losslessDefinition() = when {
        this == null -> null
        document == null -> EnvironmentDefinition()
        else -> EnvironmentFormat.decode(document)
            ?.takeIf { it.lossless }
            ?.definition
    }
}

private object DiffApplierByLoginUriList : DiffFinder<List<BitwardenCipher.Login.Uri>> {
    private val listApplier = DiffApplierByListValue<BitwardenCipher.Login.Uri>()

    override fun compare(
        base: List<BitwardenCipher.Login.Uri>,
        a: List<BitwardenCipher.Login.Uri>,
        b: List<BitwardenCipher.Login.Uri>,
    ): List<BitwardenCipher.Login.Uri> = listApplier
        .compare(base, a, b)
        .mergeUriSignatures()

    private fun List<BitwardenCipher.Login.Uri>.mergeUriSignatures(): List<BitwardenCipher.Login.Uri> {
        val out = mutableListOf<BitwardenCipher.Login.Uri>()
        forEach { uri ->
            val index = out.indexOfFirst { existing ->
                existing.identity == uri.identity
            }
            if (index < 0) {
                out += uri
            } else {
                out[index] = out[index].copy(
                    uriChecksumBase64 = out[index].uriChecksumBase64 ?: uri.uriChecksumBase64,
                    signatures = (out[index].signatures + uri.signatures)
                        .distinctBy { signature -> signature.certFingerprintSha256 },
                )
            }
        }
        return out
    }

    private data class UriIdentity(
        val uri: String?,
        val match: BitwardenCipher.Login.Uri.MatchType?,
    )

    private val BitwardenCipher.Login.Uri.identity: UriIdentity
        get() = UriIdentity(
            uri = uri,
            match = match,
        )
}

// Merge the selection and its intent together, including an explicit reset.
private val cipherIcon: Lens<BitwardenCipher, Pair<KeePassIcon?, EntryImage?>> = Lens(
    get = { it.customIcon to it.iconImage },
    set = { cipher, (icon, image) -> cipher.copy(customIcon = icon, iconImage = image) },
)

private data class LoginPasswordRevision(
    val password: String?,
    val passwordStrength: BitwardenCipher.Login.PasswordStrength?,
    val passwordRevisionDate: Instant?,
)

private val loginPasswordRevision: Lens<BitwardenCipher.Login, LoginPasswordRevision> =
    Lens(
        get = { login: BitwardenCipher.Login ->
            LoginPasswordRevision(
                password = login.password,
                passwordStrength = login.passwordStrength,
                passwordRevisionDate = login.passwordRevisionDate,
            )
        },
        set = { login, value ->
            login.copy(
                password = value.password,
                passwordStrength = value.passwordStrength
                    ?.takeIf { it.password == value.password },
                passwordRevisionDate = value.passwordRevisionDate,
            )
        },
    )

private object DiffApplierByLoginPasswordRevision : DiffFinder<LoginPasswordRevision> {
    override fun compare(
        base: LoginPasswordRevision,
        a: LoginPasswordRevision,
        b: LoginPasswordRevision,
    ): LoginPasswordRevision {
        val aPasswordChanged = !a.password.isSamePasswordAs(base.password)
        val bPasswordChanged = !b.password.isSamePasswordAs(base.password)
        return when {
            aPasswordChanged && bPasswordChanged -> {
                if (a.password.isSamePasswordAs(b.password)) {
                    a.takeIfNewerRevisionThan(b)
                        ?: b
                } else {
                    b
                }
            }

            bPasswordChanged -> b
            aPasswordChanged -> a
            b.passwordRevisionDate != base.passwordRevisionDate -> b
            a.passwordRevisionDate != base.passwordRevisionDate -> a
            else -> base
        }
    }

    private fun String?.isSamePasswordAs(
        other: String?,
    ): Boolean = isSameDiffValueAs(this, other)

    private fun LoginPasswordRevision.takeIfNewerRevisionThan(
        other: LoginPasswordRevision,
    ): LoginPasswordRevision? {
        val revisionDate = passwordRevisionDate
            ?: return null
        val otherRevisionDate = other.passwordRevisionDate
            ?: return this
        return takeIf {
            revisionDate > otherRevisionDate
        }
    }
}

fun BitwardenCipher.Login.Uri.Companion.getUrlChecksum(
    cryptoGenerator: CryptoGenerator,
    uri: String?,
): ByteArray {
    return cryptoGenerator.hashSha256(uri.orEmpty().encodeToByteArray())
}

fun BitwardenCipher.Login.Uri.Companion.getUrlChecksumBase64(
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
    uri: String?,
): String {
    val rawHash = getUrlChecksum(
        cryptoGenerator = cryptoGenerator,
        uri = uri,
    )
    return base64Service.encodeToString(rawHash)
}

fun BitwardenCipher.Companion.generated(): BitwardenCipher {
    val accountIds = listOf(
        "account_a",
        "account_b",
        "account_c",
    )
    val folderIds = listOf(
        "folder_a",
        "folder_b",
        "folder_c",
        null,
    )
    val name = listOf(
        "**Lorem ipsum dolor sit amet**, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut labore et dolore magnam aliquam quaerat voluptatem. Ut enim medicorum scientiam non ipsius artis, sed bonae valetudinis causa probamus, et gubernatoris ars, quia bene navigandi rationem habet, utilitate, non arte.\n" +
                "\n" +
                "Qui officia deserunt mollit anim id est voluptatem et dolorem. Ad haec et quae fugiamus refert omnia. Quod quamquam Aristippi est a Chrysippo praetermissum in Stoicis? Legimus tamen Diogenem, Antipatrum, Mnesarchum, Panaetium, multos alios in primisque familiarem nostrum Posidonium. Quid? Theophrastus mediocriterne delectat, cum tractat locos ab Aristotele ante tractatos? Quid? Epicurei num desistunt de isdem, de quibus ante dictum.\n" +
                "\n" +
                "Cum ita esset affecta, secundum non recte, si voluptas esset bonum, fuisse desideraturam. Idcirco enim non desideraret, quia, quod dolore caret, id in hominum consuetudine facilius fieri poterit et iustius?",
    )
    return BitwardenCipher(
        cipherId = Uuid.random().toString(),
        accountId = accountIds.random(),
        folderId = folderIds.random(),
        revisionDate = Clock.System.now().minus(20L.days),
        service = BitwardenService(),
        favorite = kotlin.random.Random.nextBoolean(),
        reprompt = BitwardenCipher.RepromptType.None,
        name = name.random(),
        notes = name.random(),
        type = BitwardenCipher.Type.Login,
        login = BitwardenCipher.Login(
            username = "test",
            password = "qwerty",
            uris = listOf(),
        ),
    )
}
