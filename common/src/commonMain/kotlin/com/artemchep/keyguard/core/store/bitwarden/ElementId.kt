package com.artemchep.keyguard.core.store.bitwarden

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The id of a list element in a native account, as text. Empty for
 * every other account.
 *
 * Every two ids are equal, so an id takes no part in whether two
 * elements are equal: the other account types merge lists by
 * equality, and must go on as they do. A data class that holds it
 * keeps it through `copy()`.
 */
@Serializable(with = ElementId.Serializer::class)
class ElementId(val value: String) {
    companion object {
        val Empty = ElementId("")

        /** The name of the member that holds it, see [ElementIdOmittingSerializer]. */
        internal const val SERIAL_NAME = "elementId"
    }

    fun isEmpty(): Boolean = value.isEmpty()

    override fun equals(other: Any?): Boolean = other is ElementId

    override fun hashCode(): Int = 0

    override fun toString(): String = value

    object Serializer : KSerializer<ElementId> {
        override val descriptor: SerialDescriptor =
            PrimitiveSerialDescriptor("ElementId", PrimitiveKind.STRING)

        override fun serialize(
            encoder: Encoder,
            value: ElementId,
        ) {
            encoder.encodeString(value.value)
        }

        override fun deserialize(decoder: Decoder): ElementId {
            val value = decoder.decodeString()
            return if (value.isEmpty()) Empty else ElementId(value)
        }
    }
}

/**
 * Leaves the member [ElementId.SERIAL_NAME] out of the JSON when it is
 * empty, so a row of another account type is written as before.
 *
 * The generated serializer can not leave it out by itself: it compares
 * a member with its default value by equality, and every two
 * [ElementId]s are equal. So the member is always encoded by it, and
 * this serializer removes it when empty.
 */
open class ElementIdOmittingSerializer<T>(private val serializer: KSerializer<T>) : KSerializer<T> {
    override val descriptor: SerialDescriptor get() = serializer.descriptor

    override fun deserialize(decoder: Decoder): T = serializer.deserialize(decoder)

    override fun serialize(
        encoder: Encoder,
        value: T,
    ) {
        if (encoder !is JsonEncoder) {
            serializer.serialize(encoder, value)
            return
        }
        val element = encoder.json.encodeToJsonElement(serializer, value)
        encoder.encodeJsonElement(element.withoutEmptyElementId())
    }

    private fun JsonElement.withoutEmptyElementId(): JsonElement {
        val elementId = (this as? JsonObject)
            ?.get(ElementId.SERIAL_NAME) as? JsonPrimitive
        return if (elementId != null && elementId.content.isEmpty()) {
            JsonObject(jsonObject - ElementId.SERIAL_NAME)
        } else {
            this
        }
    }
}

/**
 * A copy or export must leave the source item's identities behind.
 */
fun BitwardenCipher.withoutElementIds(): BitwardenCipher = copy(
    fields = fields.map { it.copy(elementId = ElementId.Empty) },
    passwordHistory = passwordHistory.map { it.copy(elementId = ElementId.Empty) },
    login = login?.copy(
        uris = login.uris.map { it.copy(elementId = ElementId.Empty) },
        fido2Credentials = login.fido2Credentials.map { it.copy(elementId = ElementId.Empty) },
    ),
)
