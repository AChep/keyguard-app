package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A place in the user's Google Drive. Keyguard only requests the
 * `drive.file` scope, so every folder and file here is one that
 * Keyguard created itself.
 */
@Serializable
sealed interface GoogleDriveLocation {
    val account: OAuthAccount

    /** A folder that holds backups. */
    @Serializable
    @SerialName("folder")
    data class Folder(
        override val account: OAuthAccount,
        val folderId: String,
        val folderName: String,
    ) : GoogleDriveLocation {
        init {
            require(folderId.isNotBlank()) {
                "Google Drive folder ID must not be blank."
            }
        }
    }

    /**
     * A KeePass database. For a new database, [fileId] is reserved
     * up front and the file does not exist until it is first saved.
     */
    @Serializable
    @SerialName("file")
    data class File(
        override val account: OAuthAccount,
        val fileId: String,
        val fileName: String,
        val parentId: String? = null,
        /** A human-readable path, for display only. */
        val pathHint: String? = null,
    ) : GoogleDriveLocation {
        init {
            require(fileId.isNotBlank()) {
                "Google Drive file ID must not be blank."
            }
            require(fileName.isNotBlank()) {
                "Google Drive file name must not be blank."
            }
        }
    }
}

fun GoogleDriveLocation.File.toFileLocation(
    displayName: String = fileName,
): FileLocation.GoogleDrive = FileLocation.GoogleDrive(
    account = account,
    fileId = fileId,
    parentId = parentId,
    pathHint = pathHint,
    displayName = displayName,
)

fun FileLocation.GoogleDrive.toGoogleDriveLocation(): GoogleDriveLocation.File =
    GoogleDriveLocation.File(
        account = account,
        fileId = fileId,
        fileName = displayName,
        parentId = parentId,
        pathHint = pathHint,
    )
