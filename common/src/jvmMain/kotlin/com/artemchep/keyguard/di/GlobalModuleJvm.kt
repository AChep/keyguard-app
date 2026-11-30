package com.artemchep.keyguard.di

import com.artemchep.keyguard.common.service.crypto.FileEncryptionCodec
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationService
import com.artemchep.keyguard.common.service.crypto.GpgKeyGenerator
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportService
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpService
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifier
import com.artemchep.keyguard.common.service.database.DatabaseDispatcher
import com.artemchep.keyguard.common.service.execute.ExecuteCommand
import com.artemchep.keyguard.common.service.execute.impl.ExecuteCommandJvm
import com.artemchep.keyguard.common.service.gpgagent.impl.GpgAgentApprovalWindowMemory
import com.artemchep.keyguard.common.service.http.KeyguardHttpUserAgent
import com.artemchep.keyguard.common.service.http.configureKeyguardHttpClient
import com.artemchep.keyguard.common.service.http.proxy.KeyguardNetworkProxyJvm
import com.artemchep.keyguard.common.service.http.proxy.NetworkProxyState
import com.artemchep.keyguard.common.service.keyvalue.KeyValueStoreFactory
import com.artemchep.keyguard.common.service.licensekey.EcdsaP256LicenseSignatureVerifier
import com.artemchep.keyguard.common.service.licensekey.LicenseSignatureVerifier
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.session.NetworkProxySessionAccess
import com.artemchep.keyguard.common.service.sshagent.SshAgentApprovalWindowMemory
import com.artemchep.keyguard.common.service.text.Base32Service
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.vault.impl.SessionRepositoryImpl
import com.artemchep.keyguard.common.usecase.CheckWebDavConnection
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAppBuildDate
import com.artemchep.keyguard.common.usecase.GetAppBuildRef
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalCachePolicy
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalWindow
import com.artemchep.keyguard.common.usecase.GetSshAgentApprovalCachePolicy
import com.artemchep.keyguard.common.usecase.GetSshAgentApprovalWindow
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.ListWebDavDirectory
import com.artemchep.keyguard.common.usecase.NumberFormatter
import com.artemchep.keyguard.common.usecase.UpgradeBackupEncryption
import com.artemchep.keyguard.common.usecase.RunBackupNow
import com.artemchep.keyguard.common.usecase.TestBackupLocation
import com.artemchep.keyguard.common.usecase.impl.CheckWebDavConnectionImpl
import com.artemchep.keyguard.common.usecase.impl.ListWebDavDirectoryImpl
import com.artemchep.keyguard.common.usecase.impl.UpgradeBackupEncryptionImpl
import com.artemchep.keyguard.common.usecase.impl.RunBackupNowImpl
import com.artemchep.keyguard.common.usecase.impl.TestBackupLocationImpl
import com.artemchep.keyguard.copy.Base32ServiceJvm
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.copy.DateFormatterJvm
import com.artemchep.keyguard.common.usecase.impl.GetAppBuildDateImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppBuildRefImpl
import com.artemchep.keyguard.copy.NumberFormatterJvm
import com.artemchep.keyguard.crypto.FileEncryptionCodecJvm
import com.artemchep.keyguard.crypto.NativeGpgKeyExpirationService
import com.artemchep.keyguard.crypto.NativeGpgKeyGenerator
import com.artemchep.keyguard.crypto.NativeGpgKeyImportService
import com.artemchep.keyguard.crypto.NativeGpgOpenPgpService
import com.artemchep.keyguard.crypto.NativeGpgOpenPgpVerifier
import com.artemchep.keyguard.crypto.PrivateTemporaryDirProvider
import com.artemchep.keyguard.crypto.ssl.installPlatformTrustManager
import com.artemchep.keyguard.platform.util.isRelease
import com.artemchep.keyguard.provider.bitwarden.upload.EncryptedFilePendingUploadService
import com.artemchep.keyguard.provider.bitwarden.upload.EncryptedFilePendingUploadServiceJvm
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientFactory
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientFactoryJvm
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose

