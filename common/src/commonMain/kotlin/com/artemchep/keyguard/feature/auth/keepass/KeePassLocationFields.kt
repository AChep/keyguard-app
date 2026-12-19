package com.artemchep.keyguard.feature.auth.keepass

import arrow.core.partially1
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.create_database
import com.artemchep.keyguard.res.database_location_google_drive
import com.artemchep.keyguard.res.database_location_local
import com.artemchep.keyguard.res.database_location_s3
import com.artemchep.keyguard.res.database_location_webdav
import com.artemchep.keyguard.res.open_database
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

internal class KeePassLocationFields(
    val dbFile: StateFlow<KeePassLoginState.FileItem>,
    val keyFile: StateFlow<KeePassLoginState.FileItem>,
    val databaseLocation: StateFlow<KeePassLoginState.DatabaseLocation>,
    val tabs: StateFlow<KeePassLoginState.Tabs>,
)

internal suspend fun KeePassLoginLocations.present(
    screenScope: CoroutineScope,
    isGoogleDriveAvailable: Boolean,
): KeePassLocationFields = KeePassLocationFields(
    dbFile = databaseField(screenScope),
    keyFile = keyField(screenScope),
    databaseLocation = locationField(screenScope, isGoogleDriveAvailable),
    tabs = modeField(screenScope),
)

private suspend fun KeePassLoginLocations.modeField(screenScope: CoroutineScope): StateFlow<KeePassLoginState.Tabs> {
    val tabs = listOf(
        KeePassLoginType(
            key = MODE_OPEN,
            title = TextHolder.Res(Res.string.open_database),
            checked = false,
            onClick = ::onSelectMode
                .partially1(MODE_OPEN),
        ),
        KeePassLoginType(
            key = MODE_NEW,
            title = TextHolder.Res(Res.string.create_database),
            checked = false,
            onClick = ::onSelectMode
                .partially1(MODE_NEW),
        ),
    )
    return tabSink
        .map { mode ->
            val tabs = tabs
                .map { tab ->
                    tab.copy(
                        checked = tab.key == mode,
                    )
                }
                .toImmutableList()
            KeePassLoginState.Tabs(
                items = tabs,
            )
        }
        .stateIn(screenScope)
}

private suspend fun KeePassLoginLocations.locationField(
    screenScope: CoroutineScope,
    isGoogleDriveAvailable: Boolean,
) = databaseLocationSink
    .map { location ->
        val type = when (location) {
            LOCATION_WEBDAV -> KeePassLoginState.DatabaseLocation.Type.WebDav
            LOCATION_S3 -> KeePassLoginState.DatabaseLocation.Type.S3
            LOCATION_GOOGLE_DRIVE -> KeePassLoginState.DatabaseLocation.Type.GoogleDrive
            else -> KeePassLoginState.DatabaseLocation.Type.Local
        }
        val items = listOf(
            KeePassLoginState.DatabaseLocation.Item(
                type = KeePassLoginState.DatabaseLocation.Type.Local,
                title = TextHolder.Res(Res.string.database_location_local),
                checked = type == KeePassLoginState.DatabaseLocation.Type.Local,
                onClick = ::onSelectLocalLocation,
            ),
            KeePassLoginState.DatabaseLocation.Item(
                type = KeePassLoginState.DatabaseLocation.Type.WebDav,
                title = TextHolder.Res(Res.string.database_location_webdav),
                checked = type == KeePassLoginState.DatabaseLocation.Type.WebDav,
                onClick = ::onSelectWebDavLocation,
            ),
            KeePassLoginState.DatabaseLocation.Item(
                type = KeePassLoginState.DatabaseLocation.Type.S3,
                title = TextHolder.Res(Res.string.database_location_s3),
                checked = type == KeePassLoginState.DatabaseLocation.Type.S3,
                onClick = ::onSelectS3Location,
            ),
            KeePassLoginState.DatabaseLocation.Item(
                type = KeePassLoginState.DatabaseLocation.Type.GoogleDrive,
                title = TextHolder.Res(Res.string.database_location_google_drive),
                checked = type == KeePassLoginState.DatabaseLocation.Type.GoogleDrive,
                onClick = ::onSelectGoogleDriveButton,
            ).takeIf { isGoogleDriveAvailable },
        ).filterNotNull().toImmutableList()
        KeePassLoginState.DatabaseLocation(
            type = type,
            items = items,
        )
    }
    .stateIn(screenScope)

private suspend fun KeePassLoginLocations.databaseField(screenScope: CoroutineScope) = dbFileSink
    .map { file ->
        val onClear = if (file != null) {
            // lambda
            {
                dbFileSink.value = null
                clearRemoteLocations()
            }
        } else {
            null
        }
        KeePassLoginState.FileItem(
            onClick = {
                when (val location = databaseLocationSink.value) {
                    LOCATION_WEBDAV,
                    LOCATION_S3,
                    LOCATION_GOOGLE_DRIVE,
                    -> onSelectRemoteLocation(location)

                    else -> onSelectDbFile()
                }
            },
            onClear = onClear,
            file = file,
        )
    }
    .stateIn(screenScope)

private suspend fun KeePassLoginLocations.keyField(screenScope: CoroutineScope) = keyFileSink
    .map { file ->
        val onClear = if (file != null) {
            // lambda
            {
                keyFileSink.value = null
            }
        } else {
            null
        }
        KeePassLoginState.FileItem(
            onClick = ::onSelectKeyFile,
            onClear = onClear,
            file = file,
        )
    }
    .stateIn(screenScope)
