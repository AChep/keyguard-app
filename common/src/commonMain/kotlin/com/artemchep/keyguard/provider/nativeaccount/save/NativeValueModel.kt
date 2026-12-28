package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.body.BodyNames
import com.artemchep.keyguard.feature.nativeaccount.body.Conformed
import com.artemchep.keyguard.feature.nativeaccount.body.ElementIds
import com.artemchep.keyguard.feature.nativeaccount.body.PathKind
import com.artemchep.keyguard.feature.nativeaccount.body.Shape
import com.artemchep.keyguard.feature.nativeaccount.body.conform
import com.artemchep.keyguard.feature.nativeaccount.body.parseJson
import com.artemchep.keyguard.feature.nativeaccount.body.writeOver
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeWireElements
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A placeholder for a drawn element's id, which a value never holds, so that its model reads it. */
private const val NO_ID = "0"

/**
 * What the build's model knows of the value at each part: whether
 * its value is an object of the model, so that it is written over the one it replaces and a
 * member it does not know stays; and whether it can read a value there, strictly. A part whose
 * value is no object of the model, a name or a date, is written as it stands. A value is always
 * in the form it is signed in: an attachment and a passkey are mapped to the model's form to be
 * read, and back ([NativeWireElements]). What a value holds that format 1 does not name is never
 * written ([written]).
 */
internal object NativeValueModel {
    /** The objects of the item, each one value: by the part's pointer. */
    private val partObjects: Map<String, KSerializer<*>> = mapOf(
        "/sshKey" to BitwardenCipher.SshKey.serializer(),
        "/gpgKey" to BitwardenCipher.GpgKey.serializer(),
        "/environment" to BitwardenCipher.Environment.serializer(),
        "/secureNote" to BitwardenCipher.SecureNote.serializer(),
    )

    /** The elements of each list, by the list's pointer. `/copies` is not in the model yet. */
    private val elements: Map<String, KSerializer<*>> = mapOf(
        "/fields" to BitwardenCipher.Field.serializer(),
        "/tags" to BitwardenCipher.Tag.serializer(),
        "/links" to BitwardenCipher.Link.serializer(),
        "/attachments" to BitwardenCipher.Attachment.serializer(),
        "/passwordHistory" to BitwardenCipher.Login.PasswordHistory.serializer(),
        "/login/uris" to BitwardenCipher.Login.Uri.serializer(),
        "/login/fido2Credentials" to BitwardenCipher.Login.Fido2Credentials.serializer(),
    )

    /** The data of an ignored alert, `/ignoredAlerts/‹type›` of a view. */
    private const val IGNORED_ALERTS = "ignoredAlerts"

    /** `true` where the value at [kind] is an object of the model, which [reading] reads. */
    fun known(
        kind: PathKind,
        pointer: String,
    ): Boolean = serializerAt(kind, pointer) != null

    /**
     * The shape format 1 gives the value at [kind] of a body named by [names]: of the part, or
     * of an element of the list, without its id. Null for an order and a path the format does
     * not list.
     */
    fun shape(
        names: BodyNames,
        kind: PathKind,
        pointer: String,
    ): Shape? = when (kind) {
        is PathKind.Part -> names.parts[pointer]?.shape
        is PathKind.Element -> names.element(kind.list.pointer)
        is PathKind.Order, PathKind.Unknown -> null
    }

    /**
     * [value] as it is written at [kind] of a body named by [names]: without what format 1 does
     * not name there, at every depth. So the member that holds a drawn element's id goes, and
     * what the part leaves out, `metadata` of `/gpgKey`; and so does a member of the model that
     * the format lacks. [reading] goes through here too, so such a member is in neither the
     * value made nor the one read, and one that the value held stays ([writeOver]). Null where
     * it is not JSON.
     */
    fun written(
        names: BodyNames,
        kind: PathKind,
        pointer: String,
        value: String,
    ): String? = conformed(names, kind, pointer, value)?.value?.let(::text)

    /**
     * [value] as [written] writes it, with the pointers, in the value, of the enum values
     * format 1 does not list there ([Conformed.notInFormat]). Null where it is not JSON.
     */
    fun conformed(
        names: BodyNames,
        kind: PathKind,
        pointer: String,
        value: String,
    ): Conformed? {
        val element = parse(value) ?: return null
        return shape(names, kind, pointer)?.let { conform(it, element) }
            ?: Conformed(element, notInFormat = emptyList())
    }

    /** `true` if the model reads [value] at [kind] strictly. */
    fun readable(
        kind: PathKind,
        pointer: String,
        value: String,
    ): Boolean {
        val serializer = serializerAt(kind, pointer)
        return when {
            parse(value) == null -> false
            serializer == null -> true
            else -> decoded(kind, serializer, value) != null
        }
    }

    /**
     * [value] as this build reads it at [kind]: decoded by the model strictly and encoded
     * again, in the form it is signed in, as [written] writes it at [kind] of a body named by
     * [names], so that it holds the members the model knows and format 1 names, and none other.
     * Null where the model does not read it, or its value is no object of the model.
     */
    fun reading(
        names: BodyNames,
        kind: PathKind,
        pointer: String,
        value: String,
    ): String? {
        val serializer = serializerAt(kind, pointer) ?: return null
        return decoded(kind, serializer, value)?.let { model ->
            val encoded = NativeStrictJson.encodeToJsonElement(serializer, model)
            val signed = when (kind) {
                is PathKind.Element -> NativeWireElements.toWire(kind.list.pointer, encoded)
                else -> encoded
            }
            written(names, kind, pointer, text(signed))
        }
    }

    /** [value], in the form it is signed in, decoded by [serializer] strictly; null where it does not read. */
    private fun decoded(
        kind: PathKind,
        serializer: KSerializer<Any?>,
        value: String,
    ): Any? {
        val parsed = parse(value)
        val element = when (kind) {
            is PathKind.Element -> parsed?.let { NativeWireElements.toModel(kind.list.pointer, it) }
            else -> parsed
        }
        val withId = if (kind is PathKind.Element && kind.list.ids == ElementIds.Drawn && element is JsonObject) {
            JsonObject(element + (kind.list.member to JsonPrimitive(NO_ID)))
        } else {
            element
        } ?: return null
        return try {
            NativeStrictJson.decodeFromJsonElement(serializer, withId)
        } catch (_: IllegalArgumentException) {
            // A SerializationException is one: the value is not what the model reads there.
            null
        }
    }

    /** What the model reads at [kind]; null where its value is no object of the model. */
    @Suppress("UNCHECKED_CAST") // Each serializer encodes what it decodes.
    private fun serializerAt(
        kind: PathKind,
        pointer: String,
    ): KSerializer<Any?>? = when (kind) {
        is PathKind.Part -> if (kind.segments.size == 2 && kind.segments.first() == IGNORED_ALERTS) {
            BitwardenCipher.IgnoreAlertData.serializer()
        } else {
            partObjects[pointer]
        }

        is PathKind.Element -> elements[kind.list.pointer]

        else -> null
    } as KSerializer<Any?>?

    /** [value] as JSON, read as strictly as the protocol reads it: a bare word is none, at any depth. */
    fun parse(value: String): JsonElement? = parseJson(value)

    fun text(element: JsonElement): String = NativeStrictJson.encodeToString(JsonElement.serializer(), element)
}
