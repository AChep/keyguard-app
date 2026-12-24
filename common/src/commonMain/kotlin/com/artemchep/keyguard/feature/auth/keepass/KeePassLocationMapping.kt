package com.artemchep.keyguard.feature.auth.keepass

import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.S3AccessKey
import com.artemchep.keyguard.common.model.S3Bucket
import com.artemchep.keyguard.common.model.S3Location
import com.artemchep.keyguard.common.service.webdav.parseWebDavKeePassFileUrl
import com.artemchep.keyguard.feature.s3.s3LocationUri

internal fun KeePassLoginState.WebDav.toKeePassLoginFile() = KeePassLoginState.FileItem.File(
    uri = url,
    name = parseWebDavKeePassFileUrl(url).path,
    size = null,
)

internal fun KeePassLoginState.S3.toKeePassLoginFile() = KeePassLoginState.FileItem.File(
    uri = s3LocationUri(bucket, key),
    name = key.substringAfterLast('/'),
    size = null,
)

/**
 * A new database has a reserved file and an existing one a real file, so a
 * Google Drive location is picked again when the mode switches between them,
 * or when there is none yet.
 */
internal fun shouldPickGoogleDriveAgain(
    location: GoogleDriveLocation.File?,
    previousMode: String?,
    mode: String,
): Boolean = location == null || (previousMode == MODE_NEW) != (mode == MODE_NEW)

/** A database in Google Drive shows its folder and name. */
internal fun GoogleDriveLocation.File.toKeePassLoginFile() = KeePassLoginState.FileItem.File(
    uri = pathHint ?: fileName,
    name = fileName,
    size = null,
)

internal fun KeePassLoginState.S3.toS3Location() = S3Location.Object(
    bucket = S3Bucket(
        endpoint = endpoint,
        region = region,
        name = bucket,
        pathStyle = pathStyle,
    ),
    accessKey = S3AccessKey(
        accessKeyId = accessKeyId,
        secretAccessKey = Password(secretAccessKey),
    ),
    key = key,
)

internal fun S3Location.Object.toKeePassLoginS3() = KeePassLoginState.S3(
    endpoint = bucket.endpoint,
    region = bucket.region,
    bucket = bucket.name,
    key = key,
    accessKeyId = accessKey.accessKeyId,
    secretAccessKey = accessKey.secretAccessKey.value,
    pathStyle = bucket.pathStyle,
)
