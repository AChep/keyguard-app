package com.artemchep.keyguard.di

import com.artemchep.keyguard.build.BuildKonfig
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentFileStoreImpl
import com.artemchep.keyguard.common.service.backup.BackupDiagnostics
import com.artemchep.keyguard.common.service.backup.BackupEnrollment
import com.artemchep.keyguard.common.service.backup.BackupRepository
import com.artemchep.keyguard.common.service.backup.BackupRepositoryZipImpl
import com.artemchep.keyguard.common.service.backup.BackupRunService
import com.artemchep.keyguard.common.service.backup.GoogleDriveBackupObjectStoreFactory
import com.artemchep.keyguard.common.service.backup.S3BackupObjectStoreFactory
import com.artemchep.keyguard.common.service.backup.WebDavBackupObjectStoreFactory
import com.artemchep.keyguard.common.service.credentialexchange.CxfExportService
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfExportServiceImpl
import com.artemchep.keyguard.common.service.crypto.SshKeyPkcs8Exporter
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoaderImpl
import com.artemchep.keyguard.common.service.download.DownloadService
import com.artemchep.keyguard.common.service.download.DownloadServiceImpl
import com.artemchep.keyguard.common.service.download.DownloadTask
import com.artemchep.keyguard.common.service.dragout.PreparedContentStore
import com.artemchep.keyguard.common.service.download.DownloadTaskImpl
import com.artemchep.keyguard.common.service.export.JsonExportService
import com.artemchep.keyguard.common.service.export.impl.JsonExportServiceImpl
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveAuthService
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveAuthServiceImpl
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.GoogleDrivePicker
import com.artemchep.keyguard.common.service.googledrive.GoogleDrivePickerConfig
import com.artemchep.keyguard.common.service.googledrive.GoogleDrivePickerImpl
import com.artemchep.keyguard.common.service.googledrive.KtorGoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.identifyGoogleDriveUser
import com.artemchep.keyguard.common.service.http.StorageHttpClient
import com.artemchep.keyguard.common.service.imports.BackupImportService
import com.artemchep.keyguard.common.service.imports.ImportService
import com.artemchep.keyguard.common.service.imports.impl.ImportServiceImpl
import com.artemchep.keyguard.common.service.imports.impl.keyguardbackup.BackupImportServiceImpl
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.s3.KtorS3ClientFactory
import com.artemchep.keyguard.common.service.s3.S3ClientFactory
import com.artemchep.keyguard.common.service.webdav.KtorWebDavClientFactory
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.common.usecase.CheckS3Connection
import com.artemchep.keyguard.common.usecase.GpgKeyExport
import com.artemchep.keyguard.common.usecase.GpgKeyPrivateExport
import com.artemchep.keyguard.common.usecase.GpgKeyPublicExport
import com.artemchep.keyguard.common.usecase.KeyCertificateExport
import com.artemchep.keyguard.common.usecase.KeyPairExport
import com.artemchep.keyguard.common.usecase.KeyPrivateExport
import com.artemchep.keyguard.common.usecase.KeyPublicExport
import com.artemchep.keyguard.common.usecase.ListGoogleDriveItems
import com.artemchep.keyguard.common.usecase.ListS3Directory
import com.artemchep.keyguard.common.usecase.PrepareGoogleDriveLocation
import com.artemchep.keyguard.common.usecase.RemoveAttachment
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.impl.CheckS3ConnectionImpl
import com.artemchep.keyguard.common.usecase.impl.GpgKeyExportImpl
import com.artemchep.keyguard.common.usecase.impl.GpgKeyPrivateExportImpl
import com.artemchep.keyguard.common.usecase.impl.GpgKeyPublicExportImpl
import com.artemchep.keyguard.common.usecase.impl.KeyCertificateExportImpl
import com.artemchep.keyguard.common.usecase.impl.KeyPairExportImpl
import com.artemchep.keyguard.common.usecase.impl.KeyPrivateExportImpl
import com.artemchep.keyguard.common.usecase.impl.KeyPublicExportImpl
import com.artemchep.keyguard.common.usecase.impl.ListGoogleDriveItemsImpl
import com.artemchep.keyguard.common.usecase.impl.ListS3DirectoryImpl
import com.artemchep.keyguard.common.usecase.impl.PrepareGoogleDriveLocationImpl
import com.artemchep.keyguard.common.usecase.impl.RemoveAttachmentImpl
import com.artemchep.keyguard.crypto.NativeSshKeyPkcs8Exporter
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.impl.PendingUploadCoordinatorImpl
import com.artemchep.keyguard.util.googledrive.KtorGoogleOAuthClient
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.dsl.onClose
import org.koin.plugin.module.dsl.single
import kotlin.time.Clock

