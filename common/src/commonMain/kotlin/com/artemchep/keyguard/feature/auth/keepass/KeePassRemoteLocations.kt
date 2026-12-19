package com.artemchep.keyguard.feature.auth.keepass

import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.S3Location
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.feature.googledrive.GoogleDriveSettingsResult
import com.artemchep.keyguard.feature.googledrive.GoogleDriveSettingsRoute
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.s3.S3SettingsResult
import com.artemchep.keyguard.feature.s3.S3SettingsRoute
import com.artemchep.keyguard.feature.webdav.WebDavSettingsRoute

private fun KeePassLoginLocations.onWebDavLocationSelected(
    result: com.artemchep.keyguard.feature.webdav.WebDavSettingsResult,
) {
    val webDav = KeePassLoginState.WebDav(
        url = result.url,
        username = result.username,
        password = result.password,
    )
    databaseLocationSink.value = LOCATION_WEBDAV
    webDavSink.value = webDav
    clearRemoteLocations(keep = LOCATION_WEBDAV)
    dbFileSink.value = webDav.toKeePassLoginFile()
}

private fun KeePassLoginLocations.onS3LocationSelected(result: S3SettingsResult) {
    val location = result.location as? S3Location.Object
        ?: return
    val s3 = location.toKeePassLoginS3()
    databaseLocationSink.value = LOCATION_S3
    s3Sink.value = s3
    clearRemoteLocations(keep = LOCATION_S3)
    dbFileSink.value = s3.toKeePassLoginFile()
}

private fun KeePassLoginLocations.onGoogleDriveLocationSelected(result: GoogleDriveSettingsResult) {
    val location = result.location as? GoogleDriveLocation.File
        ?: return
    databaseLocationSink.value = LOCATION_GOOGLE_DRIVE
    googleDriveSink.value = location
    clearRemoteLocations(keep = LOCATION_GOOGLE_DRIVE)
    dbFileSink.value = location.toKeePassLoginFile()
}

internal fun KeePassLoginLocations.onSelectGoogleDriveLocation(
    account: OAuthAccount? = googleDriveSink.value?.account,
) {
    val googleDrive = googleDriveSink.value
    val route = registerRouteResultReceiver(
        route = GoogleDriveSettingsRoute(
            args = GoogleDriveSettingsRoute.Args(
                account = account,
                folderName = googleDrive?.pathHint
                    ?.substringBeforeLast('/', missingDelimiterValue = "")
                    .orEmpty(),
                fileName = googleDrive?.fileName.orEmpty(),
                purpose = GoogleDriveSettingsRoute.Purpose.KeePassDatabase,
                keePassMode = when (tabSink.value) {
                    MODE_NEW -> GoogleDriveSettingsRoute.KeePassMode.Create
                    else -> GoogleDriveSettingsRoute.KeePassMode.Open
                },
            ),
        ),
    ) { result ->
        onGoogleDriveLocationSelected(result)
    }
    scope.navigate(NavigationIntent.NavigateToRoute(route))
}

/**
 * The Google Drive screen depends on the mode, so before one is selected
 * the button only switches the location, like a local file, and selecting
 * the mode opens the screen.
 */
internal fun KeePassLoginLocations.onSelectGoogleDriveButton() {
    if (tabSink.value != null) {
        onSelectGoogleDriveLocation()
        return
    }
    databaseLocationSink.value = LOCATION_GOOGLE_DRIVE
    clearRemoteLocations(keep = LOCATION_GOOGLE_DRIVE)
    dbFileSink.value = googleDriveSink.value?.toKeePassLoginFile()
}

internal fun KeePassLoginLocations.onSelectS3Location() {
    val s3 = s3Sink.value
    val route = registerRouteResultReceiver(
        route = S3SettingsRoute(
            args = S3SettingsRoute.Args(
                endpoint = s3?.endpoint.orEmpty(),
                region = s3?.region.orEmpty(),
                bucket = s3?.bucket.orEmpty(),
                path = s3?.key.orEmpty(),
                accessKeyId = s3?.accessKeyId.orEmpty(),
                secretAccessKey = s3?.secretAccessKey.orEmpty(),
                pathStyle = s3?.pathStyle ?: true,
                purpose = S3SettingsRoute.Purpose.KeePassDatabase,
                keePassMode = when (tabSink.value) {
                    MODE_NEW -> S3SettingsRoute.KeePassMode.Create
                    else -> S3SettingsRoute.KeePassMode.Open
                },
            ),
        ),
    ) { result ->
        onS3LocationSelected(result)
    }
    scope.navigate(NavigationIntent.NavigateToRoute(route))
}

internal fun KeePassLoginLocations.onSelectWebDavLocation() {
    val webDav = webDavSink.value
    val route = registerRouteResultReceiver(
        route = WebDavSettingsRoute(
            args = WebDavSettingsRoute.Args(
                url = webDav?.url.orEmpty(),
                username = webDav?.username.orEmpty(),
                password = webDav?.password.orEmpty(),
                purpose = WebDavSettingsRoute.Purpose.KeePassDatabase,
                keePassMode = when (tabSink.value) {
                    MODE_NEW -> WebDavSettingsRoute.KeePassMode.Create
                    else -> WebDavSettingsRoute.KeePassMode.Open
                },
            ),
        ),
    ) { result ->
        onWebDavLocationSelected(result)
    }
    scope.navigate(NavigationIntent.NavigateToRoute(route))
}

internal fun KeePassLoginLocations.onSelectRemoteLocation(location: String) {
    when (location) {
        LOCATION_WEBDAV -> onSelectWebDavLocation()
        LOCATION_S3 -> onSelectS3Location()
        LOCATION_GOOGLE_DRIVE -> onSelectGoogleDriveLocation()
    }
}
