package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.ui.graphics.Color
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DGpgKeyserverState
import com.artemchep.keyguard.common.service.app.parser.AndroidAppFDroidParser
import com.artemchep.keyguard.common.service.app.parser.AndroidAppGooglePlayParser
import com.artemchep.keyguard.common.service.app.parser.IosAppAppStoreParser
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyInfo
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParserUnsupported
import com.artemchep.keyguard.common.service.crypto.KeyPairGenerator
import com.artemchep.keyguard.common.service.crypto.SshCertificateParser
import com.artemchep.keyguard.common.service.execute.ExecuteCommand
import com.artemchep.keyguard.common.service.placeholder.Placeholder
import com.artemchep.keyguard.common.service.placeholder.PlaceholderFactoryRegistry
import com.artemchep.keyguard.common.usecase.CheckPasswordLeak
import com.artemchep.keyguard.common.usecase.CipherFieldSwitchToggle
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlAutoFix
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetJustDeleteMeByUrl
import com.artemchep.keyguard.common.usecase.GetJustGetMyDataByUrl
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GpgKeyPrivateExport
import com.artemchep.keyguard.common.usecase.GpgKeyPublicExport
import com.artemchep.keyguard.common.usecase.KeyCertificateExport
import com.artemchep.keyguard.common.usecase.KeyPrivateExport
import com.artemchep.keyguard.common.usecase.KeyPublicExport
import com.artemchep.keyguard.common.usecase.PasskeyTargetCheck
import com.artemchep.keyguard.feature.auth.AccountViewRouteFactory
import com.artemchep.keyguard.feature.detail.DetailAvatars
import com.artemchep.keyguard.feature.detail.DetailDisplay
import com.artemchep.keyguard.feature.detail.detailAvatars
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactory
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRouteFactory
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.passkeys.PasskeysCredentialViewRouteFactory
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.compose.resources.StringResource
import org.koin.core.scope.Scope
import kotlin.time.Instant

/**
 * What the content rows of an item need, see [cipherContentItems]: the
 * login, card, identity, bank account, driver's license, passport, SSH and
 * GPG keys, environment, websites, custom fields, linked items and notes. The vault shows the rows of its items with
 * everything on; a copy of an item that is not in the vault, such as the
 * one of an item send, has no [vault], so its rows can only be read.
 */
internal class CipherContentContext(
    val services: CipherContentServices,
    val copy: CopyText,
    /** A started native drag may finish even after the originating row is replaced. */
    val dragScope: CoroutineScope,
    val live: CipherLiveRows,
    val now: Instant,
    val account: DAccount,
    val related: CipherRelatedItems,
    /** The parsed public key of the GPG key of the item, or `null` if it has none. */
    val gpgKeyInfo: GpgPublicKeyInfo?,
    val display: CipherContentDisplay,
    val secrecy: CipherContentSecrecy,
    /** What only an item of the vault has, or `null` for a copy of an item. */
    val vault: CipherContentVaultContext?,
)

/** The services the content rows of an item use. */
internal class CipherContentServices(
    val cryptoGenerator: CryptoGenerator,
    val dateFormatter: DateFormatter,
    val getTotpCode: GetTotpCode,
    val getPasswordStrength: GetPasswordStrength,
    val avatars: DetailAvatars,
    val keyPairGenerator: KeyPairGenerator,
    val sshCertificateParser: SshCertificateParser,
    val gpgPublicKeyParser: GpgPublicKeyParser,
    val cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    val cipherUnsecureUrlAutoFix: CipherUnsecureUrlAutoFix,
    val cipherFieldSwitchToggle: CipherFieldSwitchToggle,
    val getJustDeleteMeByUrl: GetJustDeleteMeByUrl,
    val getJustGetMyDataByUrl: GetJustGetMyDataByUrl,
    val iosAppAppStoreParser: IosAppAppStoreParser,
    val androidAppGooglePlayParser: AndroidAppGooglePlayParser,
    val androidAppFDroidParser: AndroidAppFDroidParser,
    val executeCommand: ExecuteCommand,
    val accountViewRouteFactory: AccountViewRouteFactory,
    val vaultViewRouteFactory: VaultViewRouteFactory,
    val vaultRouteFactory: VaultRouteFactory,
    val placeholderFactories: List<Placeholder.Factory>,
)

internal fun Scope.cipherContentServices() = CipherContentServices(
    cryptoGenerator = get(),
    dateFormatter = get(),
    getTotpCode = get(),
    getPasswordStrength = get(),
    avatars = detailAvatars(),
    keyPairGenerator = get(),
    sshCertificateParser = get(),
    gpgPublicKeyParser = getOrNull<GpgPublicKeyParser>()
        ?: GpgPublicKeyParserUnsupported,
    cipherUnsecureUrlCheck = get(),
    cipherUnsecureUrlAutoFix = get(),
    cipherFieldSwitchToggle = get(),
    getJustDeleteMeByUrl = get(),
    getJustGetMyDataByUrl = get(),
    iosAppAppStoreParser = get(),
    androidAppGooglePlayParser = get(),
    androidAppFDroidParser = get(),
    executeCommand = get(),
    accountViewRouteFactory = get(),
    vaultViewRouteFactory = get(),
    vaultRouteFactory = get(),
    placeholderFactories = get<PlaceholderFactoryRegistry>().values,
)

