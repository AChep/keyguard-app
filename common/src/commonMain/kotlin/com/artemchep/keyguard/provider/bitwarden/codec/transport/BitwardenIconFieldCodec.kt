package com.artemchep.keyguard.provider.bitwarden.codec.transport

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon

/** Shares the icon transport and collision rules between sync and file transfers. */
internal object BitwardenIconFieldCodec {
    private const val FIELD_NAME = "keyguard.icon"
    private const val LEGACY_FIELD_NAME = "Custom Icon Name"

    fun encode(
        customIcon: KeePassIcon?,
        fields: List<BitwardenCipher.Field>,
    ): List<BitwardenCipher.Field> {
        val icon = customIcon
            ?.takeUnless { it == KeePassIcon.Key }
            ?: return fields

        val reservedNames = fields
            .asSequence()
            .mapNotNull { it.name }
            .toMutableSet()

        fun nextAvailableIconFieldName(base: String): String {
            var index = 1
            while (true) {
                val name = "$base #$index"
                if (reservedNames.add(name)) return name
                index++
            }
        }

        val iconField = BitwardenCipher.Field(
            name = FIELD_NAME,
            value = icon.name,
            type = BitwardenCipher.Field.Type.Text,
        )
        val renamedFields = fields.map { field ->
            when {
                field.name == FIELD_NAME -> field.copy(name = nextAvailableIconFieldName(FIELD_NAME))
                decodeLegacyField(field) != null -> field.copy(name = nextAvailableIconFieldName(LEGACY_FIELD_NAME))
                else -> field
            }
        }
        return listOf(iconField) + renamedFields
    }

    fun decodeField(field: BitwardenCipher.Field): KeePassIcon? =
        decodeField(field, FIELD_NAME)

    fun decodeLegacyField(field: BitwardenCipher.Field): KeePassIcon? =
        decodeField(field, LEGACY_FIELD_NAME)

    private fun decodeField(field: BitwardenCipher.Field, name: String): KeePassIcon? {
        if (field.name != name || !field.isPlain(BitwardenCipher.Field.Type.Text)) return null
        return KeePassIcon.entries.firstOrNull { it.name == field.value }
    }
}
