@file:Suppress("ReturnCount") // A value does not read at the first member that does not.

package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The elements of two lists whose form the format owns, not the
// app's model: an attachment, and a passkey's counter and whether it is discoverable. They are
// read strictly: a number is written as digits, never quoted, never `1.0`; hexadecimal is in
// lower case. A member that is not named here is not read: it stays where it is.

/** A file is at most 100 MiB before it is sealed. */
private const val FILE_MAX_BYTES: Long = 100L * 1024L * 1024L

/** The largest counter of a passkey: an unsigned integer of 32 bits (WebAuthn, `signCount`). */
private const val COUNTER_MAX: Long = 0xFFFF_FFFFL

/** 32 bytes in lower-case hexadecimal. */
private val HEX_32 = Regex("[0-9a-f]{64}")

/** A whole number as JSON writes it, not negative, with no fraction or exponent. */
private val DIGITS = Regex("0|[1-9][0-9]*")

/**
 * An element of `/attachments`: a file sealed into a blob. It is written
 * `{"name":…,"size":…,"key":…,"blob":…}`, every member required. Its id is the element's path,
 * never a member. Nothing prints its members.
 *
 * @property name the file's name.
 * @property size the file's size before it was sealed, at most 100 MiB.
 * @property key the file key, 32 bytes in lower-case hexadecimal.
 * @property blob the blob's id, 32 bytes in lower-case hexadecimal.
 */
data class AttachmentValue(
    val name: String,
    val size: Long,
    val key: String,
    val blob: String,
) {
    init {
        require(size in 0..FILE_MAX_BYTES) { "A file is at most 100 MiB." }
        require(HEX_32.matches(key)) { "A file key is 32 bytes in lower-case hexadecimal." }
        require(HEX_32.matches(blob)) { "A blob's id is 32 bytes in lower-case hexadecimal." }
    }

    /** The element as it is written. */
    fun toJson(): JsonObject = JsonObject(
        linkedMapOf(
            NAME to JsonPrimitive(name),
            SIZE to JsonPrimitive(size),
            KEY to JsonPrimitive(key),
            BLOB to JsonPrimitive(blob),
        ),
    )

    override fun toString(): String = "AttachmentValue"

    companion object {
        const val NAME = "name"
        const val SIZE = "size"
        const val KEY = "key"
        const val BLOB = "blob"

        /** The members the element is written with. */
        val MEMBERS: Set<String> = setOf(NAME, SIZE, KEY, BLOB)

        /**
         * The attachment [json] holds; null where it is not one: a member missing or not of
         * its kind, a size quoted, with a fraction or out of range, or hexadecimal that is not
         * 32 bytes in lower case. A member it does not name is not read.
         */
        fun read(json: JsonElement): AttachmentValue? {
            val element = json as? JsonObject ?: return null
            val name = element.text(NAME) ?: return null
            val size = element.whole(SIZE, FILE_MAX_BYTES) ?: return null
            val key = element.text(KEY)?.takeIf(HEX_32::matches) ?: return null
            val blob = element.text(BLOB)?.takeIf(HEX_32::matches) ?: return null
            return AttachmentValue(name, size, key, blob)
        }
    }
}

/**
 * The members of an element of `/login/fido2Credentials` the format owns:
 * `counter`, a number, absent where the passkey has none, and `discoverable`, required. Every
 * other member is the app's.
 *
 * @property counter the signature counter, 0 to 2^32 − 1; null where there is none.
 */
data class PasskeyValue(
    val counter: Long?,
    val discoverable: Boolean,
) {
    init {
        require(counter == null || counter in 0..COUNTER_MAX) { "A counter is an unsigned integer of 32 bits." }
    }

    /** [element] with these members in place of its own, where they stand: a counter that is null is absent. */
    fun writeInto(element: JsonObject): JsonObject {
        val members = LinkedHashMap(element)
        if (counter != null) members[COUNTER] = JsonPrimitive(counter) else members.remove(COUNTER)
        members[DISCOVERABLE] = JsonPrimitive(discoverable)
        return JsonObject(members)
    }

    companion object {
        const val COUNTER = "counter"
        const val DISCOVERABLE = "discoverable"

        /**
         * The members of [json] the format owns; null where they do not read: a counter that
         * is not a whole number in range, quoted, or `null`, or `discoverable` missing or not
         * `true` or `false`.
         */
        fun read(json: JsonElement): PasskeyValue? {
            val element = json as? JsonObject ?: return null
            val counter = if (COUNTER in element) element.whole(COUNTER, COUNTER_MAX) ?: return null else null
            val discoverable = (element[DISCOVERABLE] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.content
                ?.toBooleanStrictOrNull()
                ?: return null
            return PasskeyValue(counter, discoverable)
        }
    }
}

/** The text of the member [name]; null where it is missing or not a JSON string. */
private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)
    ?.takeIf { it.isString }
    ?.content

/** The member [name] as a whole number from 0 to [max]; null where it is anything else. */
private fun JsonObject.whole(
    name: String,
    max: Long,
): Long? = (get(name) as? JsonPrimitive)
    ?.takeIf { !it.isString && DIGITS.matches(it.content) }
    ?.content
    ?.toLongOrNull()
    ?.takeIf { it in 0..max }
