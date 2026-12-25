@file:Suppress("ReturnCount") // An element has no other form at the first member that does not map.

package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.feature.nativeaccount.body.AttachmentValue
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.PasskeyValue
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_BLOB_SCHEME
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.encoding.Base64

/**
 * The elements whose form the format owns, not the app's model:
 * an attachment, [AttachmentValue], and a passkey's `counter` and `discoverable`,
 * [PasskeyValue]. A row keeps the model's form: `Attachment.Remote` with the blob in its `url`
 * as `kgblob:‹id›` and its file key in base64, and a passkey's two members as text. These turn
 * the JSON of one form into the other where a value is signed and where it is read; the
 * element of every other list, and every part, is written as the model writes it.
 *
 * The member a list keeps its element's id in passes through, so that a body's lists keep
 * their ids.
 */
internal object NativeWireElements {
    private const val ATTACHMENTS = "/attachments"
    private const val PASSKEYS = "/login/fido2Credentials"

    /** The lists whose elements are mapped, by their pointer. */
    val lists: Set<String> = setOf(ATTACHMENTS, PASSKEYS)

    /** The member an attachment keeps its element's id in, in a body. */
    private val ATTACHMENT_ID = FormatNames.V1.item.naming.getValue(ATTACHMENTS).member

    /** `Attachment.Remote`'s class name, and its members, as the model writes them. */
    private const val CLASS_DISCRIMINATOR = "type"
    private const val REMOTE = "remote"
    private const val URL = "url"
    private const val FILE_NAME = "fileName"
    private const val KEY_BASE64 = "keyBase64"
    private const val SIZE = "size"

    /**
     * The names of `Attachment.Remote`, as the model writes it, that this maps, with its class
     * discriminator: `NativeModelNamesTest` fails on a member of the model that is not among them.
     */
    val attachmentModelNames: Set<String> = setOf(CLASS_DISCRIMINATOR, ATTACHMENT_ID, URL, FILE_NAME, KEY_BASE64, SIZE)

    /** A file key: 32 bytes. */
    private const val FILE_KEY_SIZE = 32

    /** The largest counter of a passkey: an unsigned integer of 32 bits. */
    private const val COUNTER_MAX: Long = 0xFFFF_FFFFL

    /**
     * The element [element] of the list [list], as the model writes it, in the form it is
     * signed in:
     *
     * - an attachment as [AttachmentValue]; one that has no such form, as it stands: one that
     *   is not stored, whose `url` names no blob, or that has no file key of 32 bytes. The save
     *   refuses it, as a file that is not sealed;
     * - a passkey with `counter` a number where its text is a whole number from 0 to 2^32 − 1,
     *   and absent otherwise, empty text too; and `discoverable` `true` where its text is
     *   `true` in any case, else `false`.
     *
     * The element of any other list is as it stands.
     */
    fun toWire(
        list: String,
        element: JsonElement,
    ): JsonElement {
        val value = element as? JsonObject ?: return element
        return when (list) {
            ATTACHMENTS -> attachmentToWire(value) ?: value
            PASSKEYS -> passkeyToWire(value)
            else -> value
        }
    }

    /**
     * The element [element] of the list [list], in the form it is signed in, as the model
     * writes it; null where it does not read: an attachment that is not [AttachmentValue], an
     * element in the model's old form too, and a passkey whose `counter` is not a number in
     * range or absent, or whose `discoverable` is not `true` or `false`. An absent counter is
     * empty text. The element of any other list is as it stands, where it is an object.
     */
    fun toModel(
        list: String,
        element: JsonElement,
    ): JsonObject? {
        val value = element as? JsonObject ?: return null
        return when (list) {
            ATTACHMENTS -> attachmentToModel(value)
            PASSKEYS -> passkeyToModel(value)
            else -> value
        }
    }

    /**
     * The whole [body] of an item, as the model writes it, with the elements of its lists in
     * the form they are signed in.
     */
    fun bodyToWire(body: JsonObject): JsonObject = lists
        .fold(body) { acc, list -> acc.withElements(list.removePrefix("/").split('/'), list) }

    private fun JsonObject.withElements(
        segments: List<String>,
        list: String,
    ): JsonObject {
        val name = segments.first()
        val inside = get(name)
        val replaced = when {
            segments.size == 1 -> (inside as? JsonArray)?.let { array -> JsonArray(array.map { toWire(list, it) }) }
            else -> (inside as? JsonObject)?.withElements(segments.drop(1), list)
        } ?: return this
        return JsonObject(this + (name to replaced))
    }

    private fun attachmentToWire(model: JsonObject): JsonObject? {
        if (model.text(CLASS_DISCRIMINATOR) != REMOTE) return null
        val blob = model.text(URL)
            ?.takeIf { it.startsWith(NATIVE_BLOB_SCHEME) }
            ?.removePrefix(NATIVE_BLOB_SCHEME)
            ?: return null
        val key = model.text(KEY_BASE64)
            ?.let { text ->
                try {
                    Base64.decode(text)
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            ?.takeIf { it.size == FILE_KEY_SIZE }
            ?: return null
        val candidate = JsonObject(
            mapOf(
                AttachmentValue.NAME to (model[FILE_NAME] ?: return null),
                AttachmentValue.SIZE to (model[SIZE] ?: return null),
                AttachmentValue.KEY to JsonPrimitive(key.toHexString().also { key.fill(0) }),
                AttachmentValue.BLOB to JsonPrimitive(blob),
            ),
        )
        val wire = AttachmentValue.read(candidate)?.toJson() ?: return null
        return wire.withId(model)
    }

    private fun attachmentToModel(wire: JsonObject): JsonObject? {
        val value = AttachmentValue.read(wire) ?: return null
        val key = value.key.hexToByteArray()
        val model = JsonObject(
            linkedMapOf(
                CLASS_DISCRIMINATOR to JsonPrimitive(REMOTE),
                URL to JsonPrimitive(NATIVE_BLOB_SCHEME + value.blob),
                FILE_NAME to JsonPrimitive(value.name),
                KEY_BASE64 to JsonPrimitive(Base64.encode(key).also { key.fill(0) }),
                SIZE to JsonPrimitive(value.size),
            ),
        )
        return model.withId(wire)
    }

    /** This element with the id [from] holds, where it holds one. */
    private fun JsonObject.withId(from: JsonObject): JsonObject = from[ATTACHMENT_ID]
        ?.let { id -> JsonObject(this + (ATTACHMENT_ID to id)) }
        ?: this

    private fun passkeyToWire(model: JsonObject): JsonObject {
        val counter = (model[PasskeyValue.COUNTER] as? JsonPrimitive)
            ?.content
            ?.toLongOrNull()
            ?.takeIf { it in 0..COUNTER_MAX }
        val discoverable = (model[PasskeyValue.DISCOVERABLE] as? JsonPrimitive)?.content.toBoolean()
        return PasskeyValue(counter, discoverable).writeInto(model)
    }

    private fun passkeyToModel(wire: JsonObject): JsonObject? {
        val value = PasskeyValue.read(wire) ?: return null
        val members = LinkedHashMap(wire)
        members[PasskeyValue.COUNTER] = JsonPrimitive(value.counter?.toString().orEmpty())
        members[PasskeyValue.DISCOVERABLE] = JsonPrimitive(value.discoverable.toString())
        return JsonObject(members)
    }

    private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
}
