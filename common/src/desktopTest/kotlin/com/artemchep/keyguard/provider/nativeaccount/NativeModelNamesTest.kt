package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.ElementIds
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.Member
import com.artemchep.keyguard.feature.nativeaccount.body.PathKind
import com.artemchep.keyguard.feature.nativeaccount.body.Shape
import com.artemchep.keyguard.feature.nativeaccount.body.sameJson
import com.artemchep.keyguard.provider.bitwarden.usecase.NATIVE_EDIT_PARTS
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherPart
import com.artemchep.keyguard.provider.bitwarden.usecase.util.FolderPart
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeModelNames
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeWireElements
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Every member of the stored form is a part, a member of the person's view, a local member or
 * a worked-out one: a member added to the model later fails here until
 * it is placed. And the names format 1 gives the model's members ([FormatNames.V1]) are members
 * of the model: the app reads them from the format, not from its serializers. At every depth
 * the model writes format 1's names, with its optionality, nullability and defaults ([Conformance]).
 */
@Suppress("TooManyFunctions") // One test for each thing the format and the model must agree on.
class NativeModelNamesTest {
    private val format = FormatNames.V1
    private val item = BodyLayout.collectionItem(format)
    private val view = BodyLayout.view(format)
    private val folder = BodyLayout.folder(format)

    @Test
    fun `every member of a cipher is placed`() {
        val unplaced = members(BitwardenCipher.serializer().descriptor, "")
            .filter { pointer -> !isPlaced(pointer) }
        assertEquals(emptyList(), unplaced)
    }

    @Test
    fun `every member of a folder is placed`() {
        val unplaced = members(BitwardenFolder.serializer().descriptor, "")
            .filter { it !in NativeModelNames.folderLocal && folder.classify(it) !is PathKind.Part }
        assertEquals(emptyList(), unplaced)
    }

    @Test
    fun `every alert type is a part of the view`() {
        val alerts = BitwardenCipher.IgnoreAlertType.entries.map { type ->
            val name = BitwardenCipher.IgnoreAlertType.serializer().descriptor.getElementName(type.ordinal)
            view.classify("/ignoredAlerts/$name")
        }
        assertEquals(emptyList(), alerts.filter { it !is PathKind.Part })
    }

    @Test
    fun `each kind of the format is a kind of the model, and its object a member of a cipher`() {
        val cipher = BitwardenCipher.serializer().descriptor
        val kinds = BitwardenCipher.Type.serializer().descriptor.elementNames.toSet()
        format.item.kinds.forEach { (kind, member) ->
            assertTrue(kind in kinds, "$kind is no kind of the model.")
            assertMember(cipher, member)
            assertEquals(kind.replaceFirstChar(Char::lowercaseChar), member)
        }
    }

    @Test
    fun `each member of an identity the format names is one of the model`() {
        val identity = format.item.parts.keys.filter { it.startsWith("/identity/") }
        assertEquals(IDENTITY_MEMBERS, identity.size)
        val model = BitwardenCipher.Identity.serializer().descriptor
        identity.forEach { assertMember(model, it.removePrefix("/identity/")) }
    }

    @Test
    fun `the member that names each list's elements is one of the model`() {
        val elements = mapOf(
            "/tags" to BitwardenCipher.Tag.serializer().descriptor,
            "/links" to BitwardenCipher.Link.serializer().descriptor,
            "/fields" to BitwardenCipher.Field.serializer().descriptor,
            "/attachments" to BitwardenCipher.Attachment.Remote.serializer().descriptor,
            "/passwordHistory" to BitwardenCipher.Login.PasswordHistory.serializer().descriptor,
            "/login/uris" to BitwardenCipher.Login.Uri.serializer().descriptor,
            "/login/fido2Credentials" to BitwardenCipher.Login.Fido2Credentials.serializer().descriptor,
        )
        // `/copies` is not in the model yet: its elements keep their id where every other list does.
        assertEquals(ElementId.SERIAL_NAME, format.item.naming.getValue("/copies").member)
        assertEquals(format.item.naming.keys - "/copies", elements.keys)
        format.item.naming.forEach { (pointer, naming) ->
            val descriptor = elements[pointer] ?: return@forEach
            assertMember(descriptor, naming.member)
            if (naming.ids == ElementIds.Drawn && pointer != "/attachments") {
                assertEquals(ElementId.SERIAL_NAME, naming.member)
            }
        }
    }