/** How the content rows of an item look. */
internal class CipherContentDisplay(
    val markdownParser: MarkdownParser,
    val markdown: Boolean,
    val contentColor: Color,
    val disabledContentColor: Color,
    val appIcons: Boolean,
    val websiteIcons: Boolean,
    /** Whether the rows show the keyboard shortcuts that the screen binds. */
    val keyShortcuts: Boolean,
    /** Put before the IDs of the rows, so they do not clash with the rows around them. */
    val idPrefix: String,
) {
    fun id(id: String) = idPrefix + id

    fun shortcut(shortcut: KeyShortcut) = shortcut.takeIf { keyShortcuts }
}

internal fun DetailDisplay.forContent(
    markdownParser: MarkdownParser,
    keyShortcuts: Boolean,
    idPrefix: String,
) = CipherContentDisplay(
    markdownParser = markdownParser,
    markdown = markdown,
    contentColor = colors.content,
    disabledContentColor = colors.disabled,
    appIcons = appIcons,
    websiteIcons = websiteIcons,
    keyShortcuts = keyShortcuts,
    idPrefix = idPrefix,
)

/** A section titled [one] for a single item and [many] for more. */
internal suspend fun TranslatorScope.createSection(
    id: String,
    count: Int,
    one: StringResource,
    many: StringResource,
) = VaultViewItem.Section(
    id = id,
    text = translate(if (count > 1) many else one),
)

/**
 * How the content rows of an item hide its secrets. The defaults are those
 * of a copy of an item: no access to confirm, no global reveal.
 */
internal class CipherContentSecrecy(
    val concealFields: Boolean,
    /** Whether the user may not see the password and other secrets. */
    val hasCanNotSeePassword: Boolean = false,
    /** Asks the user to confirm the access before an action that reveals a secret. */
    val verify: ((() -> Unit) -> Unit)? = null,
    val globalConfig: Visibility.Global? = null,
    val transformUserEvent: (Boolean, (Boolean) -> Unit) -> Unit = Visibility().transformUserEvent,
) {
    /** A secret: concealed, and hidden from a user who may not see it. */
    fun secretVisibility(
        concealed: Boolean = concealFields,
    ) = Visibility(
        concealed = concealed || hasCanNotSeePassword,
        hidden = hasCanNotSeePassword,
        transformUserEvent = transformUserEvent,
        globalConfig = globalConfig,
    )

    /** A sensitive value that the user may still see: concealed only. */
    fun concealedVisibility(
        concealed: Boolean = concealFields,
    ) = Visibility(
        concealed = concealed,
        transformUserEvent = transformUserEvent,
        globalConfig = globalConfig,
    )

    /** A note: concealed while the item asks to confirm the access. */
    fun noteVisibility() = concealedVisibility(
        concealed = verify != null,
    )

    /** The [verify] of the actions of a secret, if the secrets are concealed. */
    fun secretVerify(
        concealed: Boolean = concealFields,
    ) = verify.takeIf { concealed }
}

/**
 * What only an item of the vault has: the actions that change the item or
 * save its keys, Watchtower alerts, the reused password count, the passkey
 * actions, the keyserver status and the local .env files.
 */
internal class CipherContentVaultContext(
    val mode: AppMode,
    val checkPasswordLeak: CheckPasswordLeak,
    /** `false` to skip the strength and leak checks of a PIN password. */
    val checkPinPasswords: Boolean,
    val loginAlerts: List<VaultViewItem>,
    val passkeyTargetCheck: PasskeyTargetCheck,
    val passkeysCredentialViewRouteFactory: PasskeysCredentialViewRouteFactory,
    val authorize: (() -> Unit) -> Unit,
    /** Whether the user may change the item: toggle its fields, fix its websites. */
    val canEdit: Boolean,
    val keyPublicExport: KeyPublicExport,
    val keyPrivateExport: KeyPrivateExport,
    val keyCertificateExport: KeyCertificateExport,
    val gpgPublicKeyExport: GpgKeyPublicExport,
    val gpgPrivateKeyExport: GpgKeyPrivateExport,
    val gpgKeyserverState: DGpgKeyserverState?,
    /**
     * The actions that copy an authentication key to a new SSH Key item, by the
     * fingerprint of the key. Only the keys that the user may copy have one.
     */
    val gpgSshKeyActions: Map<String, FlatItemAction>,
    val mountsSection: EnvironmentMountsSection,
)
