package com.artemchep.keyguard.feature.detail

import arrow.core.Either
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AttachmentPreviewPolicy
import com.artemchep.keyguard.common.model.AttachmentsOfflineAll
import com.artemchep.keyguard.common.model.CheckPasswordLeakRequest
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DGlobalUrlOverride
import com.artemchep.keyguard.common.model.DGpgKeyserverState
import com.artemchep.keyguard.common.model.DOrganization
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlert
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParserUnsupported
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.environment.EnvironmentMountsState
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractorRegistry
import com.artemchep.keyguard.common.service.extract.impl.LinkInfoPlatformExtractor
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.placeholder.impl.CipherPlaceholder
import com.artemchep.keyguard.common.service.placeholder.impl.CustomPlaceholder
import com.artemchep.keyguard.common.usecase.CheckPasswordLeak
import com.artemchep.keyguard.common.usecase.CipherToolboxImpl
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetEnvSendUrl
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.SendToolboxImpl
import com.artemchep.keyguard.common.usecase.SendUrlRequest
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.attachments.model.AttachmentDragPreparer
import com.artemchep.keyguard.feature.attachments.model.AttachmentOffline
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.favicon.GravatarUrl
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultDetailAttachments
import com.artemchep.keyguard.feature.home.vault.screen.VaultDetailKeys
import com.artemchep.keyguard.feature.home.vault.screen.VaultDetailSource
import com.artemchep.keyguard.feature.home.vault.screen.VaultDetailWatchtower
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState
import com.artemchep.keyguard.feature.home.vault.screen.content.testCipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.unusedService
import com.artemchep.keyguard.feature.home.vault.screen.vaultViewScreenStateProducer
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.keyboard.KeyEventInterceptorHost
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.send.view.sendViewScreenStateProducer
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import java.lang.reflect.Proxy
import kotlin.test.assertIs
import kotlin.time.Instant

