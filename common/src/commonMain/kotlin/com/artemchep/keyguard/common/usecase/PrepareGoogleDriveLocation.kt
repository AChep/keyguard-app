package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.exception.KeePassFileAlreadyExistsException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount

/**
 * Finds or creates the folder of a Google Drive location at the top of
 * My Drive. For a new database, it also checks that the name is free, and
 * reserves the ID of the file that the first save creates.
 */
interface PrepareGoogleDriveLocation {
    operator fun invoke(
        request: Request,
    ): IO<GoogleDriveLocation>

    sealed interface Request {
        val account: OAuthAccount

        /** The folder that the user picked, if it is still the one named [folderName]. */
        val folderId: String?
        val folderName: String

        data class Folder(
            override val account: OAuthAccount,
            override val folderId: String?,
            override val folderName: String,
        ) : Request

        /** Fails with [KeePassFileAlreadyExistsException] when the folder has a file named [fileName]. */
        data class NewDatabase(
            override val account: OAuthAccount,
            override val folderId: String?,
            override val folderName: String,
            val fileName: String,
        ) : Request
    }
}
