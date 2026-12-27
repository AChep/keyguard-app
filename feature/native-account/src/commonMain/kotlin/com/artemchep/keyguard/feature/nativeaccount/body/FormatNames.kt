package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The shape of a value of an item's body: the names a body may hold at
 * each depth, as the stored form writes them. It says which names are in a format, not which
 * values read: that is the reader's to say.
 */
sealed interface Shape {
    /** A JSON object of these [members], by the name the stored form writes. */
    data class Object(val members: Map<String, Member>) : Shape

    /** A JSON string that is one of these [values], the names an enum writes. */
    data class Enum(val values: Set<String>) : Shape

    /**
     * A JSON array of [element]s. [key] is the member that matches an element of a list
     * inside a value to the element it replaces; null where none does.
     */
    data class List(
        val element: Shape,
        val key: String?,
    ) : Shape

    /** A JSON string. */
    data object Text : Shape

    /** A JSON number. */
    data object Number : Shape

    /** `true` or `false`. */
    data object Bool : Shape

    /** A time, as the text the stored form writes it. */
    data object Time : Shape

    /** Any JSON, whose insides the format does not name. */
    data object Opaque : Shape
}

/**
 * A member of a [Shape.Object].
 *
 * @property required the stored form has no default for it. With absent values left out, a
 * nullable member that is required may still be absent: it reads as null.
 * @property nullable it may be JSON `null`, which the stored form leaves out.
 * @property default the JSON value used when the member is absent. The stored form omits
 * default values. [JsonNull] represents a JSON null default. Kotlin null means there is
 * no default, as for required members, `/movedFrom` or a passkey's `counter`.
 */
data class Member(
    val shape: Shape,
    val required: Boolean,
    val nullable: Boolean,
    val default: JsonElement?,
) {
    init {
        require(!required || default == null) { "A required member has no default." }
    }
}

/**
 * How the elements of one of a body's lists are named.
 *
 * @property ids how its ids come about.
 * @property member the member that holds what names an element: for [ElementIds.Drawn] the
 * member the stored form keeps the id in, which the element's value never holds; for
 * [ElementIds.Tag] the tag's name; for [ElementIds.Link] the id of the item it points to.
 */
data class ListNaming(
    val ids: ElementIds,
    val member: String,
)

/**
 * The names of one kind of body of a format: the whole body as a [shape],
 * and how it is cut into parts.
 *
 * - A member of the body is a part, or a list: each of its elements is a part, and its order
 *   one more.
 * - A member in [split] is an object whose members are each a part or a list, not one
 *   value: `/login`, `/card`, `/identity`, `/bankAccount`, `/driversLicense`, `/passport`,
 *   `/ignoredAlerts`.
 *
 * @property naming how each list names its elements, by the list's pointer.
 * @property kinds each value of `/type` to the member of the body that holds that kind's
 * object; empty where the body has no kinds.
 * @property leftOut the members a part's value never holds, by the part's pointer: what each
 * device works out, such as `metadata` of `/gpgKey`.
 */
class BodyNames(
    val shape: Shape.Object,
    val split: Set<String>,
    val naming: Map<String, ListNaming>,
    val kinds: Map<String, String>,
    val leftOut: Map<String, Set<String>>,
) {
    /** Each part that holds one value, by its pointer, in the order of [shape]. */
    val parts: Map<String, Member>

    /** Each list, by its pointer: its member, whose shape is a [Shape.List]. */
    val lists: Map<String, Member>

    init {
        val parts = linkedMapOf<String, Member>()
        val lists = linkedMapOf<String, Member>()
        shape.members.forEach { (name, member) ->
            val pointer = JsonPointer.write(listOf(name))
            val inside = (member.shape as? Shape.Object)?.takeIf { pointer in split }
            when {
                inside != null -> inside.members.forEach { (innerName, innerMember) ->
                    val innerPointer = JsonPointer.write(listOf(name, innerName))
                    if (innerMember.shape is Shape.List) {
                        lists[innerPointer] = innerMember
                    } else {
                        parts[innerPointer] = innerMember
                    }
                }

                member.shape is Shape.List -> lists[pointer] = member

                else -> parts[pointer] = member
            }
        }
        this.parts = parts
        this.lists = lists
        require(split.all { (shape.members[it.removePrefix("/")]?.shape is Shape.Object) }) {
            "Only an object of the body is split."
        }
        require(naming.keys == lists.keys) { "Every list, and nothing else, names its elements." }
        require(kinds.values.all { shape.members[it]?.shape is Shape.Object }) {
            "A kind's object is an object of the body."
        }
        require(kinds.isEmpty() || parts[TYPE]?.shape == Shape.Enum(kinds.keys)) {
            "The kinds are the values of `/type`."
        }
    }

    /**
     * The shape of an element of the list at [pointer]: the element's value, without its id.
     * Null where it is no list.
     */
    fun element(pointer: String): Shape? = (lists[pointer]?.shape as? Shape.List)?.element
}

