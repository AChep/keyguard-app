package com.artemchep.keyguard.apple.settings

import com.artemchep.keyguard.apple.core.DetailSession
import com.artemchep.keyguard.apple.core.GoogleDriveSettingsSnapshot
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.RemoteSettingsSheets
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.backup.BackupStoreKind
import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.feature.googledrive.GoogleDriveSettingsResult
import com.artemchep.keyguard.feature.googledrive.GoogleDriveSettingsRoute
import com.artemchep.keyguard.feature.googledrive.toBackupStoreConfig
import com.artemchep.keyguard.feature.googledrive.toSettingsRoute
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter

/** Opens the Google Drive settings sheet of a wizard, in the scope of its vault session. */
internal class BackupSetupGoogleDrive(
    val sheets: RemoteSettingsSheets,
    val isAvailable: Boolean,
    val open: (
        route: GoogleDriveSettingsRoute,
        transmitter: RouteResultTransmitter<GoogleDriveSettingsResult>,
        onChange: (GoogleDriveSettingsSnapshot?) -> Unit,
    ) -> Unit,
)

/** One wizard's draft, verification, and completion. Methods and callbacks are main-confined. */
@Suppress("TooManyFunctions")
class BackupSetupSession internal constructor(
    private val googleDrive: BackupSetupGoogleDrive? = null,
    private val subscribe: (
        publish: (BackupSetupSnapshot, BackupSetupEditor?) -> Unit,
        complete: () -> Unit,
    ) -> KeyguardCancellable,
) {
    private val session = DetailSession<BackupSetupSnapshot, BackupSetupEditor?>()

    private var onGoogleDriveChange: ((GoogleDriveSettingsSnapshot?) -> Unit)? = null

    /** The Google Drive settings sheet that [chooseGoogleDriveFolder] opens; null in a build without one. */
    val settingsSheets: RemoteSettingsSheets?
        get() = googleDrive?.sheets

    /** Whether this build can back up to Google Drive on this platform. */
    val isGoogleDriveAvailable: Boolean
        get() = googleDrive?.isAvailable == true

    fun observe(
        onChange: (BackupSetupSnapshot) -> Unit,
        onClose: () -> Unit,
        onGoogleDriveChange: (GoogleDriveSettingsSnapshot?) -> Unit = {},
    ): KeyguardCancellable {
        this.onGoogleDriveChange = onGoogleDriveChange
        val subscription = session.observe(
            onChange = { snapshot -> onChange(snapshot.copy(isGoogleDriveAvailable = isGoogleDriveAvailable)) },
            onClose = onClose,
            subscribe = subscribe,
        )
        return KeyguardCancellable {
            googleDrive?.sheets?.cancel()
            this.onGoogleDriveChange = null
            subscription.cancel()
        }
    }

    /** Opens the Google Drive settings of the draft's Google Drive location. */
    fun chooseGoogleDriveFolder() = session.withActions { editor ->
        val googleDrive = googleDrive ?: return@withActions
        val store = editor?.googleDriveStore ?: return@withActions
        val transmitter = object : RouteResultTransmitter<GoogleDriveSettingsResult> {
            override fun invoke(p1: GoogleDriveSettingsResult) {
                val folder = p1.location as? GoogleDriveLocation.Folder
                    ?: return
                session.withActions { current ->
                    current?.edit { setStore(folder.toBackupStoreConfig()) }
                }
            }
        }
        googleDrive.open(store.toSettingsRoute(), transmitter) { snapshot -> onGoogleDriveChange?.invoke(snapshot) }
    }

    fun setIncludeAttachments(value: Boolean) = session.withActions { it?.edit { setIncludeAttachments(value) } }

    fun setPassword(text: String) = session.withActions { it?.edit { setPassword(text) } }

    fun restorePassword() = session.withActions { it?.restorePassword() }

    fun setStoreKind(kind: String) = session.withActions {
        val storeKind = when (kind) {
            "local" -> BackupStoreKind.Local
            "webdav" -> BackupStoreKind.WebDav
            "s3" -> BackupStoreKind.S3
            "googledrive" -> BackupStoreKind.GoogleDrive
            else -> return@withActions
        }
        it?.edit { setStoreKind(storeKind) }
    }

    /** The owning Swift picker supplies the folder's persistent security-scoped grant. */
    fun setLocalDirectory(path: String, accessToken: String) = session.withActions {
        it?.edit {
            if (config.store is BackupStoreConfig.Local) {
                setStore(BackupStoreConfig.Local(path = path, accessToken = FileAccessToken(accessToken)))
            }
        }
    }

    fun setWebDav(url: String, username: String, password: String) = session.withActions {
        it?.edit { setWebDav(url, username, password) }
    }

    /** An empty [secretAccessKey] keeps the saved key while the endpoint, bucket and access key are unchanged. */
    fun setS3(
        endpoint: String,
        region: String,
        bucket: String,
        prefix: String,
        accessKeyId: String,
        secretAccessKey: String,
        pathStyle: Boolean,
    ) = session.withActions {
        it?.edit { setS3(endpoint, region, bucket, prefix, accessKeyId, secretAccessKey, pathStyle) }
    }

    /** Whether [setS3] with an empty secret access key keeps the key of this account. */
    fun keepsS3SecretAccessKey(endpoint: String, bucket: String, accessKeyId: String): Boolean {
        var keeps = false
        session.withActions { keeps = it?.keepsS3SecretAccessKey(endpoint, bucket, accessKeyId) == true }
        return keeps
    }

    /** The `S3FormError` name of the first invalid [setS3] value, or null when all are valid. */
    fun s3ErrorKind(
        endpoint: String,
        region: String,
        bucket: String,
        prefix: String,
        accessKeyId: String,
        secretAccessKey: String,
        pathStyle: Boolean,
    ): String? {
        var kind: String? = null
        session.withActions {
            kind = it?.s3Error(endpoint, region, bucket, prefix, accessKeyId, secretAccessKey, pathStyle)?.name
        }
        return kind
    }

    fun setRetention(maxSnapshots: Int) = session.withActions { it?.edit { setRetention(maxSnapshots) } }

    fun submit() = session.withActions { it?.submit() }

    fun close() = session.close()
}
