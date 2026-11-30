package com.artemchep.keyguard.util.googledrive

import kotlin.time.Instant

object GoogleDrive {
    const val API_BASE_URL = "https://www.googleapis.com"

    /** Access to the files that the app created, and nothing else. */
    const val SCOPE_FILE = "https://www.googleapis.com/auth/drive.file"

    const val MIME_TYPE_FOLDER = "application/vnd.google-apps.folder"

    /** The alias of the user's My Drive folder. */
    const val ROOT_FOLDER_ID = "root"
}

/** Supplies OAuth access tokens for the requests of a [GoogleDriveClient]. */
fun interface GoogleDriveAccessTokenProvider {
    /**
     * Returns an access token. With [forceRefresh], the server has just
     * rejected the previous token, so it must not be returned again.
     */
    suspend fun accessToken(
        forceRefresh: Boolean,
    ): String
}

data class GoogleDriveClientConfig(
    val accessTokenProvider: GoogleDriveAccessTokenProvider,
    val userAgent: String? = null,
    /** The scheme and host of the API, without a trailing slash. */
    val apiBaseUrl: String = GoogleDrive.API_BASE_URL,
)

/** The signed-in user, as the `about` resource reports it. */
data class GoogleDriveUser(
    /** A stable identifier of the user. */
    val permissionId: String,
    val emailAddress: String?,
    val displayName: String?,
)

data class GoogleDriveFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long?,
    val createdTime: Instant?,
    val modifiedTime: Instant?,
    /** Changes with every upload of new content; null for folders. */
    val headRevisionId: String?,
    val md5Checksum: String?,
    val parents: List<String>,
    val trashed: Boolean,
    val appProperties: Map<String, String>,
) {
    val isFolder: Boolean
        get() = mimeType == GoogleDrive.MIME_TYPE_FOLDER
}

/**
 * The version of a file, from the Drive API v2. The [etag] changes with
 * every change of the file, also of its metadata; reading the file does
 * not change it.
 */
data class GoogleDriveFileVersion(
    val id: String,
    val etag: String,
    /** Changes with every upload of new content. */
    val headRevisionId: String?,
    val size: Long?,
    val modifiedTime: Instant?,
    val trashed: Boolean,
)

data class GoogleDriveNewFile(
    /** An ID from [GoogleDriveClient.generateFileIds], or null to let Drive pick one. */
    val id: String? = null,
    val name: String,
    val parentId: String,
    val mimeType: String? = null,
    /** Private to the app's Cloud project, and searchable. */
    val appProperties: Map<String, String> = emptyMap(),
) {
    init {
        require(name.isNotEmpty()) {
            "Google Drive file name must not be empty."
        }
        id?.let(::requireGoogleDriveId)
        requireGoogleDriveId(parentId)
    }
}

data class GoogleDriveFilePage(
    val files: List<GoogleDriveFile>,
    val nextPageToken: String?,
)

data class GoogleDriveByteRange(
    val offset: Long,
    val length: Long? = null,
) {
    init {
        require(offset >= 0L) {
            "Google Drive read offset must not be negative."
        }
        require(length == null || length > 0L) {
            "Google Drive read length must be positive."
        }
        require(length == null || length - 1L <= Long.MAX_VALUE - offset) {
            "Google Drive read range must not overflow."
        }
    }
}

data class GoogleDriveAppProperty(
    val key: String,
    val value: String,
)

/**
 * The files to list: every condition that is set must hold. Trashed
 * files are never listed.
 */
data class GoogleDriveFileQuery(
    val parentId: String? = null,
    val name: String? = null,
    val mimeType: String? = null,
    val excludeMimeType: String? = null,
    val appProperty: GoogleDriveAppProperty? = null,
)

/**
 * Drive IDs, including the `root` alias, are URL-safe. Checking them keeps
 * an ID from changing the path or query of a request.
 */
fun isValidGoogleDriveId(
    id: String,
): Boolean = id.isNotEmpty() &&
    id.length <= MAX_ID_LENGTH &&
    id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

internal fun requireGoogleDriveId(
    id: String,
) = require(isValidGoogleDriveId(id)) {
    "Google Drive ID is not valid."
}

private const val MAX_ID_LENGTH = 256