    @Test
    fun `each alert type of the format is one of the model`() {
        val model = BitwardenCipher.IgnoreAlertType.serializer().descriptor.elementNames.toSet()
        val alerts = format.view.parts.keys.filter { it.startsWith("/ignoredAlerts/") }
        assertEquals(emptyList(), alerts.map { it.removePrefix("/ignoredAlerts/") }.filter { it !in model })
    }

    @Test
    fun `what the edit form and the commands change are parts of the format`() {
        val itemPaths = format.item.parts.keys + format.item.lists.keys
        val viewPaths = format.view.parts.keys + format.view.shape.members
            .filterValues { it.shape is Shape.Object }
            .keys
            .map { "/$it" }
        val pointers = NATIVE_EDIT_PARTS + CipherPart.entries.map { it.pointer }
        assertEquals(emptyList(), pointers.filter { it !in itemPaths && it !in viewPaths })
        assertEquals(emptyList(), FolderPart.entries.map { it.pointer }.filter { it !in format.folder.parts })
    }

    @Test
    fun `the model writes format 1's names at every depth, and no other`() {
        val cipher = cipherConformance()
        val folder = folderConformance()
        val failures = cipher.failures + folder.failures.map { "BitwardenFolder $it" }
        assertEquals(emptyList(), failures, failures.joinToString("\n"))
        // The person's members are format 1's view: the walk takes them with the item's.
        assertEquals(format.view.shape.members.keys.map { "/$it" }.toSet(), NativeModelNames.cipherView)
    }

    @Test
    fun `what the model reads where a member is absent is format 1's default, and is not written`() {
        val cipher = cipherConformance()
        assertEquals(cipher.objects.keys, CIPHER_OBJECTS.keys, "Each object of format 1 is a class of the model.")
        val failures = CIPHER_OBJECTS.flatMap { (at, serializer) ->
            defaults(serializer, cipher.objects.getValue(at), at, cipher.ids)
        } + defaults(BitwardenFolder.serializer(), format.folder.shape, "", emptySet()).map { "BitwardenFolder $it" }
        assertEquals(emptyList(), failures, failures.joinToString("\n"))
    }

    private fun cipherConformance() = Conformance(
        exempt = NativeModelNames.cipherLocal + NativeModelNames.cipherWorkedOut + NativeModelNames.cipherLegacy +
            CIPHER_NOT_IN_FORMAT,
        formatOnly = FORMAT_ONLY,
        ids = format.item.naming
            .filterValues { it.ids == ElementIds.Drawn }
            .map { (list, naming) -> "$list/$ANY/${naming.member}" }
            .toSet(),
    ).apply {
        // The item and the person's view of it are one class of the model.
        val shape = Shape.Object(format.item.shape.members + format.view.shape.members)
        compare(BitwardenCipher.serializer().descriptor, shape, "")
    }

    private fun folderConformance() = Conformance(
        exempt = NativeModelNames.folderLocal + FOLDER_NOT_IN_FORMAT,
    ).apply { compare(BitwardenFolder.serializer().descriptor, format.folder.shape, "") }

    /**
     * Where [serializer]'s class, the object [shape] at [at], is read from its required members
     * alone, each optional member of [shape] has its default, and the model writes none of them.
     * A SerialDescriptor does not hold defaults: a value is decoded and encoded again to see them.
     */
    private fun <T> defaults(
        serializer: KSerializer<T>,
        shape: Shape.Object,
        at: String,
        ids: Set<String>,
    ): List<String> {
        val minimal = sample(serializer.descriptor).jsonObject
        val value = NativeStrictJson.decodeFromJsonElement(serializer, minimal)
        val full = AllWritten.encodeToJsonElement(serializer, value).jsonObject
        val wrong = shape.members
            .filter { (name, member) -> !member.required && "$at/$name" !in NOT_COMPARED }
            .mapNotNull { (name, member) ->
                val actual = full[name]
                val same = member.default
                    ?.let { default -> actual != null && sameJson(actual, default) }
                    ?: (actual == null)
                "$at/$name: format 1's default is ${member.default}, the model's is $actual".takeIf { !same }
            }
        val written = NativeStrictJson.encodeToJsonElement(serializer, value).jsonObject.keys - minimal.keys
        return wrong + written.filter { "$at/$it" !in ids }.map { "$at/$it is written at its default" }
    }

    /**
     * A member is placed where it is local, the person's, worked out, kept only to read old
     * records, a part or a list of the item; or an object whose every member is placed.
     */
    private fun isPlaced(pointer: String): Boolean = pointer in NativeModelNames.cipherLocal ||
        pointer in NativeModelNames.cipherView ||
        pointer in NativeModelNames.cipherWorkedOut ||
        pointer in NativeModelNames.cipherLegacy ||
        item.classify(pointer).let { it is PathKind.Part || it is PathKind.Order }