internal class ApplicationTransfersModule {
    val module = module {
        single<PreparedContentStore> {
            PreparedContentStore(
                scope = getKoin().get<WindowCoroutineScope>(),
                logRepository = get(),
            )
        } onClose { it?.close() }

        single<DownloadTask> {
            DownloadTaskImpl(
                httpClient = get(),
                fileEncryptionCodec = get(),
                stagingSpoolFactory = get(),
            )
        }

        single<DownloadAttachmentSourceLoaderImpl>() bind DownloadAttachmentSourceLoader::class

        single<KtorWebDavClientFactory>() bind WebDavClientFactory::class

        single<StorageHttpClient>()

        single<KtorS3ClientFactory>() bind S3ClientFactory::class

        single<GoogleDriveAuthService> {
            val httpClient = get<StorageHttpClient>()
            GoogleDriveAuthServiceImpl(
                tokenSource = get(),
                oauthClient = lazy { KtorGoogleOAuthClient(httpClient.client) },
                identify = { accessToken -> identifyGoogleDriveUser(httpClient.client, accessToken) },
                cryptoGenerator = get(),
                base64Service = get(),
                clock = Clock.System,
            )
        }

        single<KtorGoogleDriveClientFactory>() bind GoogleDriveClientFactory::class

        single<GoogleDrivePicker> {
            GoogleDrivePickerImpl(
                authService = get(),
                clientFactory = get(),
                cryptoGenerator = get(),
                config = GoogleDrivePickerConfig.of(
                    apiKey = BuildKonfig.googleDrivePickerApiKey,
                    appId = BuildKonfig.googleDrivePickerAppId,
                ),
            )
        }

        single<ListGoogleDriveItemsImpl>() bind ListGoogleDriveItems::class

        single<PrepareGoogleDriveLocationImpl>() bind PrepareGoogleDriveLocation::class

        single<WebDavBackupObjectStoreFactory> {
            WebDavBackupObjectStoreFactory(
                // Repository identity checks must bypass HTTP caches and redirects.
                webDavClientFactory = if (isPortable) {
                    KtorWebDavClientFactory(get<StorageHttpClient>().client, get())
                } else {
                    get<WebDavClientFactory>()
                },
                stagingSpoolFactory = get(),
            )
        }

        single<S3BackupObjectStoreFactory>()

        single<GoogleDriveBackupObjectStoreFactory>()

        single<CheckS3ConnectionImpl>() bind CheckS3Connection::class

        single<ListS3DirectoryImpl>() bind ListS3Directory::class

        single<SshKeyPkcs8Exporter> {
            NativeSshKeyPkcs8Exporter
        }

        single<DownloadServiceImpl>() bind DownloadService::class

        single<RemoveAttachmentImpl>() bind RemoveAttachment::class

        single<PendingUploadCoordinatorImpl>() bind PendingUploadCoordinator::class

        single<OfflineAttachmentFileStoreImpl>() bind OfflineAttachmentFileStore::class

        single<ImportServiceImpl>() bind ImportService::class

        single<BackupImportServiceImpl>() bind BackupImportService::class

        single<JsonExportServiceImpl>() bind JsonExportService::class

        single<CxfExportService> {
            CxfExportServiceImpl(
                passkeyCrypto = get(),
                sshKeyPkcs8Exporter = get(),
            )
        }

        single<KeyPairExportImpl>() bind KeyPairExport::class

        single<KeyPublicExportImpl>() bind KeyPublicExport::class

        single<KeyPrivateExportImpl>() bind KeyPrivateExport::class

        single<KeyCertificateExportImpl>() bind KeyCertificateExport::class

        single<GpgKeyExportImpl>() bind GpgKeyExport::class

        single<GpgKeyPublicExportImpl>() bind GpgKeyPublicExport::class

        single<GpgKeyPrivateExportImpl>() bind GpgKeyPrivateExport::class

        single<BackupRepositoryZipImpl>() bind BackupRepository::class
        single<BackupEnrollment>()

        single<BackupRunService> {
            BackupRunService(
                getVaultSession = get(),
                backupConfigSessionAccess = get(),
                backupRunnerSessionAccess = get(),
                sessionReadRepository = get(),
                vaultSessionLocker = get(),
                diagnostics = BackupDiagnostics(logRepository = get<LogRepository>()),
            )
        }
    }
}
