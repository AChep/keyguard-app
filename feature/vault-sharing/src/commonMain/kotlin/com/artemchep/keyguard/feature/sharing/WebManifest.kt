package com.artemchep.keyguard.feature.sharing

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** W1 carries ordered, literal values. A display label is neither a field type nor an identifier. */
@Serializable
class WebManifest(
    val fields: List<Field>,
    val files: List<FileInfo>,
) {
    @Serializable
    class Field(
        val label: String,
        val value: String,
        /** A stable hint for this field only, never a property path to evaluate. */
        val kind: String? = null,
    )

    @Serializable
    class FileInfo(
        val name: String,
        val size: Int,
        val sha256: String,
    )

    fun encode(): ByteArray = Json.encodeToString(this).encodeToByteArray()

    companion object {
        private val digest = Regex("[0-9a-f]{64}")
        private val fieldKind = Regex("[a-z][A-Za-z0-9.]{0,63}")

        internal fun decode(
            bytes: ByteArray,
            limits: WebLimits,
            typedFields: Boolean = false,
        ): WebManifest {
            val root = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            root.exact("fields", "files")
            val fields = root.getValue("fields").jsonArray
            val files = root.getValue("files").jsonArray
            if (fields.size > limits.fields || files.size > limits.files) {
                throw ShareViolation(ShareError.LIMIT_EXCEEDED)
            }
            require(fields.isNotEmpty() || files.isNotEmpty())
            val values = fields.map {
                val field = it.jsonObject
                val kind = if (typedFields && "kind" in field) {
                    field.exact("label", "value", "kind")
                    field.text("kind").also { require(fieldKind.matches(it)) }
                } else {
                    field.exact("label", "value")
                    null
                }
                Field(field.text("label"), field.text("value"), kind)
            }
            var remaining = limits.fileBytes
            val descriptors = files.map {
                val file = it.jsonObject
                file.exact("name", "size", "sha256")
                val size = file.getValue("size").jsonPrimitive
                require(!size.isString)
                val length = size.content.toInt()
                require(length >= 0 && length.toString() == size.content)
                if (length > remaining) throw ShareViolation(ShareError.LIMIT_EXCEEDED)
                remaining -= length
                val hash = file.text("sha256")
                require(digest.matches(hash))
                FileInfo(file.text("name"), length, hash)
            }
            return WebManifest(values, descriptors)
        }

        private fun JsonObject.exact(vararg names: String) {
            require(keys.all { it in names || (it == "meta" && get(it) is JsonObject) })
        }

        private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.let {
            require(it.isString)
            it.content
        }
    }
}
