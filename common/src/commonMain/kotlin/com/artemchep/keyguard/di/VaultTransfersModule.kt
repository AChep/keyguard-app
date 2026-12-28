package com.artemchep.keyguard.di

import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFetcher
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentNetworkGate
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReader
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentService
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentFetcherImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentNetworkGateImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentReaderImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentReconcilerImpl
import com.artemchep.keyguard.common.service.attachment.offline.impl.OfflineAttachmentServiceImpl
import com.artemchep.keyguard.common.service.download.BitwardenAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.BitwardenAttachmentHttpClientProvider
import com.artemchep.keyguard.common.service.download.BitwardenAttachmentHttpClientProviderImpl
import com.artemchep.keyguard.common.service.backup.BackupConfigRepository
import com.artemchep.keyguard.common.service.backup.BackupConfigRepositoryImpl
import com.artemchep.keyguard.common.service.backup.BackupDiagnostics
import com.artemchep.keyguard.common.service.backup.BackupRunService
import com.artemchep.keyguard.common.service.backup.BackupRunner
import com.artemchep.keyguard.common.service.download.KeePassAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.KeePassAttachmentSourceLoaderImpl
import com.artemchep.keyguard.common.service.download.NativeAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.NativeAttachmentSourceLoaderImpl
import com.artemchep.keyguard.common.service.download.KeePassAttachmentSourceResolverImpl
import com.artemchep.keyguard.common.service.export.ExportVaultDataService
import com.artemchep.keyguard.common.service.export.ExportVaultDataServiceImpl
import com.artemchep.keyguard.common.service.export.KdbxExportService
import com.artemchep.keyguard.common.service.export.impl.KdbxExportServiceImpl
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.keepass.DefaultKeePassAttachmentStorageFactory
import com.artemchep.keyguard.common.service.keepass.KeePassAttachmentReader
import com.artemchep.keyguard.common.service.keyvalue.VaultSettingsKeyValueStore
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.common.service.text.Base32Service
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.BackupSettings
import com.artemchep.keyguard.common.usecase.CanPreviewAttachment
import com.artemchep.keyguard.common.usecase.DownloadAttachment
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.common.usecase.ExportLogs
import com.artemchep.keyguard.common.usecase.GetAttachmentOfflineStatus
import com.artemchep.keyguard.common.usecase.GetAttachmentPreview
import com.artemchep.keyguard.common.usecase.PrepareAttachmentContent
import com.artemchep.keyguard.common.usecase.impl.PrepareAttachmentContentImpl
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.PinAttachmentOffline
import com.artemchep.keyguard.common.usecase.RetryAttachmentOffline
import com.artemchep.keyguard.common.usecase.UnpinAttachmentOffline
import com.artemchep.keyguard.common.usecase.UploadGpgPublicKey
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.impl.BackupSettingsImpl
import com.artemchep.keyguard.common.usecase.impl.CanPreviewAttachmentImpl
import com.artemchep.keyguard.common.usecase.impl.DownloadAttachmentImpl2
import com.artemchep.keyguard.common.usecase.impl.DownloadAttachmentMetadataImpl2
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentOfflineStatusImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentPreviewImpl
import com.artemchep.keyguard.common.usecase.impl.MarkBackupAsDirtyImpl
import com.artemchep.keyguard.common.usecase.impl.OfflineFirstDownloadAttachmentMetadata
import com.artemchep.keyguard.common.usecase.impl.PinAttachmentOfflineImpl
import com.artemchep.keyguard.common.usecase.impl.RetryAttachmentOfflineImpl
import com.artemchep.keyguard.common.usecase.impl.UnpinAttachmentOfflineImpl
import com.artemchep.keyguard.common.usecase.impl.UploadGpgPublicKeyImpl
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.KeePassCipherCodec
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadGarbageCollector
import com.artemchep.keyguard.provider.bitwarden.upload.impl.PendingUploadGarbageCollectorImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ExportLogsImpl
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeAttachmentStore
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.plugin.module.dsl.scoped

