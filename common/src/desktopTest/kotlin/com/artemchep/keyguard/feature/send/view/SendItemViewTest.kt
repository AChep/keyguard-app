package com.artemchep.keyguard.feature.send.view

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import arrow.core.Either
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioRaise
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeServiceInfo
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataServiceInfo
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.app.parser.AndroidAppFDroidParser
import com.artemchep.keyguard.common.service.app.parser.AndroidAppGooglePlayParser
import com.artemchep.keyguard.common.service.app.parser.IosAppAppStoreParser
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractorRegistry
import com.artemchep.keyguard.common.service.extract.impl.LinkInfoPlatformExtractor
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.serialization.json.Json
import com.artemchep.keyguard.common.usecase.GetEnvSendUrl
import com.artemchep.keyguard.common.usecase.GetJustDeleteMeByUrl
import com.artemchep.keyguard.common.usecase.GetJustGetMyDataByUrl
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import java.lang.reflect.Proxy
import kotlin.test.assertNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.backup.FixedDateFormatter
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParserUnsupported
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentFieldReference
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.feature.environments.EnvironmentVariable
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.PatchSendRequest
import com.artemchep.keyguard.common.usecase.PatchSendById
import com.artemchep.keyguard.common.usecase.RemoveSendById
import com.artemchep.keyguard.common.usecase.SendToolbox
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.send.util.SendUtil
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.createSend
import com.artemchep.keyguard.test.environmentPayload
import com.artemchep.keyguard.test.testCopyText
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class SendItemViewTest {
    private val login = createSecret(
        id = "cipher-1",
        name = "Shared login",
        notes = "Shared notes",
        uris = listOf(DSecret.Uri(uri = "https://example.com")),
        fields = listOf(
            DSecret.Field(name = "text", value = "text value", type = DSecret.Field.Type.Text),
            DSecret.Field(name = "hidden", value = "hidden value", type = DSecret.Field.Type.Hidden),
            DSecret.Field(name = "flag", value = "true", type = DSecret.Field.Type.Boolean),
        ),
        login = DSecret.Login(
            username = "user",
            password = "password",
            totp = DSecret.Login.Totp(
                raw = "JBSWY3DPEHPK3PXP",
                token = TotpToken.parse("JBSWY3DPEHPK3PXP").getOrNull()!!,
            ),
            fido2Credentials = listOf(
                DSecret.Login.Fido2Credentials(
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
                ),
            ),
        ),
    )

    private val card = createSecret(
        id = "cipher-card",
        type = DSecret.Type.Card,
        card = DSecret.Card(
            cardholderName = "Holder",
            number = "4111111111111111",
            expMonth = "12",
            expYear = "2030",
            code = "123",
        ),
    )

    /** An item of the vault that the copies link and refer to. */
    private val target = createSecret(
        id = "cipher-target",
        name = "Target",
        service = BitwardenService(
            remote = BitwardenService.Remote(
                id = TARGET_REMOTE_ID,
                revisionDate = Instant.parse("2024-01-01T00:00:00Z"),
                deletedDate = null,
            ),
        ),
        login = DSecret.Login(
            password = "target password",
        ),
    )

    private val item = DSend.Item(
        itemId = "cipher-1",
        itemRevisionDate = null,
        folderName = "Work",
        collectionNames = listOf("Engineering", "Ops"),
        organizationName = "Acme",
        content = login,
    )

    private val services = CipherContentServices(
        cryptoGenerator = NativeCryptoGenerator(),
        dateFormatter = FixedDateFormatter,
        getTotpCode = object : GetTotpCode {
            override fun invoke(token: TotpToken): Flow<Either<Throwable, TotpCode>> =
                flowOf(Either.Left(UnsupportedOperationException()))
        },
        getPasswordStrength = object : GetPasswordStrength {
            override fun invoke(password: String): IO<PasswordStrength> =
                ioRaise(UnsupportedOperationException())
        },
        getGravatarUrl = unused(),
        keyPairGenerator = unused(),
        sshCertificateParser = unused(),
        gpgPublicKeyParser = GpgPublicKeyParserUnsupported,
        cipherUnsecureUrlCheck = object : CipherUnsecureUrlCheck {
            override fun invoke(url: String): Boolean = false
        },
        cipherUnsecureUrlAutoFix = unused(),
        cipherFieldSwitchToggle = unused(),
        getJustDeleteMeByUrl = object : GetJustDeleteMeByUrl {
            override fun invoke(url: String): IO<JustDeleteMeServiceInfo?> = io(null)
        },
        getJustGetMyDataByUrl = object : GetJustGetMyDataByUrl {
            override fun invoke(url: String): IO<JustGetMyDataServiceInfo?> = io(null)
        },
        iosAppAppStoreParser = IosAppAppStoreParser(unusedHttpClient, Json),
        androidAppGooglePlayParser = AndroidAppGooglePlayParser(unusedHttpClient, Json),
        androidAppFDroidParser = AndroidAppFDroidParser(unusedHttpClient),
        executeCommand = unused(),
        vaultViewRouteFactory = VaultViewRouteFactoryDefault,
        vaultRouteFactory = VaultRouteFactoryDefault,
        placeholderFactories = emptyList(),
    )

    /** Tells the websites of an item from its apps. */
    private val linkInfoExtractors = LinkInfoExtractorRegistry(
        values = listOf(LinkInfoPlatformExtractor()),
    ).values

    private suspend fun RememberStateFlowScope.contentItems(
        content: DSecret,
    ) = sendItemContentItems(
        services = services,
        linkInfoExtractors = linkInfoExtractors,
        copy = testCopyText(),
        markdownParser = MarkdownParser(),
        markdown = false,
        contentColor = Color.Unspecified,
        disabledContentColor = Color.Unspecified,
        concealFields = true,
        appIcons = false,
        websiteIcons = false,
        account = createAccount("account-id", AccountType.BITWARDEN),
        ciphers = listOf(target),
        sendName = "Send",
        item = item.copy(content = content),
        content = content,
    ).toList()

    private val toolbox = object : SendToolbox {
        override val patchSendById = object : PatchSendById {
            override fun invoke(request: PatchSendRequest): IO<Boolean> = ioEffect { true }
        }
        override val removeSendById = object : RemoveSendById {
            override fun invoke(ids: Set<String>): IO<Unit> = ioEffect { }
        }
    }

    @Test
    fun `the content of an item send shows as in the vault, but can only be read`() = runTest {
        val scope = newVaultListTestScope(
            screenName = "send-item-content",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = RecordingNavigationController(backgroundScope),
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )

        val items = scope.contentItems(login)

        val values = items.filterIsInstance<VaultViewItem.Value>().associateBy { it.id }
        assertEquals("user", values.getValue("item.content.login.username").value)
        assertTrue(values.getValue("item.content.login.password").visibility.concealed)
        assertTrue(items.any { it is VaultViewItem.Totp && it.id == "item.content.login.totp" })
        assertTrue(items.any { it is VaultViewItem.Uri && it.id == "item.content.link.website.0" })
        val fields = values.values.associateBy { it.title }
        assertEquals("text value", fields.getValue("text").value)
        assertTrue(fields.getValue("hidden").visibility.concealed)
        assertTrue(items.filterIsInstance<VaultViewItem.Switch>().single { it.title == "flag" }.value)
        assertTrue(items.any { it is VaultViewItem.Note && it.id == "item.content.note.text" })
        assertEquals("Acme", values.getValue("item.content.organization").value)
        assertEquals("Work", values.getValue("item.content.folder").value)
        assertEquals("Engineering, Ops", values.getValue("item.content.collections").value)
        // A passkey of a copy can not be used or opened.
        val passkey = items.filterIsInstance<VaultViewItem.Passkey>().single()
        assertNull(passkey.onUse)
        assertNull(passkey.onClick)
        // A copy has no Watchtower alerts.
        assertTrue(
            items.none {
                it is VaultViewItem.ReusedPassword ||
                    it is VaultViewItem.InactiveTotp ||
                    it is VaultViewItem.InactivePasskey
            },
        )
        // The IDs never clash with the rows of the send around them.
        assertEquals(items.size, items.map { it.id }.toSet().size)
    }

    @Test
    fun `an item send shows its content, then the item, then the rest`() = runTest {
        val scope = newVaultListTestScope(
            screenName = "send-item-layout",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = RecordingNavigationController(backgroundScope),
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )
        val send = createSend(
            id = "send-item",
            type = DSend.Type.Item,
            text = null,
            item = item,
        )

        val items = scope.sendViewItems(
            markdownParser = MarkdownParser(),
            canEdit = true,
            contentColor = Color.Unspecified,
            disabledContentColor = Color.Unspecified,
            tfaService = unused(),
            retryCipher = unused(),
            markdown = false,
            concealFields = true,
            websiteIcons = false,
            downloadManager = unused(),
            getGravatarUrl = unused(),
            getEnvSendUrl = object : GetEnvSendUrl {
                override fun invoke(send: DSend): IO<String> = io("https://send.example.com/link")
            },
            copy = testCopyText(),
            dateFormatter = FixedDateFormatter,
            account = createAccount("account-id", AccountType.BITWARDEN),
            send = send,
            source = null,
            ciphers = listOf(target),
            appIcons = false,
            onOpenSource = null,
            itemContentServices = services,
            linkInfoExtractors = linkInfoExtractors,
        ).toList()

        val dividers = items.withIndex().filter { it.value is VaultViewItem.Divider }.map { it.index }
        assertEquals(2, dividers.size)
        val (contentEnd, itemEnd) = dividers
        // The content has no header.
        assertTrue(items.subList(0, contentEnd).any { it.id == "item.content.login.username" })
        assertTrue(items.subList(0, contentEnd).none { it.id == "item" })
        // The item sits between the dividers, raised.
        val link = items.subList(contentEnd, itemEnd).filterIsInstance<VaultViewItem.Link>().single()
        assertEquals(1.dp, link.elevation)
        // The rest of the send follows.
        assertTrue(items.subList(itemEnd, items.size).any { it.id == "url.url" })
        assertEquals(items.size, items.map { it.id }.toSet().size)
    }

    @Test
    fun `a card of a copy shows as a card`() = runTest {
        val scope = newVaultListTestScope(
            screenName = "send-item-card",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = RecordingNavigationController(backgroundScope),
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )

        val items = scope.contentItems(card)

        val model = items.filterIsInstance<VaultViewItem.Card>().single()
        assertEquals("item.content.card", model.id)
        assertEquals("4111111111111111", model.data.number)
    }

    @Test
    fun `an environment of a copy shows references but never their values`() = runTest {
        val scope = newVaultListTestScope(
            screenName = "send-item-environment",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = RecordingNavigationController(backgroundScope),
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )
        val definition = EnvironmentDefinition(
            variables = listOf(
                EnvironmentVariable("TOKEN", EnvironmentValueSource.Literal("literal value")),
                EnvironmentVariable(
                    name = "PASSWORD",
                    source = EnvironmentValueSource.Reference(
                        cipherId = TARGET_REMOTE_ID,
                        field = EnvironmentFieldReference.Password,
                    ),
                ),
            ),
        )
        val environment = createSecret(
            id = "cipher-environment",
            type = DSecret.Type.Environment,
        ).copy(environment = environmentPayload(definition))

        val items = scope.contentItems(environment)

        val values = items.filterIsInstance<VaultViewItem.Value>().associateBy { it.id }
        assertEquals("literal value", values.getValue("item.content.environment.0").value)
        val reference = values.getValue("item.content.environment.1")
        assertEquals("", reference.value)
        assertTrue(reference.visibility.hidden)
        assertEquals("cipher-target", reference.reference?.item?.source?.id)
    }

    @Test
    fun `a copy shows its linked items and tags`() = runTest {
        val scope = newVaultListTestScope(
            screenName = "send-item-relations",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = RecordingNavigationController(backgroundScope),
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )
        val content = createSecret(
            id = "cipher-1",
            tags = listOf("work"),
            links = listOf(DSecret.Link(TARGET_REMOTE_ID)),
        )

        val items = scope.contentItems(content)

        val link = items.filterIsInstance<VaultViewItem.Link>().single()
        assertEquals("cipher-target", link.presentation?.source?.id)
        assertEquals(listOf("work"), items.filterIsInstance<VaultViewItem.Tags>().single().tags)
    }

    @Test
    fun `an item send can be deleted but not changed`() = runTest {
        val scope = newVaultListTestScope(
            screenName = "send-item-actions",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = RecordingNavigationController(backgroundScope),
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )
        val itemSend = createSend(
            id = "send-item",
            type = DSend.Type.Item,
            text = null,
            item = item,
        )
        val textSend = createSend(id = "send-text")

        suspend fun actionIds(sends: List<DSend>) = with(scope) {
            SendUtil.actions(
                confirmationRouteFactory = ConfirmationRouteFactoryDefault,
                toolbox = toolbox,
                sends = sends,
                canEdit = true,
            )
        }.filterIsInstance<FlatItemAction>().mapNotNull { it.id }

        assertEquals(listOf("send.delete"), actionIds(listOf(itemSend)))
        assertEquals(listOf("send.delete"), actionIds(listOf(itemSend, textSend)))
        assertTrue("send.rename" in actionIds(listOf(textSend)))
    }
}

private const val TARGET_REMOTE_ID = "8b4a3e8c-2b6f-4f5e-9b1a-0c2d3e4f5a6b"

/** The app stores are asked only about the apps of an item, which the copies have none of. */
private val unusedHttpClient = HttpClient(MockEngine { error("The test makes no requests") })

/** A service that the rows under test never call. */
private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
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
