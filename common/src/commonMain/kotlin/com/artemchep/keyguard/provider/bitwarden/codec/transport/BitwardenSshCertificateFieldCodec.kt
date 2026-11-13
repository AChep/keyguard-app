package com.artemchep.keyguard.provider.bitwarden.codec.transport

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher

/**
 * Carries the certificate of an SSH key in a Bitwarden custom field: the
 * Bitwarden SSH key has no field of its own for it. A certificate that does
 * not fit one field is split into [BitwardenChunkedFields]. A group that does
 * not decode is not a certificate: the item keeps its fields as they are, as
 * with GPG keys.
 */
internal object BitwardenSshCertificateFieldCodec {
    const val FIELD_NAME = "keyguard.ssh.certificate"

    private val field = BitwardenChunkedField(
        baseName = FIELD_NAME,
        // A certificate is public, so it stays readable in other Bitwarden clients.
        type = BitwardenCipher.Field.Type.Text,
    )

    /**
     * Only SSH keys carry a certificate. Other types must keep
     * user-created fields with matching names untouched.
     */
    fun appliesTo(type: BitwardenCipher.Type): Boolean =
        type == BitwardenCipher.Type.SshKey

    fun isTransportField(name: String?): Boolean = field.isTransportField(name)

    fun encode(certificate: String): List<BitwardenCipher.Field> = field.encode(certificate)

    /** Returns `null` if the [fields] carry no intact certificate. */
    fun decode(fields: List<BitwardenCipher.Field>): BitwardenChunkedField.Decoded? =
        field.decode(fields)
            ?.takeIf { it.value.isNotBlank() }
}
