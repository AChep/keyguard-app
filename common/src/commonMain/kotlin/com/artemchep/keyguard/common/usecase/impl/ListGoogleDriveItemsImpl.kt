package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveKeyguardFiles
import com.artemchep.keyguard.common.service.googledrive.listAllFiles
import com.artemchep.keyguard.common.usecase.ListGoogleDriveItems
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleDriveAppProperty
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileQuery

class ListGoogleDriveItemsImpl(
    private val clientFactory: GoogleDriveClientFactory,
) : ListGoogleDriveItems {
    override fun invoke(
        request: ListGoogleDriveItems.Request,
    ): IO<List<ListGoogleDriveItems.Item>> = ioEffect {
        val client = clientFactory.create(request.account)
        try {
            val items = when (request.kind) {
                ListGoogleDriveItems.Kind.Folders -> listFolders(client)
                ListGoogleDriveItems.Kind.Databases -> listDatabases(client)
            }
            items.sortedWith { a, b ->
                a.name.compareTo(b.name, ignoreCase = true)
                    .takeIf { it != 0 }
                    ?: a.parentName.orEmpty().compareTo(b.parentName.orEmpty(), ignoreCase = true)
            }
        } finally {
            client.close()
        }
    }

    private suspend fun listFolders(
        client: GoogleDriveClient,
    ): List<ListGoogleDriveItems.Item> {
        // Backups keep their subfolders inside the folder that the user
        // picked, so only the top level lists folders to pick.
        val query = GoogleDriveFileQuery(
            parentId = GoogleDrive.ROOT_FOLDER_ID,
            mimeType = GoogleDrive.MIME_TYPE_FOLDER,
        )
        return client.listAllFiles(query).map { folder ->
            ListGoogleDriveItems.Item(
                id = folder.id,
                name = folder.name,
                parentId = null,
                parentName = null,
            )
        }
    }

    private suspend fun listDatabases(
        client: GoogleDriveClient,
    ): List<ListGoogleDriveItems.Item> {
        val databasesQuery = GoogleDriveFileQuery(
            appProperty = GoogleDriveAppProperty(
                key = GoogleDriveKeyguardFiles.APP_PROPERTY,
                value = GoogleDriveKeyguardFiles.APP_PROPERTY_KEEPASS,
            ),
        )
        val databases = client.listAllFiles(databasesQuery)
        if (databases.isEmpty()) {
            return emptyList()
        }
        val foldersQuery = GoogleDriveFileQuery(
            mimeType = GoogleDrive.MIME_TYPE_FOLDER,
        )
        val folderNames = client.listAllFiles(foldersQuery)
            .associate { folder -> folder.id to folder.name }
        return databases.map { file ->
            val parentId = file.parents.firstOrNull()
            ListGoogleDriveItems.Item(
                id = file.id,
                name = file.name,
                parentId = parentId,
                parentName = parentId?.let(folderNames::get),
            )
        }
    }
}
