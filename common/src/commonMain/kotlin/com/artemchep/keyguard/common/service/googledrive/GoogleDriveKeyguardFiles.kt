package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileQuery
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import kotlin.time.Instant

/**
 * How Keyguard marks the files that it creates in Google Drive. With the
 * `drive.file` scope Keyguard sees only its own files anyway; the marks
 * tell a KeePass database from the other files.
 */
object GoogleDriveKeyguardFiles {
    /** The app property of a KeePass database, with [APP_PROPERTY_KEEPASS] as its value. */
    const val APP_PROPERTY = "keyguard"

    const val APP_PROPERTY_KEEPASS = "kdbx"

    const val MIME_TYPE_KEEPASS = "application/x-keepass2"
}

/**
 * Lists the pages of the [query], up to [maxPages] of them: by default a
 * cap that a screen can show anyway. Null follows every page. Fail before
 * requesting the same page token twice.
 */
internal suspend fun GoogleDriveClient.listAllFiles(
    query: GoogleDriveFileQuery,
    maxPages: Int? = MAX_PAGES,
): List<GoogleDriveFile> {
    val files = mutableListOf<GoogleDriveFile>()
    val seen = hashSetOf<String>()
    var pageToken: String? = null
    var pages = 0
    do {
        if (pageToken != null && !seen.add(pageToken)) {
            throw GoogleDriveException.Protocol(
                operation = GoogleDriveOperation.List,
                fileId = null,
                detail = "repeated page token",
            )
        }
        val page = listFiles(
            query = query,
            pageToken = pageToken,
        )
        files += page.files
        pageToken = page.nextPageToken
        pages += 1
    } while (pageToken != null && (maxPages == null || pages < maxPages))
    return files
}

/**
 * Files of the same name, oldest first. Two devices may each create one;
 * the first is the one that every device uses.
 */
internal fun List<GoogleDriveFile>.oldestFirst(): List<GoogleDriveFile> =
    sortedWith(compareBy<GoogleDriveFile, Instant?>(nullsLast()) { it.createdTime }.thenBy { it.id })

/** Caps a listing for a screen at about 20,000 files. */
private const val MAX_PAGES = 20
