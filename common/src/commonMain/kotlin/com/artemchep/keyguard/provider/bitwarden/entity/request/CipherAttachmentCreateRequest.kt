package com.artemchep.keyguard.provider.bitwarden.entity.request

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class CipherAttachmentCreateRequest(
    @SerialName("key")
    val key: String,
    @SerialName("fileName")
    val fileName: String,
    @SerialName("fileSize")
    val fileSize: Long,
    @SerialName("adminRequest")
    val adminRequest: Boolean? = null,
    @SerialName("lastKnownRevisionDate")
    val lastKnownRevisionDate: Instant? = null,
) {
    companion object
}

/** The request for the encrypted [attachment] of [cipher]. */
fun CipherAttachmentCreateRequest.Companion.of(
    cipher: BitwardenCipher,
    attachment: BitwardenCipher.Attachment.Local,
) = CipherAttachmentCreateRequest(
    key = requireNotNull(attachment.keyBase64) {
        "A local cipher attachment requires an encryption key."
    },
    fileName = attachment.fileName,
    fileSize = requireNotNull(attachment.pendingUpload?.encryptedSize ?: attachment.size) {
        "A local cipher attachment requires a file size."
    },
    adminRequest = false,
    lastKnownRevisionDate = cipher.service.remote?.revisionDate,
)
