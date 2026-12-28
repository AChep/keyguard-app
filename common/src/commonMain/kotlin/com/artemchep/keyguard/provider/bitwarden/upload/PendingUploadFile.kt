package com.artemchep.keyguard.provider.bitwarden.upload

import com.artemchep.keyguard.util.io.LocalPath
import com.artemchep.keyguard.util.io.toFileUriString
import kotlin.jvm.JvmInline
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal const val PENDING_UPLOAD_SUFFIX = ".bin"
internal const val UPLOADED_MARKER_SUFFIX = ".uploaded"

/** Stable identity of the staged ciphertext, independent of its remote reservation. */
@Serializable
@JvmInline
value class PendingUploadRef internal constructor(internal val encoded: String) {
    internal val managedUri: String?
        get() = encoded.takeIf { it.startsWith(SCHEME) }

    internal fun absolutePath(): LocalPath {
        require(managedUri == null) { "A managed upload requires its profile" }
        return LocalPath(encoded)
    }

    internal companion object {
        const val SCHEME = "kg-upload:"
        const val PREFIX = "${SCHEME}v1/"
    }
}

/**
 * Metadata embedded in local ciphers and Sends until sync completes.
 * The inline reference keeps the original JSON string field for installed profiles.
 * [remoteId] is the cipher attachment reservation to renew on retry.
 */
@Serializable
data class PendingUploadFile(
    @SerialName("path") val ref: PendingUploadRef,
    val plainSize: Long,
    val encryptedSize: Long,
    val remoteId: String? = null,
) {
    /** The editor needs a URI for an existing attachment, but never opens staged ciphertext. */
    internal fun editorUri(): String = ref.managedUri ?: ref.absolutePath().toFileUriString()
}
