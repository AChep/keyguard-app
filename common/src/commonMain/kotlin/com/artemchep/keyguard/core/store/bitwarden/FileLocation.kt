package com.artemchep.keyguard.core.store.bitwarden

import com.artemchep.keyguard.common.model.Password
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator(DB_TYPE_CLASS_DISCRIMINATOR)
sealed interface FileLocation {
    val displayName: String

    @Serializable
    @SerialName("local")
    data class Local(
        val uri: String,
        val accessToken: String? = null,
        val managedByApp: Boolean = false,
        override val displayName: String,
    ) : FileLocation

    @Serializable
    @SerialName("web_dav")
    data class WebDav(
        val url: String,
        val username: String? = null,
        val password: Password? = null,
        override val displayName: String,
    ) : FileLocation

    @Serializable
    @SerialName("s3")
    data class S3(
        /** The service endpoint; null means Amazon S3. */
        val endpoint: String? = null,
        val region: String? = null,
        val bucket: String,
        val key: String,
        val accessKeyId: String,
        val secretAccessKey: Password,
        val pathStyle: Boolean = true,
        override val displayName: String,
    ) : FileLocation

    /**
     * A file Keyguard created in the user's Google Drive. Keyguard only
     * requests the `drive.file` scope, so it can not see other files.
     */
    @Serializable
    @SerialName("google_drive")
    data class GoogleDrive(
        val account: OAuthAccount,
        val fileId: String,
        val parentId: String? = null,
        /** A human-readable path, for display only; never used to resolve the file. */
        val pathHint: String? = null,
        override val displayName: String,
    ) : FileLocation

    @Serializable
    @SerialName("one_drive")
    data class OneDrive(
        val account: OAuthAccount,
        val driveId: String,
        val itemId: String,
        val driveType: String? = null,
        val pathHint: String? = null,
        val webUrl: String? = null,
        override val displayName: String,
    ) : FileLocation

    @Serializable
    @SerialName("dropbox")
    data class Dropbox(
        val account: OAuthAccount,
        val rootNamespaceId: String?,
        val homeNamespaceId: String?,
        val selectedNamespaceId: String?,
        val fileId: String,
        val pathLower: String?,
        val displayPath: String?,
        override val displayName: String,
    ) : FileLocation

    @Serializable
    @SerialName("sftp")
    data class Sftp(
        val host: String,
        val port: Int = 22,
        val username: String,
        val path: String,
        val auth: SftpAuth,
        val hostKeyPins: List<SftpHostKeyPin>,
        override val displayName: String,
    ) : FileLocation

    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    @JsonClassDiscriminator(DB_TYPE_CLASS_DISCRIMINATOR)
    sealed interface SftpAuth {
        @Serializable
        @SerialName("password")
        data class Password(
            val password: com.artemchep.keyguard.common.model.Password,
        ) : SftpAuth

        @Serializable
        @SerialName("private_key")
        data class PrivateKey(
            val privateKeyBase64: String,
            val passphrase: com.artemchep.keyguard.common.model.Password? = null,
        ) : SftpAuth
    }

    @Serializable
    data class SftpHostKeyPin(
        val algorithm: String,
        val sha256Base64: String,
        val publicKeyBase64: String? = null,
    )
}

/**
 * An account of a storage provider that Keyguard signed in to. Access
 * tokens are never stored: they are kept in memory and requested again
 * from the [grant] when needed.
 */
@Serializable
data class OAuthAccount(
    val providerAccountId: String,
    val email: String? = null,
    val displayName: String? = null,
    val tenantId: String? = null,
    val grant: OAuthGrant,
    val scopes: Set<String> = emptySet(),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator(DB_TYPE_CLASS_DISCRIMINATOR)
sealed interface OAuthGrant {
    /**
     * A refresh token can only be redeemed by the OAuth client
     * that it was issued to, so the client is stored with it.
     */
    @Serializable
    @SerialName("refresh_token")
    data class RefreshToken(
        val clientId: String,
        val refreshToken: Password,
    ) : OAuthGrant

    /**
     * Google Play services issues access tokens for the
     * account's email address; there is no refresh token.
     */
    @Serializable
    @SerialName("google_play_services")
    data object GooglePlayServices : OAuthGrant
}