    /**
     * The pointers of the members of [descriptor], an object at [prefix]. The members of an
     * object that is not one part (`login`, `card`, `identity`) are taken one by one.
     */
    private fun members(
        descriptor: SerialDescriptor,
        prefix: String,
    ): List<String> = (0 until descriptor.elementsCount).flatMap { index ->
        val pointer = "$prefix/${descriptor.getElementName(index)}"
        val element = descriptor.getElementDescriptor(index)
        if (pointer in SPLIT_OBJECTS) members(element, pointer) else listOf(pointer)
    }

    /** [name] is a member of [descriptor]'s class. */
    private fun assertMember(
        descriptor: SerialDescriptor,
        name: String,
    ) = assertTrue(descriptor.getElementIndex(name) >= 0, "${descriptor.serialName} has no member $name.")

    private companion object {
        /** The objects whose members are parts each. */
        val SPLIT_OBJECTS = setOf("/login", "/card", "/identity", "/bankAccount", "/driversLicense", "/passport")

        /** "One for each of the eighteen members of the model's identity". */
        const val IDENTITY_MEMBERS = 18

        /**
         * The members and enum values (`‹pointer›=‹value›`) of `BitwardenCipher` that format 1
         * does not name, and that are neither local, worked out nor kept for old records. The
         * saver strips such a member before it signs, and refuses such a value. To sync one,
         * admit it in `FormatNames`: a decision about the format, not about the model.
         */
        val CIPHER_NOT_IN_FORMAT: Set<String> = setOf(
            // Worked out in the class's body from the password and its date, so it is always
            // its default and never written; the saver strips it where a value holds it.
            "/passwordHistory/$ANY/id",
            "/iconImage/reference",
        )

        /** The members and enum values of `BitwardenFolder` that format 1 does not name, as above. */
        val FOLDER_NOT_IN_FORMAT: Set<String> = emptySet()

        /** Format 1's members that have no member in the model: the format's own. */
        val FORMAT_ONLY = setOf("/movedFrom", "/copies")

        /**
         * The members whose default is not one value: `passwordHistory` is the old one of
         * `login`. And a passkey's `counter` and `discoverable`, which are mapped ([MAPPED_MEMBERS]),
         * and what the model has not got ([FORMAT_ONLY]).
         */
        val NOT_COMPARED = setOf("/passwordHistory") + MAPPED_MEMBERS + FORMAT_ONLY

        /** Writes what [NativeStrictJson] leaves out: every default, and null. */
        val AllWritten = Json(NativeStrictJson) {
            encodeDefaults = true
            explicitNulls = true
        }

        /** The class of the model of each object of format 1 an item holds, by its pointer. */
        val CIPHER_OBJECTS: Map<String, KSerializer<*>> = mapOf(
            "" to BitwardenCipher.serializer(),
            "/iconImage" to EntryImage.serializer(),
            "/tags/*" to BitwardenCipher.Tag.serializer(),
            "/fields/*" to BitwardenCipher.Field.serializer(),
            "/links/*" to BitwardenCipher.Link.serializer(),
            "/login" to BitwardenCipher.Login.serializer(),
            "/login/uris/*" to BitwardenCipher.Login.Uri.serializer(),
            "/login/uris/*/signatures/*" to BitwardenCipher.Login.Uri.Signature.serializer(),
            "/login/fido2Credentials/*" to BitwardenCipher.Login.Fido2Credentials.serializer(),
            "/secureNote" to BitwardenCipher.SecureNote.serializer(),
            "/card" to BitwardenCipher.Card.serializer(),
            "/identity" to BitwardenCipher.Identity.serializer(),
            "/sshKey" to BitwardenCipher.SshKey.serializer(),
            "/sshKey/bookmarks/*" to BitwardenCipher.SshKey.Bookmark.serializer(),
            "/bankAccount" to BitwardenCipher.BankAccount.serializer(),
            "/driversLicense" to BitwardenCipher.DriversLicense.serializer(),
            "/passport" to BitwardenCipher.Passport.serializer(),
            "/gpgKey" to BitwardenCipher.GpgKey.serializer(),
            "/environment" to BitwardenCipher.Environment.serializer(),
            "/passwordHistory/*" to BitwardenCipher.Login.PasswordHistory.serializer(),
            "/ignoredAlerts/*" to BitwardenCipher.IgnoreAlertData.serializer(),
        )
    }
}

