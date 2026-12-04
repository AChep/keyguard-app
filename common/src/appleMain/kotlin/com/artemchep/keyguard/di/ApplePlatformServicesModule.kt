package com.artemchep.keyguard.di

import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentDirProvider
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentDirProviderApple
import com.artemchep.keyguard.common.service.browser.BrowserExtensionHost
import com.artemchep.keyguard.common.service.browser.BrowserExtensionService
import com.artemchep.keyguard.common.service.browser.BrowserExtensionStreams
import com.artemchep.keyguard.common.service.browser.UnsupportedBrowserExtension
import com.artemchep.keyguard.common.service.notification.NotificationRepository
import com.artemchep.keyguard.common.service.notification.impl.NotificationRepositoryApple
import com.artemchep.keyguard.common.service.permission.PermissionService
import com.artemchep.keyguard.copy.PermissionServiceApple
import com.artemchep.keyguard.provider.bitwarden.upload.EncryptedFilePendingUploadService
import com.artemchep.keyguard.provider.bitwarden.upload.EncryptedFilePendingUploadServiceApple
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirProvider
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirProviderApple
import com.artemchep.keyguard.util.networkcost.AppleNetworkCostMonitor
import com.artemchep.keyguard.util.networkcost.NetworkCostMonitor
import org.koin.dsl.binds
import org.koin.dsl.module

/** Platform services with one Apple implementation, shared by the iOS and macOS roots. */
class ApplePlatformServicesModule {
    val module = module {
        includes(AppleTemporaryStorageModule().module)
        single<PendingUploadDirProvider> {
            PendingUploadDirProviderApple(directories = get())
        }
        single<OfflineAttachmentDirProvider> {
            OfflineAttachmentDirProviderApple(directories = get())
        }
        single<EncryptedFilePendingUploadService> {
            EncryptedFilePendingUploadServiceApple(
                dirProvider = get(),
                fileService = get(),
                fileEncryptionCodec = get(),
                stagingSpoolFactory = get(),
            )
        }
        single<NotificationRepository> {
            NotificationRepositoryApple()
        }
        single<NetworkCostMonitor> {
            AppleNetworkCostMonitor()
        }
        single<PermissionService> {
            PermissionServiceApple(
                windowCoroutineScope = get(),
            )
        }
        // Only the desktop app serves browser extensions.
        single { UnsupportedBrowserExtension } binds arrayOf(
            BrowserExtensionService::class,
            BrowserExtensionHost::class,
            BrowserExtensionStreams::class,
        )
    }
}