internal class VaultTransfersModule {
    val module = module {
        scope<VaultSessionScope> {
            scoped<BitwardenAttachmentSourceLoader>()
            scoped<BitwardenAttachmentHttpClientProviderImpl>() bind BitwardenAttachmentHttpClientProvider::class
            scoped<BackupConfigRepository> {
                BackupConfigRepositoryImpl(
                    store = get<VaultSettingsKeyValueStore>(),
                    runMutex = if (isPortable) get<BackupRunService>().runMutex else null,
                    json = get(),
                )
            }

            scoped<MarkBackupAsDirtyImpl>() bind MarkBackupAsDirty::class

            scoped<NativeAttachmentSourceLoaderImpl>() bind NativeAttachmentSourceLoader::class

            scoped<KeePassAttachmentSourceLoader> {
                KeePassAttachmentSourceLoaderImpl(
                    keePassSourceResolver = KeePassAttachmentSourceResolverImpl(
                        tokenRepository = get<ServiceTokenRepository>(),
                        cipherRepository = get<BitwardenCipherRepository>(),
                        base32Service = get<Base32Service>(),
                    ),
                    keePassAttachmentReader = KeePassAttachmentReader(
                        base64Service = get<Base64Service>(),
                        storageFactory = DefaultKeePassAttachmentStorageFactory(
                            fileService = get<FileService>(),
                            webDavClientFactory = get(),
                            s3ClientFactory = get(),
                            googleDriveClientFactory = get(),
                        ),
                        stagingSpoolFactory = get<StagingSpoolFactory>(),
                    ),
                )
            }

            scoped<ExportVaultDataServiceImpl>() bind ExportVaultDataService::class

            scoped<KdbxExportService> {
                KdbxExportServiceImpl(
                    vault = get(),
                    cipherRepository = get(),
                    getFolderTreeById = get(),
                    cipherCodec = KeePassCipherCodec(
                        cryptoGenerator = get(),
                        base32Service = get(),
                        base64Service = get(),
                        fileService = get(),
                        pendingUploadCoordinator = get(),
                        getPasswordStrength = get(),
                        json = get(),
                        gpgKeyMetadataResolver = getOrNull(),
                    ),
                    stagingSpoolFactory = get(),
                )
            }

            scoped<BackupRunner> {
                BackupRunner(
                    requireEnrollment = isPortable,
                    exportVaultDataService = get(),
                    backupRepository = get(),
                    backupObjectStoreFactory = get(),
                    cryptoGenerator = get(),
                    base64Service = get(),
                    dateFormatter = get(),
                    downloadSourceLoader = get(),
                    downloadAttachmentMetadata = get(),
                    diagnostics = BackupDiagnostics(logRepository = get<LogRepository>()),
                )
            }

            scoped<DownloadAttachmentImpl2>() bind DownloadAttachment::class

            // Resolvable by itself for the readers that must reach the real source.
            scoped<DownloadAttachmentMetadataImpl2>()

            scoped<DownloadAttachmentMetadata> {
                OfflineFirstDownloadAttachmentMetadata(
                    delegate = get<DownloadAttachmentMetadataImpl2>(),
                    repository = get(),
                    cipherRepository = get(),
                    fileStore = get(),
                    logRepository = get(),
                )
            }

            scoped<PrepareAttachmentContentImpl>() bind PrepareAttachmentContent::class

            scoped<GetAttachmentPreviewImpl>() bind GetAttachmentPreview::class

            scoped<CanPreviewAttachmentImpl>() bind CanPreviewAttachment::class

            scoped<OfflineAttachmentNetworkGate> {
                OfflineAttachmentNetworkGateImpl(
                    scope = get<WindowCoroutineScope>(),
                    getAttachmentsOfflineAll = get(),
                    getAttachmentsOfflineNetwork = get(),
                    networkCostMonitor = get(),
                )
            }

            scoped<NativeAttachmentStore>()
            scoped<OfflineAttachmentFetcher> {
                OfflineAttachmentFetcherImpl(
                    scope = get<WindowCoroutineScope>(),
                    repository = get(),
                    cipherRepository = get(),
                    // The real source, never the offline-first decorator:
                    // a fetch must not read back the copy it replaces.
                    downloadAttachmentMetadata = get<DownloadAttachmentMetadataImpl2>(),
                    native = get(),
                    sourceLoader = get(),
                    fileStore = get(),
                    base64Service = get(),
                    networkGate = get(),
                    logRepository = get(),
                )
            }

            scoped<OfflineAttachmentReader> {
                OfflineAttachmentReaderImpl(
                    repository = get(),
                    cipherRepository = get(),
                    fileStore = get(),
                    fetcher = get(),
                    // The fallback reaches the real source, never the copy.
                    downloadAttachmentMetadata = get<DownloadAttachmentMetadataImpl2>(),
                    sourceLoader = get(),
                    base64Service = get(),
                    logRepository = get(),
                )
            }

            scoped<OfflineAttachmentService> {
                OfflineAttachmentServiceImpl(
                    scope = get<WindowCoroutineScope>(),
                    repository = get(),
                    cipherRepository = get(),
                    fileStore = get(),
                    fetcher = get(),
                    networkGate = get(),
                    cryptoGenerator = get(),
                )
            }

            scoped<OfflineAttachmentReconcilerImpl>() bind OfflineAttachmentReconciler::class

            scoped<PinAttachmentOfflineImpl>() bind PinAttachmentOffline::class

            scoped<UnpinAttachmentOfflineImpl>() bind UnpinAttachmentOffline::class

            scoped<RetryAttachmentOfflineImpl>() bind RetryAttachmentOffline::class

            scoped<GetAttachmentOfflineStatusImpl>() bind GetAttachmentOfflineStatus::class

            scoped<BackupSettingsImpl>() bind BackupSettings::class

            scoped<UploadGpgPublicKeyImpl>() bind UploadGpgPublicKey::class

            scoped<ExportLogsImpl>() bind ExportLogs::class

            scoped<PendingUploadGarbageCollectorImpl> {
                PendingUploadGarbageCollectorImpl(
                    db = get(),
                    pendingUploadCoordinator = get(),
                    logRepository = get(),
                )
            } bind PendingUploadGarbageCollector::class
        }
    }
}
