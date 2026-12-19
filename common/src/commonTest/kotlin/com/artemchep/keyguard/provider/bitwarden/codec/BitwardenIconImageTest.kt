package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.common.model.icon.encodeIcon
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenTransportFields
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BitwardenIconImageTest {
    private val png = Base64.encode(requireNotNull(encodeIcon(intArrayOf(-1), 1, 1)))
    private val image = BitwardenCipher.Field(
        name = "keyguard.icon.png",
        type = BitwardenCipher.Field.Type.Hidden,
        value = png,
    )

    @Test
    fun `single hidden image coexists with its fallback and round trips verbatim`() {
        val encoded = encode(emptyList())
        assertEquals(listOf("keyguard.icon", "keyguard.icon.png"), encoded.map { it.name })
        assertEquals(image, encoded.last())
        val decoded = decode(encoded)
        assertEquals(KeePassIcon.World, decoded.customIcon)
        assertEquals(png, decoded.iconPng)
        assertTrue(decoded.fields.isEmpty())
    }

    @Test
    fun `conflicting malformed and linked fields stay untouched`() {
        val invalid = image.copy(value = "unrecognized")
        for (fields in listOf(
            listOf(invalid),
            listOf(image, image),
            listOf(image, invalid),
            listOf(image.copy(type = BitwardenCipher.Field.Type.Text)),
            listOf(image.copy(linkedId = BitwardenCipher.Field.LinkedId.Login_Username)),
            listOf(image.copy(value = "A".repeat(2736))),
        )) {
            val decoded = decode(encode(fields))
            assertEquals(KeePassIcon.World, decoded.customIcon)
            assertNull(decoded.iconPng)
            assertEquals(fields, decoded.fields)
        }
    }

    private fun encode(fields: List<BitwardenCipher.Field>) = BitwardenTransportFields.encode(
        BitwardenCipher.Type.Login,
        fields,
        BitwardenTransportFields.Payload(customIcon = KeePassIcon.World, iconPng = png),
    ).fields

    private fun decode(fields: List<BitwardenCipher.Field>) =
        BitwardenTransportFields.decode(BitwardenCipher.Type.Login, fields, null)
}
