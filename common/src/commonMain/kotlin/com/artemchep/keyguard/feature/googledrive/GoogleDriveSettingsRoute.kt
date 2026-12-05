package com.artemchep.keyguard.feature.googledrive

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.feature.navigation.RouteForResult
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter

data class GoogleDriveSettingsRoute(
    val args: Args = Args(),
) : RouteForResult<GoogleDriveSettingsResult> {
    data class Args(
        /** The account of the location that the user edits, if any. */
        val account: OAuthAccount? = null,
        /** The folder of the backups, or of a new database. */
        val folderName: String = "",
        /** The name of a new database. */
        val fileName: String = "",
        val purpose: Purpose = Purpose.Folder,
        val keePassMode: KeePassMode = KeePassMode.Open,
    )

    enum class Purpose {
        Folder,
        KeePassDatabase,
    }

    enum class KeePassMode {
        Open,
        Create,
    }

    @Composable
    override fun Content(
        transmitter: RouteResultTransmitter<GoogleDriveSettingsResult>,
    ) {
        GoogleDriveSettingsScreen(
            route = this,
            transmitter = transmitter,
        )
    }
}

data class GoogleDriveSettingsResult(
    val location: GoogleDriveLocation,
)
