package com.artemchep.keyguard.core.session

import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentDirProvider
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentDirProviderDesktop
import com.artemchep.keyguard.common.service.backup.GoogleDriveBackupObjectStoreFactory
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.util.fido2.NativeFido2Client

import com.artemchep.keyguard.common.usecase.Fido2UnlockAvailability

import arrow.core.partially1
import com.artemchep.autotype.biometricsIsSupported
import com.artemchep.keyguard.common.PlatformTemporaryArtifactRootRegistry
import com.artemchep.keyguard.common.TemporaryArtifactRoot
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.flatMap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.ioRaise
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.io.parallel
import com.artemchep.keyguard.common.model.BiometricStatus
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.model.Product
import com.artemchep.keyguard.common.model.RichResult
import com.artemchep.keyguard.common.model.Subscription
import com.artemchep.keyguard.common.service.Files
import com.artemchep.keyguard.common.service.androidipc.AndroidIpcRegistrationService
import com.artemchep.keyguard.common.service.androidipc.AndroidIpcRegistrationServiceNone
import com.artemchep.keyguard.common.service.autofill.AutofillService
import com.artemchep.keyguard.common.service.autofill.AutofillServiceStatus
import com.artemchep.keyguard.common.service.backup.BackupLocalObjectStoreFactoryTag
import com.artemchep.keyguard.common.service.backup.BackupObjectStoreFactory
import com.artemchep.keyguard.common.service.backup.BackupSchedulerWorker
import com.artemchep.keyguard.common.service.backup.LocalFolderBackupObjectStoreFactory
import com.artemchep.keyguard.common.service.backup.SelectableBackupObjectStoreFactory
import com.artemchep.keyguard.common.service.backup.S3BackupObjectStoreFactory
import com.artemchep.keyguard.common.service.backup.WebDavBackupObjectStoreFactory
import com.artemchep.keyguard.common.service.biometrics.BiometricKeyRepository
import com.artemchep.keyguard.common.service.googledrive.GoogleTokenSource
import com.artemchep.keyguard.common.service.googledrive.desktopGoogleTokenSource
import com.artemchep.keyguard.common.service.http.StorageHttpClient
import com.artemchep.keyguard.common.service.webdav.KtorWebDavClientFactory
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.common.service.secretscan.PlaintextSecretScanner
import com.artemchep.keyguard.common.service.secretscan.impl.PlaintextSecretScannerImpl
import com.artemchep.keyguard.common.service.sshagent.bookmarks.SshBookmarksConfigSyncer
import com.artemchep.keyguard.common.service.sshagent.bookmarks.SshBookmarksConfigStore
import com.artemchep.keyguard.common.service.sshagent.bookmarks.impl.SshBookmarksConfigStoreImpl
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.connectivity.ConnectivityService
import com.artemchep.keyguard.common.service.database.exposed.ExposedDatabaseManager
import com.artemchep.keyguard.common.service.database.exposed.ExposedDatabaseManagerImpl
import com.artemchep.keyguard.common.service.directorywatcher.FileWatcherService
import com.artemchep.keyguard.common.service.dirs.DirsService
import com.artemchep.keyguard.common.service.download.CacheDirProvider
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.download.DownloadManagerImpl
import com.artemchep.keyguard.common.service.download.DownloadRepository
import com.artemchep.keyguard.common.service.download.DownloadRepositoryInMemory
import com.artemchep.keyguard.common.service.download.scheduler.DownloadBackgroundScheduler
import com.artemchep.keyguard.common.service.download.scheduler.DownloadBackgroundSchedulerNoOp
import com.artemchep.keyguard.common.service.download.store.DownloadFileStore
import com.artemchep.keyguard.common.service.download.store.DownloadFileStoreDesktop
import com.artemchep.keyguard.common.service.extract.PlatformLinkInfoExtractorRegistry
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.flavor.AppDistribution
import com.artemchep.keyguard.common.service.flavor.FlavorConfig
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentStatusService
import com.artemchep.keyguard.common.service.gpgagent.impl.GpgAgentStatusServiceImpl
import com.artemchep.keyguard.common.service.keyvalue.KeyValueStore
import com.artemchep.keyguard.common.service.keyvalue.KeyValueStoreFactory
import com.artemchep.keyguard.common.service.keyvalue.impl.FileJsonKeyValueStoreStore
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.PlatformLogSinkRegistry
import com.artemchep.keyguard.common.service.logging.kotlin.LogRepositoryKotlin
import com.artemchep.keyguard.common.service.passkey.WindowsPasskeyModule
import com.artemchep.keyguard.common.service.passkey.WindowsPasskeyService
import com.artemchep.keyguard.common.service.permission.PermissionService
import com.artemchep.keyguard.common.service.power.PowerService
import com.artemchep.keyguard.common.service.review.ReviewService
import com.artemchep.keyguard.common.service.sshagent.SshAgentStatusService
import com.artemchep.keyguard.common.service.sshagent.impl.SshAgentStatusServiceImpl
import com.artemchep.keyguard.common.service.startup.LaunchAtLoginClearDataHook
import com.artemchep.keyguard.common.service.startup.LaunchAtLoginService
import com.artemchep.keyguard.common.service.subscription.SubscriptionService
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.service.text.impl.TextServiceImpl
import com.artemchep.keyguard.common.usecase.BiometricStatusUseCase
import com.artemchep.keyguard.common.usecase.CleanUpAttachment
import com.artemchep.keyguard.common.usecase.ClearData
import com.artemchep.keyguard.common.usecase.ClearDataHook
import com.artemchep.keyguard.common.usecase.ClearDataHookRegistry
import com.artemchep.keyguard.feature.barcodetype.GetBarcodeImage
import com.artemchep.keyguard.common.usecase.GetLocale
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.common.usecase.PutLocale
import com.artemchep.keyguard.common.usecase.WatchtowerSyncer
import com.artemchep.keyguard.util.yubikey.NativeYubiKeyClient
import com.artemchep.keyguard.common.usecase.DesktopAutoUnlock
import com.artemchep.keyguard.common.usecase.YubiKeyUnlockAvailability
import com.artemchep.keyguard.common.usecase.impl.GetLocaleImpl
import com.artemchep.keyguard.common.usecase.impl.GetPurchasedImpl
import com.artemchep.keyguard.common.usecase.impl.PutLocaleImpl
import com.artemchep.keyguard.common.worker.WorkerRegistry
import com.artemchep.keyguard.common.worker.Wrker
import com.artemchep.keyguard.copy.ClipboardServiceJvm
import com.artemchep.keyguard.feature.browser.BrowserConnectorModule
import com.artemchep.keyguard.copy.ConnectivityServiceJvm
import com.artemchep.keyguard.copy.DataDirectory
import com.artemchep.keyguard.copy.DesktopKeyValueStoreFactory
import com.artemchep.keyguard.copy.FileWatcherServiceJvm
import com.artemchep.keyguard.copy.GetBarcodeImageJvm
import com.artemchep.keyguard.copy.PermissionServiceJvm
import com.artemchep.keyguard.copy.PowerServiceJvm
import com.artemchep.keyguard.copy.ReviewServiceJvm
import com.artemchep.keyguard.copy.atomicDataDirectory
import com.artemchep.keyguard.core.store.DatabaseSqlManagerInFileJvm
import com.artemchep.keyguard.dataexposed.DatabaseExposed
import com.artemchep.keyguard.di.ApplicationBrowserExtensionModule
import com.artemchep.keyguard.di.GlobalModuleJvm
import com.artemchep.keyguard.feature.biometric.BiometricKeyRepositoryDesktop
import com.artemchep.keyguard.feature.biometric.BiometricPromptHost
import com.artemchep.keyguard.feature.biometric.BiometricPromptHostKeychain
import com.artemchep.keyguard.feature.biometric.BiometricPromptHostLinux
import com.artemchep.keyguard.feature.biometric.BiometricPromptHostWindowsHello
import com.artemchep.keyguard.feature.navigation.NavigationModule
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.LocalPath
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirProvider
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirProviderDesktop
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.resolve
import com.artemchep.keyguard.util.networkcost.DesktopNetworkCostMonitor
import com.artemchep.keyguard.util.networkcost.NetworkCostMonitor
import com.artemchep.keyguard.util.traverse
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.plugin.module.dsl.single

