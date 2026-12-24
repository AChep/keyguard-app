package com.artemchep.keyguard.feature.auth.keepass

import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent.Companion.mimeTypesKeePass
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope

private const val DEFAULT_DATABASE_NAME = "MyKeyguardDatabase.kdbx"

internal const val MODE_OPEN = "open"
internal const val MODE_NEW = "new"
internal const val LOCATION_LOCAL = "local"
internal const val LOCATION_WEBDAV = "webdav"
internal const val LOCATION_S3 = "s3"
internal const val LOCATION_GOOGLE_DRIVE = "googledrive"

/** One set of picker callbacks and persisted selections for the lifetime of a login. */
internal class KeePassLoginLocations(
    internal val scope: RememberStateFlowScope,
    private val passwordHandle: TextFieldHandle,
) {
    val filePickerIntentSink = EventFlow<FilePickerIntent<*>>()

    val tabSink = scope.mutablePersistedFlow<String?>("mode") {
        null
    }
    val databaseLocationSink = scope.mutablePersistedFlow("database_location") {
        LOCATION_LOCAL
    }

    val dbFileSink = scope.mutablePersistedFlow<KeePassLoginState.FileItem.File?>("db_file") {
        null
    }
    val keyFileSink = scope.mutablePersistedFlow<KeePassLoginState.FileItem.File?>("key_file") {
        null
    }
    val webDavSink = scope.mutablePersistedFlow<KeePassLoginState.WebDav?>("webdav") {
        null
    }
    val s3Sink = scope.mutablePersistedFlow<KeePassLoginState.S3?>("s3") {
        null
    }

    // The location holds the account, which a bundle can not keep as is.
    val googleDriveSink = scope.mutablePersistedFlow<GoogleDriveLocation.File?, String?>(
        key = "google_drive",
        serialize = { json, value ->
            value?.let { json.encodeToString(GoogleDriveLocation.File.serializer(), it) }
        },
        deserialize = { json, value ->
            value?.let { json.decodeFromString(GoogleDriveLocation.File.serializer(), it) }
        },
    ) {
        null
    }

    fun hasSelection() = dbFileSink.value != null || keyFileSink.value != null ||
        webDavSink.value != null || s3Sink.value != null || googleDriveSink.value != null

    /** Forgets the remote locations, except the one of [keep]. */
    fun clearRemoteLocations(keep: String? = null) {
        if (keep != LOCATION_WEBDAV) webDavSink.value = null
        if (keep != LOCATION_S3) s3Sink.value = null
        if (keep != LOCATION_GOOGLE_DRIVE) googleDriveSink.value = null
    }

    private fun FilePickerResult.toFile() = KeePassLoginState.FileItem.File(
        uri = uri.toString(),
        name = name,
        size = size,
        accessToken = accessToken,
    )

    fun onSelectLocalLocation() {
        databaseLocationSink.value = LOCATION_LOCAL
        clearRemoteLocations()
        dbFileSink.value = null
    }

    fun onSelectDbFile() {
        val intent = FilePickerIntent.OpenDocument(
            mimeTypes = mimeTypesKeePass,
            readUriPermission = true,
            writeUriPermission = true,
            persistableUriPermission = true,
        ) { info ->
            if (info != null) {
                val file = info.toFile()
                databaseLocationSink.value = LOCATION_LOCAL
                clearRemoteLocations()
                dbFileSink.value = file
            }
        }
        filePickerIntentSink.emit(intent)
    }

    fun onSelectKeyFile() {
        val intent = FilePickerIntent.OpenDocument(
            readUriPermission = true,
            persistableUriPermission = true,
        ) { info ->
            if (info != null) {
                val file = info.toFile()
                keyFileSink.value = file
            }
        }
        filePickerIntentSink.emit(intent)
    }

    private fun onSelectRemoteMode(
        location: String,
        mode: String,
    ) {
        val previousMode = tabSink.value
        tabSink.value = mode
        passwordHandle.setText("")
        keyFileSink.value = null
        if (location == LOCATION_GOOGLE_DRIVE) {
            val googleDrive = googleDriveSink.value
            if (shouldPickGoogleDriveAgain(googleDrive, previousMode, mode)) {
                googleDriveSink.value = null
                dbFileSink.value = null
                onSelectGoogleDriveLocation(googleDrive?.account)
            }
            return
        }
        val remote = if (location == LOCATION_WEBDAV) webDavSink.value else s3Sink.value
        if (remote == null) {
            onSelectRemoteLocation(location)
        }
    }

    fun onSelectMode(mode: String) {
        val location = databaseLocationSink.value
        if (location == LOCATION_WEBDAV || location == LOCATION_S3 || location == LOCATION_GOOGLE_DRIVE) {
            onSelectRemoteMode(location, mode)
            return
        }

        val onFileSelected: (FilePickerResult?) -> Unit = { info ->
            if (info != null) {
                val file = info.toFile()
                databaseLocationSink.value = LOCATION_LOCAL
                clearRemoteLocations()
                dbFileSink.value = file

                // Also change the
                // current mode and reset password.
                tabSink.value = mode
                // Command path: bumps the revision so the field's edit
                // buffer adopts the cleared text.
                passwordHandle.setText("")
                keyFileSink.value = null
            }
        }

        val intent = when (mode) {
            MODE_OPEN -> {
                FilePickerIntent.OpenDocument(
                    mimeTypes = mimeTypesKeePass,
                    readUriPermission = true,
                    writeUriPermission = true,
                    persistableUriPermission = true,
                    onResult = onFileSelected,
                )
            }

            MODE_NEW -> {
                FilePickerIntent.NewDocument(
                    fileName = DEFAULT_DATABASE_NAME,
                    readUriPermission = true,
                    writeUriPermission = true,
                    persistableUriPermission = true,
                    onResult = onFileSelected,
                )
            }

            else -> {
                // Should never happen
                return
            }
        }
        filePickerIntentSink.emit(intent)
    }
}
