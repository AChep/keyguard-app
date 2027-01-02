package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.ui.graphics.Color
import arrow.core.Either
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioRaise
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.app.parser.AndroidAppFDroidParser
import com.artemchep.keyguard.common.service.app.parser.AndroidAppGooglePlayParser
import com.artemchep.keyguard.common.service.app.parser.IosAppAppStoreParser
import com.artemchep.keyguard.common.service.backup.FixedDateFormatter
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyInfo
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParserUnsupported
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeServiceInfo
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataServiceInfo
import com.artemchep.keyguard.common.service.placeholder.Placeholder
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.GetJustDeleteMeByUrl
import com.artemchep.keyguard.common.usecase.GetJustGetMyDataByUrl
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.auth.AccountViewRouteFactoryDefault
import com.artemchep.keyguard.feature.detail.DetailAvatars
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRouteFactoryDefault
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.test.testCopyText
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import java.lang.reflect.Proxy
import kotlin.time.Instant

/**
 * The services of the content rows of an item, for tests: the services that
 * read an item work, the ones that reach out of it fail.
 */
internal fun testCipherContentServices(
    placeholderFactories: List<Placeholder.Factory> = emptyList(),
    getGravatarUrl: GetGravatarUrl = unusedService(),
    gravatarEnabled: Flow<Boolean> = flowOf(true),
    dateFormatter: DateFormatter = FixedDateFormatter,
    gpgPublicKeyParser: GpgPublicKeyParser = GpgPublicKeyParserUnsupported,
    getTotpCode: GetTotpCode = object : GetTotpCode {
        override fun invoke(token: TotpToken): Flow<Either<Throwable, TotpCode>> =
            flowOf(Either.Left(UnsupportedOperationException()))
    },
    getPasswordStrength: GetPasswordStrength = object : GetPasswordStrength {
        override fun invoke(password: String): IO<PasswordStrength> =
            ioRaise(UnsupportedOperationException())
    },
) = CipherContentServices(
    cryptoGenerator = NativeCryptoGenerator(),
    dateFormatter = dateFormatter,
    getTotpCode = getTotpCode,
    getPasswordStrength = getPasswordStrength,
    avatars = DetailAvatars(gravatarEnabled, getGravatarUrl),
    keyPairGenerator = unusedService(),
    sshCertificateParser = unusedService(),
    gpgPublicKeyParser = gpgPublicKeyParser,
    cipherUnsecureUrlCheck = object : CipherUnsecureUrlCheck {
        override fun invoke(url: String): Boolean = false
    },
    cipherUnsecureUrlAutoFix = unusedService(),
    cipherFieldSwitchToggle = unusedService(),
    getJustDeleteMeByUrl = object : GetJustDeleteMeByUrl {
        override fun invoke(url: String): IO<JustDeleteMeServiceInfo?> = io(null)
    },
    getJustGetMyDataByUrl = object : GetJustGetMyDataByUrl {
        override fun invoke(url: String): IO<JustGetMyDataServiceInfo?> = io(null)
    },
    iosAppAppStoreParser = IosAppAppStoreParser(unusedHttpClient, Json),
    androidAppGooglePlayParser = AndroidAppGooglePlayParser(unusedHttpClient, Json),
    androidAppFDroidParser = AndroidAppFDroidParser(unusedHttpClient),
    executeCommand = unusedService(),
    accountViewRouteFactory = AccountViewRouteFactoryDefault,
    vaultViewRouteFactory = VaultViewRouteFactoryDefault,
    vaultRouteFactory = VaultRouteFactoryDefault,
    placeholderFactories = placeholderFactories,
)

/**
 * The content rows that [items] makes of [cipher] on a vault screen, for
 * tests.
 */
internal suspend fun TestScope.testCipherContentItems(
    cipher: DSecret,
    secrecy: CipherContentSecrecy,
    clipboard: RecordingClipboardService = RecordingClipboardService(),
    dateFormatter: DateFormatter = FixedDateFormatter,
    gpgKeyInfo: GpgPublicKeyInfo? = null,
    vault: CipherContentVaultContext? = null,
    items: RememberStateFlowScope.(CipherContentContext, DSecret) -> Flow<VaultViewItem>,
): List<VaultViewItem> {
    val scope = newVaultListTestScope(
        screenName = cipher.id,
        screenScope = backgroundScope,
        appScope = backgroundScope,
        screenStateStore = InMemoryScreenStateStore(),
        navigationController = RecordingNavigationController(backgroundScope),
        showMessage = RecordingShowMessage(),
        clipboardService = clipboard,
    )
    val context = CipherContentContext(
        services = testCipherContentServices(dateFormatter = dateFormatter),
        copy = testCopyText(clipboard),
        dragScope = backgroundScope,
        live = CipherLiveRows(backgroundScope),
        now = Instant.parse("2024-01-01T00:00:00Z"),
        account = createAccount("account-id", AccountType.BITWARDEN),
        related = CipherRelatedItems(),
        gpgKeyInfo = gpgKeyInfo,
        display = CipherContentDisplay(
            markdownParser = MarkdownParser(),
            markdown = false,
            contentColor = Color.Unspecified,
            disabledContentColor = Color.Unspecified,
            appIcons = false,
            websiteIcons = false,
            keyShortcuts = true,
            idPrefix = "",
        ),
        secrecy = secrecy,
        vault = vault,
    )
    return scope.items(context, cipher).toList()
}

/** What an item of the vault has, for tests that show its GPG key. */
internal fun testCipherContentVaultContext(
    gpgSshKeyActions: Map<String, FlatItemAction>,
) = CipherContentVaultContext(
    mode = AppMode.Main,
    checkPasswordLeak = unusedService(),
    checkPinPasswords = false,
    loginAlerts = emptyList(),
    passkeyTargetCheck = unusedService(),
    passkeysCredentialViewRouteFactory = unusedService(),
    authorize = { block -> block() },
    canEdit = true,
    keyPublicExport = unusedService(),
    keyPrivateExport = unusedService(),
    keyCertificateExport = unusedService(),
    gpgPublicKeyExport = unusedService(),
    gpgPrivateKeyExport = unusedService(),
    gpgKeyserverState = null,
    gpgSshKeyActions = gpgSshKeyActions,
    mountsSection = EnvironmentMountsSection(
        mounts = emptyList(),
        statuses = emptyMap(),
        onDisable = {},
    ),
)

/** The app stores are asked only about the apps of an item, which the tests have none of. */
private val unusedHttpClient = HttpClient(MockEngine { error("The test makes no requests") })

/** A service that the code under test never calls. */
internal inline fun <reified T : Any> unusedService(): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { proxy, method, args ->
    when (method.name) {
        "toString" -> "unused ${T::class.simpleName}"
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args?.firstOrNull()
        else -> error("${T::class.simpleName}.${method.name} is not used by this test")
    }
} as T