/** An element of any list, in a pointer of [Conformance]. */
private const val ANY = "*"

/** `Attachment.Remote`'s name among the attachments: the value of the class discriminator. */
private const val REMOTE = "remote"

/** The lists whose elements are the format's own, mapped from and to the model's ([NativeWireElements]). */
private const val ATTACHMENTS = "/attachments/$ANY"

/** A passkey's members whose form is the format's own: the mapper finds them in the model by name, as text. */
private val MAPPED_MEMBERS = setOf(
    "/login/fido2Credentials/$ANY/counter",
    "/login/fido2Credentials/$ANY/discoverable",
)

private const val NOT_IN_FORMAT =
    "is not in format 1: admit it in FormatNames (a format decision) or list it in notInFormat"
private const val NOT_REQUIRED = "has a default in format 1: the model requires it"
private const val NOT_NULL = "is never null in format 1: the model's is nullable"

private val NUMBERS = setOf(
    PrimitiveKind.BYTE,
    PrimitiveKind.SHORT,
    PrimitiveKind.INT,
    PrimitiveKind.LONG,
    PrimitiveKind.FLOAT,
    PrimitiveKind.DOUBLE,
)

private val INSTANT = Instant.serializer().descriptor.serialName

private fun SerialDescriptor.isInstant() = serialName.removeSuffix("?") == INSTANT

/** The JSON of a value of [descriptor] with its required members only, each a sample of its kind. */
@OptIn(ExperimentalSerializationApi::class)
private fun sample(descriptor: SerialDescriptor): JsonElement = if (descriptor.isInstant()) {
    JsonPrimitive("2026-11-18T00:00:00Z")
} else {
    sampleOfKind(descriptor)
}

@OptIn(ExperimentalSerializationApi::class)
private fun sampleOfKind(descriptor: SerialDescriptor): JsonElement = when (descriptor.kind) {
    StructureKind.CLASS -> JsonObject(
        (0 until descriptor.elementsCount)
            .filterNot(descriptor::isElementOptional)
            .associate { descriptor.getElementName(it) to sample(descriptor.getElementDescriptor(it)) },
    )

    StructureKind.LIST -> JsonArray(emptyList())

    StructureKind.MAP -> JsonObject(emptyMap())

    SerialKind.ENUM -> JsonPrimitive(descriptor.getElementName(0))

    PrimitiveKind.BOOLEAN -> JsonPrimitive(false)

    PrimitiveKind.STRING -> JsonPrimitive("a")

    else -> JsonPrimitive(1)
}

/**
 * Walks a class of the model by its serializer's descriptor and an object of format 1 by its
 * shape, together, into objects, list elements, maps and enums, and collects where they differ.
 * A pointer names a member, `*` any element of a list, and `‹pointer›=‹value›` an enum's value.
 *
 * - A name of format 1 the model lacks fails, and so does one whose optionality, nullability
 *   or kind differs.
 * - A name of the model format 1 lacks fails unless it is in [exempt].
 * - An attachment is mapped ([NativeWireElements]): its names are the ones the mapper takes.
 *
 * @property exempt the model's names that are not format 1's on purpose: local, worked out,
 * kept for old records, or not in the format.
 * @property formatOnly format 1's members that are not the model's: `/movedFrom`, `/copies`.
 * @property ids the members that hold a list element's id, which an element's shape leaves out.
 */
