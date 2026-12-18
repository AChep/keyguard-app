package com.artemchep.keyguard.provider.bitwarden.codec.transport

import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher

/** A single hidden field. Ambiguous or unsupported fields belong to the user. */
internal object BitwardenIconImageCodec {
    const val NAME = "keyguard.icon.png"

    fun encode(png: String?, fields: List<BitwardenCipher.Field>): List<BitwardenCipher.Field> {
        if (png == null || fields.any { it.name == NAME }) return fields
        require(IconPng.isValid(png))
        return fields + BitwardenCipher.Field(
            name = NAME,
            type = BitwardenCipher.Field.Type.Hidden,
            value = png,
        )
    }

    fun decode(fields: List<BitwardenCipher.Field>): BitwardenCipher.Field? =
        fields.singleOrNull { it.name == NAME }
            ?.takeIf { it.isPlain(BitwardenCipher.Field.Type.Hidden) && it.value?.let(IconPng::isValid) == true }
}
