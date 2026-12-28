package com.artemchep.keyguard.core.store.bitwarden

import arrow.optics.optics
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.ServerHeader
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlin.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlin.uuid.Uuid

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator(DB_TYPE_CLASS_DISCRIMINATOR)
sealed interface ServiceToken {
    val id: String
}

/**
 * Represents the authentication and configuration details
 * for a Bitwarden account.
 */
@Serializable
@SerialName("bitwarden")
data class BitwardenToken(
    override val id: String = Uuid.random().toString(),
    val key: Key,
    val token: Token? = null,
    val user: User,
    /** Information about the Bitwarden server */
    val env: Environment,
    val sso: Sso? = null,
    /** Incremented on verified sign-in. A routine OAuth token refresh keeps the same login. */
    val loginGeneration: Long = 0,
) : ServiceToken {
    @Serializable
    data class Sso(
        val userId: String,
        val organizationIdentifier: String? = null,
    )

    fun formatUser() = "<" +
            "id=$id, " +
            "email=${user.email}" +
            ">"

    @Serializable
    data class Token(
        val refreshToken: String,
        val accessToken: String,
        /**
         * Expiration date of the refresh token, ask user to re-login
         * after the old one is expired!
         */
        val expirationDate: Instant,
    )

    @optics
    @Serializable
    data class Key(
        val masterKeyBase64: String,
        val passwordKeyBase64: String,
        val encryptionKeyBase64: String,
        val macKeyBase64: String,
    ) {
        companion object
    }

    @optics
    @Serializable
    data class Environment(
        val baseUrl: String = "",
        val webVaultUrl: String = "",
        val apiUrl: String = "",
        val identityUrl: String = "",
        val iconsUrl: String = "",
        val notificationsUrl: String = "",
        val region: Region = Region.US,
        val headers: List<Header> = emptyList(),
        val mutualTls: ServerEnv.MutualTls? = null,
    ) {
        companion object {
            fun of(model: ServerEnv) = Environment(
                baseUrl = model.baseUrl,
                webVaultUrl = model.webVaultUrl,
                apiUrl = model.apiUrl,
                identityUrl = model.identityUrl,
                iconsUrl = model.iconsUrl,
                notificationsUrl = model.notificationsUrl,
                region = when (model.region) {
                    ServerEnv.Region.US -> Region.US
                    ServerEnv.Region.EU -> Region.EU
                },
                headers = model
                    .headers
                    .map { header ->
                        Header(
                            key = header.key,
                            value = header.value,
                        )
                    },
                mutualTls = model.mutualTls,
            )
        }

        fun back() = ServerEnv(
            baseUrl = baseUrl,
            webVaultUrl = webVaultUrl,
            apiUrl = apiUrl,
            identityUrl = identityUrl,
            iconsUrl = iconsUrl,
            notificationsUrl = notificationsUrl,
            region = when (region) {
                Region.US -> ServerEnv.Region.US
                Region.EU -> ServerEnv.Region.EU
            },
            headers = headers
                .map { header ->
                    ServerHeader(
                        key = header.key,
                        value = header.value,
                    )
                },
            mutualTls = mutualTls,
        )

        @Serializable
        enum class Region {
            US,
            EU,
        }

        @optics
        @Serializable
        data class Header(
            val key: String,
            val value: String,
        ) {
            companion object
        }
    }

    @Serializable
    data class User(
        val email: String,
    )
}

/**
 * Represents the authentication details
 * for a Keepass database.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("keepass")
data class KeePassToken(
    override val id: String = Uuid.random().toString(),
    val key: Key,
    val files: Files? = null, // legacy
    @EncodeDefault
    val database: Database = files?.toDatabase()
        ?: throwMissingKeePassDatabaseException(),
) : ServiceToken {

    @optics
    @Serializable
    data class Key(
        val passwordBase64: String,
        val keyBase64: String? = null,
    ) {
        companion object
    }

    @Serializable
    data class Database(
        val fileName: String,
        val location: FileLocation,
        /** Pinned on add, including the interval before the first successful sync. */
        val rootGroupId: String? = null,
    )

    // Legacy

    @Serializable
    data class Files(
        val databaseUri: String,
        val databaseFileName: String = kotlin.run {
            val regex = ".*/(.+)\\??.*".toRegex()
            val result = regex.matchEntire(databaseUri)
            result?.groupValues?.getOrNull(1)
                ?: databaseUri
        },
        val databaseAccessToken: String? = null,
        val managedByApp: Boolean = false,
        val webDav: WebDav? = null,
    ) {
        @Serializable
        data class WebDav(
            val username: String? = null,
            val password: Password? = null,
        )
    }
}

private fun KeePassToken.Files.toDatabase(): KeePassToken.Database =
    KeePassToken.Database(
        fileName = databaseFileName,
        location = webDav?.let { webDav ->
            FileLocation.WebDav(
                url = databaseUri,
                username = webDav.username,
                password = webDav.password,
                displayName = databaseFileName,
            )
        } ?: FileLocation.Local(
            uri = databaseUri,
            accessToken = databaseAccessToken,
            managedByApp = managedByApp,
            displayName = databaseFileName,
        ),
    )

private fun throwMissingKeePassDatabaseException(): Nothing =
    throw IllegalArgumentException("KeePass token is missing database location.")

fun BitwardenToken.Companion.generated(): BitwardenToken {
    val accountIds = listOf(
        "account_a",
        "account_b",
        "account_c",
    )
    val folderIds = listOf(
        "folder_a",
        "folder_b",
        "folder_c",
        null,
    )
    val name = listOf(
        "List",
    )
    return BitwardenToken(
        id = accountIds.random(),
        key = BitwardenToken.Key(
            masterKeyBase64 = "",
            passwordKeyBase64 = "",
            encryptionKeyBase64 = "",
            macKeyBase64 = "",
        ),
        env = BitwardenToken.Environment(),
        user = BitwardenToken.User(
            email = "email",
        ),
    )
}