@OptIn(ExperimentalSerializationApi::class)
private class Conformance(
    private val exempt: Set<String>,
    private val formatOnly: Set<String> = emptySet(),
    val ids: Set<String> = emptySet(),
) {
    val failures = mutableListOf<String>()

    /** Each object of format 1 the walk compared with a class of the model, by its pointer. */
    val objects = linkedMapOf<String, Shape.Object>()

    fun compare(
        descriptor: SerialDescriptor,
        shape: Shape,
        at: String,
    ) {
        when {
            at == ATTACHMENTS -> mapped(descriptor, at)

            shape is Shape.Object && descriptor.kind == StructureKind.MAP -> map(descriptor, shape, at)

            shape is Shape.Object && descriptor.kind == StructureKind.CLASS -> obj(descriptor, shape, at)

            shape is Shape.List && descriptor.kind == StructureKind.LIST -> {
                val element = descriptor.getElementDescriptor(0)
                if (element.isNullable) fail("$at/$ANY", NOT_NULL)
                compare(element, shape.element, "$at/$ANY")
            }

            shape is Shape.Enum && descriptor.kind == SerialKind.ENUM ->
                enum(descriptor.elementNames.toSet(), shape, at)

            !isScalar(descriptor, shape) ->
                fail(at, "is ${shape.name()} in format 1: the model writes ${descriptor.serialName}")
        }
    }

    private fun obj(
        descriptor: SerialDescriptor,
        shape: Shape.Object,
        at: String,
    ) {
        objects[at] = shape
        shape.members.forEach { (name, member) ->
            val pointer = "$at/$name"
            val index = descriptor.getElementIndex(name)
            when {
                index < 0 && pointer in formatOnly -> Unit

                index < 0 -> fail(pointer, "`$name` is format 1: keep it with `@SerialName(\"$name\")`")

                pointer in MAPPED_MEMBERS -> if (descriptor.getElementDescriptor(index).kind != PrimitiveKind.STRING) {
                    fail(pointer, "is mapped from the model's text by NativeWireElements: keep it a String")
                }

                else -> member(descriptor, index, member, pointer)
            }
        }
        descriptor.elementNames
            .map { "$at/$it" }
            .filter { it.substringAfterLast('/') !in shape.members && it !in exempt && it !in ids }
            .forEach { fail(it, NOT_IN_FORMAT) }
    }

    private fun member(
        descriptor: SerialDescriptor,
        index: Int,
        member: Member,
        pointer: String,
    ) {
        val element = descriptor.getElementDescriptor(index)
        if (descriptor.isElementOptional(index) == member.required) {
            fail(pointer, if (member.required) "is required in format 1: the model has a default" else NOT_REQUIRED)
        }
        if (element.isNullable != member.nullable) {
            fail(pointer, if (member.nullable) "may be null in format 1: the model's is not nullable" else NOT_NULL)
        }
        compare(element, member.shape, pointer)
    }

    /** `ignoredAlerts`: an object in format 1, a map from an enum in the model. */
    private fun map(
        descriptor: SerialDescriptor,
        shape: Shape.Object,
        at: String,
    ) {
        val keys = descriptor.getElementDescriptor(0)
        val values = descriptor.getElementDescriptor(1)
        if (keys.kind != SerialKind.ENUM) return fail(at, "is an object in format 1: the model's keys are no enum")
        enum(keys.elementNames.toSet(), Shape.Enum(shape.members.keys), at)
        if (shape.members.values.any { it.required || it.nullable } || values.isNullable) {
            fail(at, "a member of a map is never required, nor null")
        }
        shape.members.values.map { it.shape }.distinct().forEach { compare(values, it, "$at/$ANY") }
    }

    private fun enum(
        names: Set<String>,
        shape: Shape.Enum,
        at: String,
    ) {
        (shape.values - names).forEach { fail("$at=$it", "`$it` is format 1: keep it with `@SerialName(\"$it\")`") }
        (names - shape.values).filter { "$at=$it" !in exempt }.forEach { fail("$at=$it", NOT_IN_FORMAT) }
    }

    /** An attachment: format 1's is its own (D1), mapped from the names of `Attachment.Remote`. */
    private fun mapped(
        descriptor: SerialDescriptor,
        at: String,
    ) {
        val subclasses = descriptor.takeIf { it.kind == PolymorphicKind.SEALED }?.getElementDescriptor(1)
        val index = subclasses?.getElementIndex(REMOTE) ?: -1
        if (subclasses == null || index < 0) return fail(at, "is mapped from the model's `$REMOTE` attachment: keep it")
        val names = subclasses.getElementDescriptor(index).elementNames.toSet() +
            NativeStrictJson.configuration.classDiscriminator
        (names - NativeWireElements.attachmentModelNames)
            .filter { "$at/$it" !in exempt }
            .forEach { fail("$at/$it", "is not mapped: map it in NativeWireElements or list it in notInFormat") }
        (NativeWireElements.attachmentModelNames - names)
            .forEach { fail("$at/$it", "`$it` is mapped: keep it with `@SerialName(\"$it\")`") }
    }

    private fun isScalar(
        descriptor: SerialDescriptor,
        shape: Shape,
    ): Boolean = when (shape) {
        Shape.Text -> descriptor.kind == PrimitiveKind.STRING && !descriptor.isInstant()
        Shape.Time -> descriptor.isInstant()
        Shape.Bool -> descriptor.kind == PrimitiveKind.BOOLEAN
        Shape.Number -> descriptor.kind in NUMBERS
        Shape.Opaque -> true
        else -> false
    }

    private fun Shape.name(): String = this::class.simpleName.orEmpty()

    private fun fail(
        at: String,
        why: String,
    ) {
        failures += "${at.ifEmpty { "/" }}: $why"
    }
}