/**
 * The names a format writes in each kind of body: the
 * members, at every depth, with whether each is required, nullable, and its default, and every
 * enum's names. A format only ever adds to them: a name renamed in code keeps its written name.
 *
 * @property item an item of a collection.
 * @property view a person's view of an item.
 * @property folder a folder of a person's private part.
 * @property account the reserved item in this person's private part.
 */
class FormatNames(
    val version: Int,
    val item: BodyNames,
    val view: BodyNames,
    val folder: BodyNames,
    val account: BodyNames = BodyNames(
        shape = obj(ACCOUNT_ICON_KEY to optional(Shape.Text)),
        split = emptySet(),
        naming = emptyMap(),
        kinds = emptyMap(),
        leftOut = emptyMap(),
    ),
) {
    companion object {
        private const val ACCOUNT_ICON_KEY = "accountIcon"
        const val ACCOUNT_ICON = "/$ACCOUNT_ICON_KEY"

        /**
         * Format 1: the names `BitwardenCipher` and `BitwardenFolder` wrote when it was frozen,
         * but an attachment and a passkey's `counter` and `discoverable`, which are the format's
         * own (see [AttachmentValue] and [PasskeyValue]).
         */
        val V1: FormatNames = FormatNames(
            version = 1,
            item = BodyNames(
                shape = ITEM,
                split = setOf("/login", "/card", "/identity", "/bankAccount", "/driversLicense", "/passport"),
                naming = mapOf(
                    "/tags" to ListNaming(ElementIds.Tag, "name"),
                    "/links" to ListNaming(ElementIds.Link, "remoteCipherId"),
                    "/fields" to ListNaming(ElementIds.Drawn, ELEMENT_ID),
                    "/attachments" to ListNaming(ElementIds.Drawn, "id"),
                    "/passwordHistory" to ListNaming(ElementIds.Drawn, ELEMENT_ID),
                    "/copies" to ListNaming(ElementIds.Drawn, ELEMENT_ID),
                    "/login/uris" to ListNaming(ElementIds.Drawn, ELEMENT_ID),
                    "/login/fido2Credentials" to ListNaming(ElementIds.Drawn, ELEMENT_ID),
                ),
                kinds = KINDS,
                leftOut = mapOf("/gpgKey" to setOf("metadata")),
            ),
            view = BodyNames(
                shape = VIEW,
                split = setOf("/ignoredAlerts"),
                naming = emptyMap(),
                kinds = emptyMap(),
                leftOut = emptyMap(),
            ),
            folder = BodyNames(
                shape = FOLDER,
                split = emptySet(),
                naming = emptyMap(),
                kinds = emptyMap(),
                leftOut = emptyMap(),
            ),
        )
    }
}

/**
 * [json], a value of [shape], with what the format does not name:
 *
 * - every member that [shape] lacks is taken out, at every depth, inside the elements of a
 *   list too.
 * - every enum value [shape] does not list is kept, and its pointer is in
 *   [Conformed.notInFormat]: a kind that is not a value of `/type` is one.
 *
 * What is not of the shape's kind, such as text where an object is, stays as it is: whether a
 * value reads is the reader's to say. Whether a value with a name outside the format is
 * written is the caller's.
 */
fun conform(
    shape: Shape,
    json: JsonElement,
): Conformed {
    val conforming = Conforming()
    val value = conforming.walk(shape, json, emptyList())
    return Conformed(value, conforming.notInFormat)
}

/**
 * A value as [conform] gives it.
 *
 * @property value the value without the members its shape lacks.
 * @property notInFormat the pointers, in the value, of the enum values the format does not list.
 */
data class Conformed(
    val value: JsonElement,
    val notInFormat: List<String>,
)

private class Conforming {
    val notInFormat = mutableListOf<String>()

