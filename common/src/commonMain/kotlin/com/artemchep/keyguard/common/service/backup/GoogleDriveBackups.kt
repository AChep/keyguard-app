package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.build.BuildKonfig
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveAuthService

/**
 * Whether backup setup and restore offer Google Drive.
 *
 * Off by default. The
 * [Drive API Terms of Service](https://developers.google.com/workspace/drive/api/terms)
 * say: "The Drive API is not allowed for certain use cases without Google's
 * express prior written consent, including the following: Backup of user or
 * app content from a developer's app or project to Drive."
 *
 * The store, and a Google Drive destination that a dev build already saved,
 * keep working. The `googleDriveBackupsEnabled` Gradle property turns it on.
 */
val GoogleDriveAuthService.isBackupAvailable: Boolean
    get() = BuildKonfig.googleDriveBackupsEnabled && isAvailable