class BiometricStatusUseCaseImpl(
    private val promptHost: BiometricPromptHost,
) : BiometricStatusUseCase {

    override fun invoke(): Flow<BiometricStatus> = flow {
        // Only the platforms that have a biometric backend
        // get to probe the native library.
        val hasBiometrics = !isPortable && when (CurrentPlatform) {
            is Platform.Desktop.MacOS,
            is Platform.Desktop.Windows,
            is Platform.Desktop.Linux,
                -> biometricsIsSupported()

            else -> false
        }
        val event = if (hasBiometrics) {
            BiometricStatus.Available(
                createCipher = promptHost::createCipher,
            )
        } else {
            BiometricStatus.Unavailable
        }
        emit(event)
    }
}

class CleanUpAttachmentImpl : CleanUpAttachment {
    override fun invoke(): IO<Int> = kotlin.run {
        val msg = "Attachment cleanup is not supported on desktop."
        ioRaise(RuntimeException(msg))
    }
}

class AutofillServiceAndroid : AutofillService {
    override fun status(): Flow<AutofillServiceStatus> = emptyFlow()
}

class SubscriptionServiceAndroid : SubscriptionService {
    override fun purchased(): Flow<RichResult<Boolean>> = flowOf(RichResult.Success(true))

    override fun subscriptions(): Flow<List<Subscription>?> = flowOf(null)