    fun walk(
        shape: Shape,
        json: JsonElement,
        at: List<String>,
    ): JsonElement = when {
        json is JsonNull -> json

        shape is Shape.Object && json is JsonObject -> JsonObject(
            json.entries.mapNotNull { (name, value) ->
                shape.members[name]?.let { name to walk(it.shape, value, at + name) }
            }.toMap(),
        )

        shape is Shape.List && json is JsonArray -> JsonArray(
            json.mapIndexed { index, element -> walk(shape.element, element, at + index.toString()) },
        )

        shape is Shape.Enum -> json.also {
            val name = (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.content
            if (name == null || name !in shape.values) notInFormat += JsonPointer.write(at)
        }

        else -> json
    }
}

//
// Format 1, as `NativeStrictJson` writes `BitwardenCipher` and `BitwardenFolder`, but for
// the elements of `ElementValues.kt`.
//

private const val ELEMENT_ID = "elementId"
private const val TYPE = "/type"

/** A member with no default: the model's constructor has to be given it. */
private fun required(shape: Shape) = Member(shape, required = true, nullable = false, default = null)

/** A member with no default that may be null, which reads as null when absent. */
private fun requiredOrNull(shape: Shape) = Member(shape, required = true, nullable = true, default = null)

/** A member that is null unless it is there. */
private fun optional(shape: Shape) = Member(shape, required = false, nullable = true, default = JsonNull)

/** A member that is [default] unless it is there. */
private fun defaulted(
    shape: Shape,
    default: JsonElement,
) = Member(shape, required = false, nullable = false, default = default)

/** A list that is empty unless it is there; [key] as [Shape.List.key]. */
private fun list(
    element: Shape,
    key: String? = null,
) = defaulted(Shape.List(element, key), JsonArray(emptyList()))

private fun obj(vararg members: Pair<String, Member>) = Shape.Object(linkedMapOf(*members))

private fun enumOf(vararg values: String) = Shape.Enum(linkedSetOf(*values))

/** `BitwardenCipher.Type`: each kind to the member that holds its object. */
private val KINDS: Map<String, String> = linkedMapOf(
    "Login" to "login",
    "SecureNote" to "secureNote",
    "Card" to "card",
    "Identity" to "identity",
    "SshKey" to "sshKey",
    "BankAccount" to "bankAccount",
    "DriversLicense" to "driversLicense",
    "Passport" to "passport",
    "GpgKey" to "gpgKey",
    "Environment" to "environment",
)

/** `KeePassIcon`, KeePass's predefined icons, in their order. */
private val KEEPASS_ICONS = enumOf(
    "Key", "World", "Warning", "NetworkServer", "MarkedDirectory", "UserCommunication", "Parts", "Notepad",
    "WorldSocket", "Identity", "PaperReady", "Digicam", "IRCommunication", "MultiKeys", "Energy", "Scanner",
    "WorldStar", "CDRom", "Monitor", "Email", "Configuration", "ClipboardReady", "PaperNew", "Screen",
    "EnergyCareful", "EmailBox", "Disk", "Drive", "PaperQ", "TerminalEncrypted", "Console", "Printer",
    "ProgramIcons", "Run", "Settings", "WorldComputer", "Archive", "HomeBanking", "DriveWindows", "Clock",
    "EmailSearch", "PaperFlag", "Memory", "TrashBin", "Note", "Expired", "Info", "Package", "Folder",
    "FolderOpen", "FolderPackage", "LockOpen", "PaperLocked", "Checked", "Pen", "Thumbnail", "Book", "List",
    "UserKey", "Tool", "Home", "Star", "Tux", "Feather", "Apple", "Wiki", "Money", "Certificate", "BlackBerry",
)

/** `BitwardenCipher.IgnoreAlertType`, as its `@SerialName`s write it. */
private val ALERT_TYPES = listOf(
    "reusedPassword", "pwnedPassword", "pwnedWebsite", "unsecureWebsite", "twoFaWebsite", "twoFaUnusable",
    "passkeyWebsite", "duplicate", "duplicate_uris", "broad_uris", "incomplete", "expiring", "weakSshKey",
    "sshCertificateUnusable", "gpgKeyUnusable", "weakGpgKey", "gpgKeyPublishing",
)

/** `BitwardenCipher.Field`, without its `elementId`. */
private val FIELD = obj(
    "name" to optional(Shape.Text),
    "value" to optional(Shape.Text),
    "linkedId" to optional(
        enumOf(
            "Login_Username", "Login_Password",
            "Card_CardholderName", "Card_ExpMonth", "Card_ExpYear", "Card_Code", "Card_Brand", "Card_Number",
            "Identity_Title", "Identity_MiddleName", "Identity_Address1", "Identity_Address2", "Identity_Address3",
            "Identity_City", "Identity_State", "Identity_PostalCode", "Identity_Country", "Identity_Company",
            "Identity_Email", "Identity_Phone", "Identity_Ssn", "Identity_Username", "Identity_PassportNumber",
            "Identity_LicenseNumber", "Identity_FirstName", "Identity_LastName", "Identity_FullName",
        ),
    ),
    "type" to required(enumOf("Text", "Hidden", "Boolean", "Linked")),
)

/**
 * An attachment, [AttachmentValue], without its `id`: the format's own, not the model's.
 * The row's `Attachment.Remote` is mapped to it and back.
 */
private val ATTACHMENT = obj(
    "name" to required(Shape.Text),
    "size" to required(Shape.Number),
    "key" to required(Shape.Text),
    "blob" to required(Shape.Text),
)

/** `BitwardenCipher.Login.PasswordHistory`, without its `elementId`. */
private val PASSWORD_HISTORY = obj(
    "password" to required(Shape.Text),
    "lastUsedDate" to optional(Shape.Time),
)

/** `BitwardenCipher.Login.Uri`, without its `elementId`. A signature is matched by its fingerprint. */
private val URI = obj(
    "uri" to optional(Shape.Text),
    "uriChecksumBase64" to optional(Shape.Text),
    "match" to optional(enumOf("Domain", "Host", "StartsWith", "Exact", "RegularExpression", "Never")),
    "signatures" to list(obj("certFingerprintSha256" to required(Shape.Text)), key = "certFingerprintSha256"),
)

/**
 * `BitwardenCipher.Login.Fido2Credentials`, without its `elementId`. Its `counter` and
 * `discoverable` are the format's own, [PasskeyValue]: a number, absent where there is none,
 * and `true` or `false`, where the model holds text.
 */
private val FIDO2_CREDENTIAL = obj(
    "credentialId" to optional(Shape.Text),
    "keyType" to required(Shape.Text),
    "keyAlgorithm" to required(Shape.Text),
    "keyCurve" to required(Shape.Text),
    "keyValue" to required(Shape.Text),
    "rpId" to required(Shape.Text),
    "rpName" to requiredOrNull(Shape.Text),
    "counter" to Member(Shape.Number, required = false, nullable = false, default = null),
    "userHandle" to optional(Shape.Text),
    "userName" to optional(Shape.Text),
    "userDisplayName" to optional(Shape.Text),
    "discoverable" to required(Shape.Bool),
    "creationDate" to required(Shape.Time),
    "prfSecret" to optional(Shape.Text),
    "prfSecretWithoutUv" to optional(Shape.Text),
)

/** `BitwardenCipher.Login`, without `passwordStrength`, which is worked out, and the old `passwordHistory`. */
private val LOGIN = obj(
    "username" to optional(Shape.Text),
    "password" to optional(Shape.Text),
    "passwordRevisionDate" to optional(Shape.Time),
    "uris" to required(Shape.List(URI, key = null)),
    "fido2Credentials" to list(FIDO2_CREDENTIAL),
    "totp" to optional(Shape.Text),
)

private val CARD = obj(
    "cardholderName" to optional(Shape.Text),
    "brand" to optional(Shape.Text),
    "number" to optional(Shape.Text),
    "expMonth" to optional(Shape.Text),
    "expYear" to optional(Shape.Text),
    "code" to optional(Shape.Text),
)

/** `BitwardenCipher.Identity`: its eighteen members are a part each. */
private val IDENTITY = obj(
    *listOf(
        "title", "firstName", "middleName", "lastName", "address1", "address2", "address3", "city", "state",
        "postalCode", "country", "company", "email", "phone", "ssn", "username", "passportNumber", "licenseNumber",
    ).map { it to optional(Shape.Text) }.toTypedArray(),
)

/** `BitwardenCipher.BankAccount`: its ten members are a part each, the account's numbers text. */
private val BANK_ACCOUNT = texts(
    "bankName", "nameOnAccount", "accountType", "accountNumber", "routingNumber", "branchNumber", "pin",
    "swiftCode", "iban", "bankContactPhone",
)

/** `BitwardenCipher.DriversLicense`: its eleven members are a part each, its dates text. */
private val DRIVERS_LICENSE = texts(
    "firstName", "middleName", "lastName", "dateOfBirth", "licenseNumber", "issuingCountry", "issuingState",
    "issueDate", "expirationDate", "issuingAuthority", "licenseClass",
)

/** `BitwardenCipher.Passport`: its thirteen members are a part each, its dates text. */
private val PASSPORT = texts(
    "surname", "givenName", "dateOfBirth", "sex", "birthPlace", "nationality", "issuingCountry", "passportNumber",
    "passportType", "nationalIdentificationNumber", "issuingAuthority", "issueDate", "expirationDate",
)

/** An object whose members, [names], are each optional text. */
private fun texts(vararg names: String) = obj(*names.map { it to optional(Shape.Text) }.toTypedArray())

/** `BitwardenCipher.SshKey`. A bookmark is matched by its exact content first, then by its `url`. */
private val SSH_KEY = obj(
    "privateKey" to optional(Shape.Text),
    "publicKey" to optional(Shape.Text),
    "fingerprint" to optional(Shape.Text),
    "certificate" to optional(Shape.Text),
    "bookmarks" to list(obj("name" to optional(Shape.Text), "url" to required(Shape.Text)), key = "url"),
)

/** `BitwardenCipher.GpgKey`, without `metadata`, which each device works out. */
private val GPG_KEY = obj(
    "privateKeyArmored" to optional(Shape.Text),
    "publicKeyArmored" to optional(Shape.Text),
    "fingerprint" to optional(Shape.Text),
)

/** The ids of the entries of an item that no other had seen. */
private val SEEN = required(Shape.List(Shape.Text, key = null))

/** An item of a collection: `BitwardenCipher` without what is local, worked out, or the person's own. */
private val ITEM = obj(
    "createdDate" to optional(Shape.Time),
    "archivedDate" to optional(Shape.Time),
    "deletedDate" to optional(Shape.Time),
    "expiredDate" to optional(Shape.Time),
    "name" to requiredOrNull(Shape.Text),
    "notes" to requiredOrNull(Shape.Text),
    "tags" to list(obj("name" to required(Shape.Text))),
    "fields" to list(FIELD),
    "links" to list(obj("remoteCipherId" to required(Shape.Text))),
    "attachments" to list(ATTACHMENT),
    "customIcon" to optional(KEEPASS_ICONS),
    // A KeePass catalog reference belongs only to the source database.
    "iconImage" to optional(obj("png" to optional(Shape.Text))),
    "reprompt" to required(enumOf("None", "Password")),
    "type" to required(Shape.Enum(KINDS.keys)),
    "login" to optional(LOGIN),
    "secureNote" to optional(obj("type" to defaulted(enumOf("Generic"), JsonPrimitive("Generic")))),
    "card" to optional(CARD),
    "identity" to optional(IDENTITY),
    "sshKey" to optional(SSH_KEY),
    "bankAccount" to optional(BANK_ACCOUNT),
    "driversLicense" to optional(DRIVERS_LICENSE),
    "passport" to optional(PASSPORT),
    "gpgKey" to optional(GPG_KEY),
    "environment" to optional(obj("document" to optional(Shape.Text))),
    // The model works its default out from the login's old list: empty where that is.
    "passwordHistory" to list(PASSWORD_HISTORY),
    // Not in the model: the format's own.
    "movedFrom" to Member(
        shape = obj("collection" to required(Shape.Text), "item" to required(Shape.Text), "seen" to SEEN),
        required = false,
        nullable = false,
        default = null,
    ),
    "copies" to list(
        obj(
            "account" to required(Shape.Text),
            "collection" to required(Shape.Text),
            "item" to required(Shape.Text),
            "seen" to SEEN,
        ),
    ),
)

/** `BitwardenCipher.IgnoreAlertData`. */
private val ALERT = obj("createdAt" to required(Shape.Time))

/** A person's view of an item: `favorite`, `folderId` and `ignoredAlerts` of `BitwardenCipher`. */
private val VIEW = obj(
    "favorite" to required(Shape.Bool),
    "folderId" to optional(Shape.Text),
    "ignoredAlerts" to defaulted(
        obj(
            *ALERT_TYPES.map { type ->
                type to Member(ALERT, required = false, nullable = false, default = null)
            }.toTypedArray(),
        ),
        JsonObject(emptyMap()),
    ),
)

/** `BitwardenFolder` without what is local. */
private val FOLDER = obj(
    "name" to required(Shape.Text),
    "parentId" to optional(Shape.Text),
    "hierarchyMode" to defaulted(enumOf("Path", "ParentId"), JsonPrimitive("Path")),
)