class GlobalModuleJvm {
    val module = module {

        factory<CoroutineDispatcher>(qualifier = named<DatabaseDispatcher>()) {
            Dispatchers.IO
        }
        single<CoroutineScope>(qualifier = named<ApplicationCoroutineScope>()) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default)
        } onClose { scope ->
            scope?.cancel()
        }
        single<SshAgentApprovalWindowMemory> {
            SshAgentApprovalWindowMemory(
                getSshAgentApprovalWindow = get<GetSshAgentApprovalWindow>(),
                getVaultSession = get<GetVaultSession>(),
                scope = get<CoroutineScope>(qualifier = named<ApplicationCoroutineScope>()),
                getSshAgentApprovalCachePolicy = get<GetSshAgentApprovalCachePolicy>(),
            )
        }
        single<GpgAgentApprovalWindowMemory> {
            GpgAgentApprovalWindowMemory(
                getGpgAgentApprovalWindow = get<GetGpgAgentApprovalWindow>(),
                getVaultSession = get<GetVaultSession>(),
                scope = get<CoroutineScope>(qualifier = named<ApplicationCoroutineScope>()),
                getGpgAgentApprovalCachePolicy = get<GetGpgAgentApprovalCachePolicy>(),
            )
        }
        single<LicenseSignatureVerifier> {
            EcdsaP256LicenseSignatureVerifier()
        }
        single<Base64Service> {
            Base64ServiceJvm()
        }
        single<Base32Service> {
            Base32ServiceJvm()
        }
        single<GetAppBuildDate> {
            GetAppBuildDateImpl(
                formatter = get(),
            )
        }
        single<GetAppBuildRef> {
            GetAppBuildRefImpl()
        }
        single<PrivateTemporaryDirProvider> {
            PrivateTemporaryDirProvider.Default
        }
        // Repositories
        single<FileEncryptionCodec> {
            FileEncryptionCodecJvm(cryptoGenerator = get(), stagingSpoolFactory = get())
        }
        single<EncryptedFilePendingUploadService> {
            EncryptedFilePendingUploadServiceJvm(
                dirProvider = get(),
                fileService = get(),
                fileEncryptionCodec = get(),
                stagingSpoolFactory = get(),
            )
        }
        single<ExecuteCommand> {
            ExecuteCommandJvm()
        }
        single<RunBackupNow> {
            RunBackupNowImpl(
                backupRunService = get(),
            )
        }

        single<UpgradeBackupEncryption> {
            UpgradeBackupEncryptionImpl(
                backupRunService = get(),
            )
        }
        single<CheckWebDavConnection> {
            CheckWebDavConnectionImpl(
                clientFactory = get(),
            )
        }
        single<ListWebDavDirectory> {
            ListWebDavDirectoryImpl(
                clientFactory = get(),
            )
        }
        single<TestBackupLocation> {
            TestBackupLocationImpl(
                backupObjectStoreFactory = get(),
            )
        }
        single<DateFormatter> {
            DateFormatterJvm(
                context = get(),
            )
        }
        single<NumberFormatter> {
            NumberFormatterJvm()
        }
        single<GpgKeyGenerator> {
            NativeGpgKeyGenerator
        }
        single<GpgKeyExpirationService> {
            NativeGpgKeyExpirationService
        }
        single<GpgKeyImportService> {
            NativeGpgKeyImportService
        }
        single<GpgOpenPgpService> {
            NativeGpgOpenPgpService(
                stagingSpoolFactory = get(),
                stagingDirectoryProvider = get(),
            )
        }
        single<GpgOpenPgpVerifier> {
            NativeGpgOpenPgpVerifier
        }
        // Only some platforms have a certificate store that apps can use.
        single<NetworkProxyState> {
            NetworkProxyState(
                sessions = get<SessionRepositoryImpl>().get(),
                sessionAccess = get<NetworkProxySessionAccess>(),
                scope = get<CoroutineScope>(qualifier = named<ApplicationCoroutineScope>()),
            )
        }
        single<KeyguardNetworkProxyJvm> {
            KeyguardNetworkProxyJvm(
                state = get<NetworkProxyState>(),
                scope = get<CoroutineScope>(qualifier = named<ApplicationCoroutineScope>()),
            )
        }
        single<BitwardenHttpClientFactory> { BitwardenHttpClientFactoryJvm(get(), get(), getOrNull()) }
        single<HttpClient> {
            val json: Json = get()
            val okHttpClient: OkHttpClient = get()
            HttpClient(OkHttp) {
                engine {
                    preconfigured = okHttpClient
                }
                configureKeyguardHttpClient(
                    json = json,
                    userAgent = KeyguardHttpUserAgent.Bitwarden,
                )
            }
        }
        single<HttpClient>(qualifier = named("curl")) {
            val json: Json = get()
            val okHttpClient: OkHttpClient = get()
            HttpClient(OkHttp) {
                engine {
                    preconfigured = okHttpClient
                }
                configureKeyguardHttpClient(
                    json = json,
                    userAgent = KeyguardHttpUserAgent.Curl,
                )
            }
        }
        single<OkHttpClient> {
            val networkProxy: KeyguardNetworkProxyJvm = get()
            val timeouts = with(Duration) { 30.seconds }
            OkHttpClient
                .Builder()
                .installPlatformTrustManager()
                .connectTimeout(timeouts)
                .readTimeout(timeouts)
                .writeTimeout(timeouts)
                .apply(networkProxy::install)
                .apply {
                    if (!isRelease) {
                        val logRepository: LogRepository = get()
                        val logger = HttpLoggingInterceptor.Logger { message ->
    //                        logRepository.post(
    //                            qualifier = named("OkHttp"),
    //                            message = message,
    //                        )
                        }
                        val logging = HttpLoggingInterceptor(logger).apply {
                            level = HttpLoggingInterceptor.Level.BODY
                        }
                        // addInterceptor(logging)
                    }
                }
                .build()
        }
    }
}
