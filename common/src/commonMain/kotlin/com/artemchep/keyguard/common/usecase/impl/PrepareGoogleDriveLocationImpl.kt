package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.exception.KeePassFileAlreadyExistsException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.listAllFiles
import com.artemchep.keyguard.common.service.googledrive.oldestFirst
import com.artemchep.keyguard.common.usecase.PrepareGoogleDriveLocation
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileQuery

class PrepareGoogleDriveLocationImpl(
    private val clientFactory: GoogleDriveClientFactory,
) : PrepareGoogleDriveLocation {
    override fun invoke(
        request: PrepareGoogleDriveLocation.Request,
    ): IO<GoogleDriveLocation> = ioEffect {
        val client = clientFactory.create(request.account)
        try {
            val folder = findOrCreateFolder(
                client = client,
                folderId = request.folderId,
                folderName = request.folderName.trim(),
            )
            when (request) {
                is PrepareGoogleDriveLocation.Request.Folder -> GoogleDriveLocation.Folder(
                    account = request.account,
                    folderId = folder.id,
                    folderName = folder.name,
                )

                is PrepareGoogleDriveLocation.Request.NewDatabase -> reserveDatabase(
                    client = client,
                    request = request,
                    folder = folder,
                )
            }
        } finally {
            client.close()
        }
    }

    private suspend fun findOrCreateFolder(
        client: GoogleDriveClient,
        folderId: String?,
        folderName: String,
    ): GoogleDriveFile {
        val picked = folderId
            ?.let { id -> client.getFile(id) }
            ?.takeIf { file -> file.isFolder && !file.trashed && file.name == folderName }
        if (picked != null) {
            return picked
        }
        val query = GoogleDriveFileQuery(
            parentId = GoogleDrive.ROOT_FOLDER_ID,
            name = folderName,
            mimeType = GoogleDrive.MIME_TYPE_FOLDER,
        )
        return client.listAllFiles(query)
            .oldestFirst()
            .firstOrNull()
            ?: client.createFolder(
                name = folderName,
                parentId = GoogleDrive.ROOT_FOLDER_ID,
            )
    }

    private suspend fun reserveDatabase(
        client: GoogleDriveClient,
        request: PrepareGoogleDriveLocation.Request.NewDatabase,
        folder: GoogleDriveFile,
    ): GoogleDriveLocation.File {
        val fileName = request.fileName.trim()
        val query = GoogleDriveFileQuery(
            parentId = folder.id,
            name = fileName,
        )
        if (client.listAllFiles(query).isNotEmpty()) {
            throw KeePassFileAlreadyExistsException()
        }
        // The first save creates the file with this ID, so that a second
        // device can not create it as well.
        val fileId = client.generateFileIds(count = 1).single()
        return GoogleDriveLocation.File(
            account = request.account,
            fileId = fileId,
            fileName = fileName,
            parentId = folder.id,
            pathHint = "${folder.name}/$fileName",
        )
    }
}