/** Fixture for running either detail against a controllable vault and an independent window. */
internal class DetailTestScope(
    scope: TestScope,
    target: DSecret = login(),
    parentWindow: CoroutineScope? = null,
    gpgPublicKeyParser: GpgPublicKeyParser = GpgPublicKeyParserUnsupported,
) {
    companion object {
        fun login(withCode: Boolean = false): DSecret {
            val token = "JBSWY3DPEHPK3PXP"
            return createSecret(
                id = "open",
                notes = "## Example",
                ignoredAlerts = mapOf(
                    DWatchtowerAlertType.PASSKEY_WEBSITE to TEST_INSTANT,
                    DWatchtowerAlertType.TWO_FA_WEBSITE to TEST_INSTANT,
                ),
                login = DSecret.Login(
                    username = "sample",
                    password = "fixture password",
                    totp = if (withCode) DSecret.Login.Totp(token, TotpToken.parse(token).getOrNull()!!) else null,
                ),
            )
        }
    }

    private val parent = scope.backgroundScope.coroutineContext
    val window = parentWindow ?: CoroutineScope(parent + SupervisorJob(parent.job))
    val screen = CoroutineScope(parent + SupervisorJob(parent.job))
    val clipboard = RecordingClipboardService()
    val navigation = RecordingNavigationController(screen)
    private val keyHandlers = mutableSetOf<(KeyPress) -> Boolean>()

    fun press(key: KeyPress) = keyHandlers.any { it(key) }

    private val host = newVaultListTestScope(
        "detail",
        screen,
        window,
        InMemoryScreenStateStore(),
        navigation,
        RecordingShowMessage(),
        clipboard,
        keyEventInterceptorHost = object : KeyEventInterceptorHost {
            override fun interceptKeyEvent(block: (KeyPress) -> Boolean): () -> Unit {
                keyHandlers += block
                return { keyHandlers.remove(block) }
            }
        },
    )
    val accounts = MutableStateFlow(listOf(createAccount("account-id", AccountType.BITWARDEN)))
    val ciphers = MutableStateFlow(listOf(target))
    val sends = MutableStateFlow(listOf(createSend(accountId = "account-id").copy(notes = "## Sample")))
    val collections = MutableStateFlow(emptyList<DCollection>())
    var membershipUpdates: Flow<List<DCollection>> = collections
    val mounts = MutableStateFlow(EnvironmentMountsState())
    val keyserver = MutableStateFlow<DGpgKeyserverState?>(null)
    val overrides = MutableStateFlow(emptyList<DGlobalUrlOverride>())
    val colors = MutableStateFlow(DetailColors())
    val markdown = MutableStateFlow(false)
    private val display = detailDisplay(
        colors = colors,
        appIcons = flowOf(false),
        websiteIcons = flowOf(false),
        markdown = markdown,
    )
    val conceal = MutableStateFlow(true)
    val write = MutableStateFlow(true)
    val checkPins = MutableStateFlow(true)
    var codeSubscriptions = 0
    val otp = MutableSharedFlow<Either<Throwable, TotpCode>>(replay = 1)
    val downloads = MutableStateFlow<DownloadProgress>(DownloadProgress.None)
    var attachmentDrag = AttachmentDragPreparer(unusedService())
    val offline = MutableStateFlow<OfflineAttachmentStatus>(OfflineAttachmentStatus.None)
    var downloadGate: CompletableDeferred<Unit>? = null
    var strengthGate: CompletableDeferred<Unit>? = null
    val gravatarEnabled = MutableStateFlow(true)
    var avatarGate: CompletableDeferred<Unit>? = null
    var avatarCalls = 0
    var overrideGate: CompletableDeferred<Unit>? = null
    var watchtowerGate: CompletableDeferred<Unit>? = null
    var urlGate: CompletableDeferred<Unit>? = null
    var trashCalls = 0
    var strengthCalls = 0
    var leakCalls = 0
    var urlCalls = 0
    var failUrl = false

    private val extractors = LinkInfoExtractorRegistry(listOf(LinkInfoPlatformExtractor())).values
    private val services = testCipherContentServices(
        placeholderFactories = listOf(CipherPlaceholder.Factory(unusedService()), CustomPlaceholder.Factory()),
        gpgPublicKeyParser = gpgPublicKeyParser,
        getTotpCode = answer(otp.onStart { codeSubscriptions++ }),
        gravatarEnabled = gravatarEnabled,
        getGravatarUrl = answer(
            ioEffect {
                avatarCalls++
                avatarGate?.await()
                GravatarUrl("https://example.org/avatar")
            },
        ),
        getPasswordStrength = object : GetPasswordStrength {
            override fun invoke(password: String) = ioEffect {
                strengthCalls++
                strengthGate?.await()
                PasswordStrength(1234L, version = 2L)
            }
        },
    )
    private val leak = object : CheckPasswordLeak {
        override fun invoke(request: CheckPasswordLeakRequest) = ioEffect {
            leakCalls++
            0
        }
    }
    private val resolveUrl = object : GetEnvSendUrl {
        override fun invoke(request: SendUrlRequest) = ioEffect {
            urlCalls++
            urlGate?.await()
            check(!failUrl)
            "https://example.com/#/send/${request.accessId}"
        }
    }

    fun show() = host.keepAliveFlow.launchIn(screen)

    @Suppress("UNCHECKED_CAST")
    fun accessPrompt(): RouteResultReceiver<ElevatedAccessResult> {
        val intent = assertIs<NavigationIntent.NavigateToRoute>(navigation.intents.single())
        return intent.route as RouteResultReceiver<ElevatedAccessResult>
    }

    private fun toolbox() = CipherToolboxImpl(
        favouriteCipherById = unusedService(),
        rePromptCipherById = unusedService(),
        changeCipherNameById = unusedService(),
        changeCipherTagsById = unusedService(),
        changeCipherPasswordById = unusedService(),
        copyCipherById = unusedService(),
        moveCipherToFolderById = unusedService(),
        patchWatchtowerAlertCipher = unusedService(),
        restoreCipherById = unusedService(),
        trashCipherById = answer(
            ioEffect {
                trashCalls++
                Unit
            },
        ),
        unarchiveCipherById = unusedService(),
        archiveCipherById = unusedService(),
        removeCipherById = unusedService(),
        confirmAccessByPassword = unusedService(),
        cipherMerge = unusedService(),
    )

    private fun keys() = VaultDetailKeys(
        keyPrivateExport = unusedService(),
        keyPublicExport = unusedService(),
        keyCertificateExport = unusedService(),
        gpgKeyExport = unusedService(),
        gpgPublicKeyExport = unusedService(),
        gpgPrivateKeyExport = unusedService(),
        changeGpgKeyExpirationById = answer(false),
        uploadGpgPublicKey = unusedService(),
        getGpgKeyserverConfig = unusedService(),
        getGpgKeyserverState = answer(keyserver),
        refreshGpgPublicKeys = unusedService(),
        verifyGpgPublicKey = unusedService(),
    )

    private fun attachments() = VaultDetailAttachments(
        downloadManager = answer(downloads.onStart { downloadGate?.await() }),
        downloadAttachment = answer(io(Unit)),
        prepareAttachmentDrag = attachmentDrag,
        removeAttachment = answer(io(Unit)),
        attachmentOffline = AttachmentOffline(
            answer(offline),
            answer(io(Unit)),
            answer(io(Unit)),
            answer(io(Unit)),
            answer(flowOf(AttachmentsOfflineAll(false, 0L))),
        ),
        canPreviewAttachment = answer(AttachmentPreviewPolicy.UnsupportedPlatform),
        attachmentPreviewRouteFactory = unusedService(),
    )

    private fun watchtower() = VaultDetailWatchtower(
        getPasskeys = answer(io(emptyList<Any>())),
        getTwoFa = answer(
            ioEffect {
                watchtowerGate?.await()
                emptyList<Any>()
            },
        ),
        tldService = unusedService(),
        equivalentDomainsBuilderFactory = EquivalentDomainsBuilderFactory(
            LogRepositoryBridge(emptyList()),
            answer(flowOf(emptyList<DEquivalentDomains>())),
        ),
        getWatchtowerUnreadAlerts = answer(flowOf(emptyList<DWatchtowerAlert>())),
        markWatchtowerAlertAsRead = unusedService(),
        checkPasswordLeak = leak,
        getCheckPinPasswords = answer(checkPins),
        cipherExpiringCheck = answer(null),
        cipherIncompleteCheck = answer(false),
    )

    suspend fun vault(mode: AppMode = AppMode.Main) = host.vaultViewScreenStateProducer(
        source = VaultDetailSource(
            itemId = "open",
            accountId = "account-id",
            getAccounts = answer(accounts),
            getCanWrite = answer(write),
            getCiphers = answer(ciphers),
            getCollections = object : GetCollections {
                override fun invoke() = membershipUpdates
            },
            getConcealFields = answer(conceal),
            addCipherOpenedHistory = answer(io(Unit)),
        ),
        toolbox = toolbox(),
        keys = keys(),
        attachments = attachments(),
        watchtower = watchtower(),
        mode = mode,
        display = display,
        contentServices = services,
        getOrganizations = answer(flowOf(emptyList<DOrganization>())),
        getFolderTreeById = unusedService(),
        getUrlOverrides = answer(overrides.onStart { overrideGate?.await() }),
        passkeyTargetCheck = answer(io(true)),
        retryCipher = unusedService(),
        passkeysCredentialViewRouteFactory = unusedService(),
        collectionsRouteFactory = unusedService(),
        linkInfoExtractors = extractors,
        confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        environmentAccess = unusedService(),
        environmentMounts = answer(mounts),
    )

    suspend fun send() = host.sendViewScreenStateProducer(
        display = display,
        getAccounts = answer(accounts),
        getCanWrite = answer(write),
        getSends = answer(sends),
        getCiphers = answer(ciphers),
        getConcealFields = answer(conceal),
        toolbox = SendToolboxImpl(unusedService(), unusedService()),
        getEnvSendUrl = resolveUrl,
        linkInfoExtractors = extractors,
        confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        itemContentServices = services,
        sendId = "send-1",
        accountId = "account-id",
    )
}