    override fun products(): Flow<List<Product>?> = flowOf(null)
}

class ClearDataAndroid(
    private val logRepository: LogRepository,
    private val dataDirectory: DataDirectory,
    private val hooks: ClearDataHookRegistry,
) : ClearData {
    companion object {
        private const val TAG = "ClearData"
    }

    override fun invoke(): IO<Unit> = ioEffect {
        hooks.values.forEach { it.beforeClearData() }
        val ios = listOf(
            dataDirectory.data().flatMap(::delete.partially1("data")),
            dataDirectory.cache().flatMap(::delete.partially1("cache")),
            dataDirectory.config().flatMap(::delete.partially1("config")),
        )
        ios
            .parallel()
            .bind()
    }

    private fun delete(
        tag: String,
        path: String,
    ): IO<Unit> = ioEffect(Dispatchers.IO) {
        val filesToDelete = File(path)
            .traverse()
            .map { file ->
                val deleted = file.delete()
                if (!deleted) {
                    file.deleteOnExit()
                }
                file to deleted
            }
            .toList()

        val allCount = filesToDelete.size
        val deletedCount = filesToDelete.count { it.second }
        if (allCount == deletedCount) {
            // Also delete directories.
            File(path).deleteRecursively()
        }

        logRepository.post(
            tag = TAG,
            message = "Deleted '$tag' directory: $deletedCount deleted files, " +
                "${allCount - deletedCount} to delete on exit.",
            level = com.artemchep.keyguard.common.service.logging.LogLevel.INFO,
        )
    }
}

class CacheDirProviderJvm(
    private val dataDirectory: DataDirectory,
) : CacheDirProvider {

    override suspend fun get(): LocalPath {
        val path = dataDirectory.cache().bind()
        return LocalPath(path)
    }

    override fun getBlocking(): LocalPath {
        val path = dataDirectory.cacheBlocking()
        return LocalPath(path)
    }
}