/** A fixed answer for a single-method dependency of the detail. */
private inline fun <reified T : Any> answer(result: Any?): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { proxy, method, args ->
    when (method.name) {
        "toString" -> T::class.simpleName
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args?.firstOrNull()
        else -> result
    }
} as T

internal fun largeVault(target: DSecret) = listOf(target) + List(4_999) { index ->
    createSecret(
        id = "note-$index",
        type = DSecret.Type.SecureNote,
        service = BitwardenService(
            remote = BitwardenService.Remote(
                id = "00000000-0000-4000-8001-" + index.toString().padStart(12, '0'),
                revisionDate = TEST_INSTANT,
                deletedDate = null,
            ),
        ),
    )
}

internal fun DetailTestScope.editLastNote(index: Int) {
    val previous = ciphers.value
    ciphers.value = previous.dropLast(1) + previous.last().copy(notes = "Edit $index")
}

internal fun VaultViewState.cipher() = assertIs<VaultViewState.Content.Cipher>(content)

internal fun VaultViewState.Content.Cipher.password() =
    items.filterIsInstance<VaultViewItem.Value>().single { it.id == "login.password" }

internal fun detailPasskey() = DSecret.Login.Fido2Credentials(
    credentialId = "credential",
    keyType = "public-key",
    keyAlgorithm = "ECDSA",
    keyCurve = "P-256",
    keyValue = "key",
    rpId = "example.com",
    rpName = "Example",
    counter = 0,
    userHandle = "handle",
    userName = "user",
    userDisplayName = "User",
    discoverable = true,
    creationDate = Instant.parse("2024-01-01T00:00:00Z"),
)