class PlatformApplicationModule {
    val module = module {
        includes(GlobalModuleJvm().module)
        includes(WindowsPasskeyModule().module)
        includes(BrowserConnectorModule().module)
        includes(ApplicationBrowserExtensionModule().module)
        single { PlatformLinkInfoExtractorRegistry(emptyList()) }
        single { PlatformLogSinkRegistry(listOf(get<LogRepositoryKotlin>())) }
        single {
            WorkerRegistry(
                buildList {
                    add(get<BackupSchedulerWorker>())
                    add(get<WatchtowerSyncer>())
                    // Even a disabled agent clears generated files under the user's home.
                    if (!isPortable) add(get<SshBookmarksConfigSyncer>())
                },
            )
        }
        single<SshBookmarksConfigSyncer>()
        single {
            ClearDataHookRegistry(
                buildList<ClearDataHook> {
                    if (!isPortable) {
                        // A refused removal aborts the erase before anything is torn down.
                        add(LaunchAtLoginClearDataHook(get<LaunchAtLoginService>()))
                        if (CurrentPlatform is Platform.Desktop.Windows) add(get<WindowsPasskeyService>())
                        add(get<SshBookmarksConfigStoreImpl>())
                    }
                },
            )
        }
        single<SshBookmarksConfigStoreImpl> {
            SshBookmarksConfigStoreImpl.ofPlatform(CurrentPlatform)
        } bind SshBookmarksConfigStore::class
        single<PlaintextSecretScanner> {
            PlaintextSecretScannerImpl(
                sshKeyImportService = get(),
                environmentMounts = get(),
                cryptoGenerator = get(),
                platform = CurrentPlatform,
                homeDir = Path.of(System.getProperty("user.home")),
            )
        }
        single {
            val dataDirectory: DataDirectory = get()
            PlatformTemporaryArtifactRootRegistry(
                listOf(
                    TemporaryArtifactRoot(
                        label = "desktop-data",
                        provideDirectory = {
                            LocalPath(dataDirectory.dataBlocking())
                        },
                    ),
                    TemporaryArtifactRoot(
                        label = "desktop-downloads",
                        provideDirectory = {
                            LocalPath(dataDirectory.downloadsBlocking())
                        },
                    ),
                ),
            )
        }

        factory<LeContext> {
            LeContext()
        }
        single<AndroidIpcRegistrationService> {
            AndroidIpcRegistrationServiceNone
        }
        single<GoogleTokenSource> {
            desktopGoogleTokenSource()
        }
        single<BackupObjectStoreFactory>(qualifier = named(BackupLocalObjectStoreFactoryTag)) {
            LocalFolderBackupObjectStoreFactory()
        }
        single<BackupObjectStoreFactory> {
            SelectableBackupObjectStoreFactory(
                localFactory = get(qualifier = named(BackupLocalObjectStoreFactoryTag)),
                webDavFactory = WebDavBackupObjectStoreFactory(
                    // Repository identity checks must bypass HTTP caches and redirects.
                    webDavClientFactory = if (isPortable) {
                        KtorWebDavClientFactory(get<StorageHttpClient>().client, get())
                    } else {
                        get<WebDavClientFactory>()
                    },
                ),
                s3Factory = get<S3BackupObjectStoreFactory>(),
                googleDriveFactory = get<GoogleDriveBackupObjectStoreFactory>(),
            )
        }
        single {
            FlavorConfig(
                isFreeAsBeer = false,
            )
        }
        single {
            // The Microsoft Store package sets the property,
            // see the MSIX tasks of the desktop app.
            AppDistribution(
                isStore = System.getProperty("keyguard.distribution") == "msix-store",
            )
        }
        single<BiometricStatusUseCase> {
            BiometricStatusUseCaseImpl(
                promptHost = get(),
            )
        }
        single<BiometricKeyRepository> {
            BiometricKeyRepositoryDesktop(
                keychainRepository = get(),
            )
        }
        single<BiometricPromptHost> {
            when (CurrentPlatform) {
                is Platform.Desktop.Windows -> BiometricPromptHostWindowsHello(
                    cryptoGenerator = get(),
                )
                is Platform.Desktop.Linux -> BiometricPromptHostLinux()
                else -> BiometricPromptHostKeychain(
                    base64Service = get(),
                    cryptoGenerator = get(),
                    keychainRepository = get(),
                )
            }
        }
        single<Fido2UnlockAvailability> {
            Fido2UnlockAvailability { NativeFido2Client().isSupported }
        }
        single<YubiKeyUnlockAvailability> {
            YubiKeyUnlockAvailability { NativeYubiKeyClient().isSupported }
        }
        single<DesktopAutoUnlock> {
            DesktopAutoUnlock(get(), NativeYubiKeyClient(), NativeFido2Client()::hasSingleUsbKey)
        }
        single<GetBarcodeImage> {
            GetBarcodeImageJvm()
        }
        single<PermissionService> {
            PermissionServiceJvm()
        }
        single<CacheDirProvider> {
            CacheDirProviderJvm(
                dataDirectory = get(),
            )
        }
        single<PendingUploadDirProvider> {
            PendingUploadDirProviderDesktop(
                dataDirectory = get(),
            )
        }
        single<OfflineAttachmentDirProvider> {
            OfflineAttachmentDirProviderDesktop(
                dataDirectory = get(),
            )
        }

        single<GetLocale> {
            GetLocaleImpl(
                settingsReadRepository = get(),
            )
        }
        single<PutLocale> {
            PutLocaleImpl(
                settingsReadWriteRepository = get(),
            )
        }
        single<GetPurchased> {
            GetPurchasedImpl(
                config = get(),
                // Desktop has no store; licenses are bought on the website.
                storePurchased = emptyFlow(),
                getLicensePremium = get(),
                getDebugPremium = get(),
                getCachePremium = get(),
                putCachePremium = get(),
                windowCoroutineScope = get(),
                // Desktop builds unlock premium features without a license.
                withoutPurchase = Premium.INCLUDED,
            )
        }

        single<CleanUpAttachment> {
            CleanUpAttachmentImpl()
        }

        single<DataDirectory> {
            DataDirectory()
        }
        single<DirsService> { get<DataDirectory>() }
        single<ClipboardService> {
            ClipboardServiceJvm(
                getClipboardAutoClear = get(),
                windowCoroutineScope = get(),
            )
        }
        single<ConnectivityService> {
            ConnectivityServiceJvm()
        }
        single<NetworkCostMonitor> {
            DesktopNetworkCostMonitor()
        }
        single<FileWatcherService> {
            FileWatcherServiceJvm()
        }
        single<PowerService> {
            PowerServiceJvm()
        }
        single<TextService> {
            TextServiceImpl(
                fileService = get(),
            )
        }
        single<FileService> {
            FileServiceImpl()
        }
        single<SshAgentStatusService> {
            SshAgentStatusServiceImpl()
        }
        single<GpgAgentStatusService> {
            GpgAgentStatusServiceImpl()
        }
        single<ReviewService> {
            ReviewServiceJvm()
        }
        single<BackupSchedulerWorker> {
            BackupSchedulerWorker(
                sessionReadRepository = get(),
                backupRunService = get(),
                getBackupConfigRepository = get(),
            )
        }
        single<DownloadFileStore> {
            DownloadFileStoreDesktop(
                dataDirectory = get(),
            )
        }
        single<DownloadBackgroundScheduler> {
            DownloadBackgroundSchedulerNoOp
        }
        single<DownloadManager> {
            DownloadManagerImpl(
                windowCoroutineScope = get(),
                downloadRepository = get(),
                sourceLoader = get(),
                downloadFileStore = get(),
                downloadBackgroundScheduler = get(),
                base64Service = get(),
                cryptoGenerator = get(),
            )
        }
        single<DownloadRepository> {
            DownloadRepositoryInMemory()
        }
        single<AutofillService> {
            AutofillServiceAndroid()
        }
        single<SubscriptionService> {
            SubscriptionServiceAndroid()
        }
        single<ClearData> {
            ClearDataAndroid(
                logRepository = get(),
                dataDirectory = get(),
                hooks = get(),
            )
        }
        single<KeyValueStoreFactory> { DesktopKeyValueStoreFactory(get(), get()) }
        single<ExposedDatabaseManager> {
            val dataDirectory: DataDirectory = get()
            val sqlManager = DatabaseSqlManagerInFileJvm<DatabaseExposed>(
                fileIo = dataDirectory
                    .data()
                    .effectMap {
                        File(it, "database_exposed.sqlite")
                    },
            )

            ExposedDatabaseManagerImpl(
                logRepository = get(),
                cryptoGenerator = get(),
                settingsRepository = get(),
                generateMasterKeyUseCase = get(),
                generateMasterHashUseCase = get(),
                generateMasterSaltUseCase = get(),
                json = get(),
                sqlManager = sqlManager,
            )
        }
        single<LogRepositoryKotlin> {
            LogRepositoryKotlin()
        }
    }
}
