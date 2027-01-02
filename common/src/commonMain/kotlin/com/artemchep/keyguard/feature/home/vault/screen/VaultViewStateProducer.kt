package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AddCipherOpenedHistoryRequest
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.service.environment.EnvironmentAccess
import com.artemchep.keyguard.common.service.environment.EnvironmentMounts
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractorRegistry
import com.artemchep.keyguard.common.usecase.AddCipherOpenedHistory
import com.artemchep.keyguard.common.usecase.CipherToolbox
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetConcealFields
import com.artemchep.keyguard.common.usecase.GetFolderTreeById
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetUrlOverrides
import com.artemchep.keyguard.common.usecase.PasskeyTargetCheck
import com.artemchep.keyguard.common.usecase.RetryCipher
import com.artemchep.keyguard.di.LocalVaultSessionId
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.detail.DetailColors
import com.artemchep.keyguard.feature.detail.DetailDisplay
import com.artemchep.keyguard.feature.detail.detailDisplay
import com.artemchep.keyguard.feature.detail.produceDetailState
import com.artemchep.keyguard.feature.detail.whileDetailCurrent
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRouteFactory
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherWebsites
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.detailReferences
import com.artemchep.keyguard.feature.home.vault.screen.content.detailWebsites
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.passkeys.PasskeysCredentialViewRouteFactory
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.autoclose.launchAutoPopSelfHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.currentKoinScope
import org.koin.core.scope.Scope
import kotlin.jvm.JvmName

@Composable
fun vaultViewScreenState(
    mode: AppMode,
    contentColor: Color,
    disabledContentColor: Color,
    itemId: String,
    accountId: String,
    expectedCollectionId: String? = null,
) = with(currentKoinScope()) {
    val sessionId = LocalVaultSessionId.current
    produceDetailState(
        screen = "vault_view",
        colors = DetailColors(contentColor, disabledContentColor),
        initial = VaultViewState(),
    ) { colors ->
        vaultViewScreenStateProducer(
            screen = this,
            mode = mode,
            colors = colors,
            itemId = itemId,
            accountId = accountId,
            expectedCollectionId = expectedCollectionId,
            sessionId = sessionId,
        )
    }
}

/** The same session dependencies serve Compose, Wear and the headless Apple screen. */
suspend fun Scope.vaultViewScreenStateProducer(
    screen: RememberStateFlowScope,
    mode: AppMode,
    colors: Flow<DetailColors> = flowOf(DetailColors()),
    itemId: String,
    accountId: String,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>> = get<LinkInfoExtractorRegistry>().values,
    expectedCollectionId: String? = null,
    sessionId: String? = null,
): Flow<VaultViewState> = screen.vaultViewScreenStateProducer(
    source = VaultDetailSource(
        itemId = itemId,
        accountId = accountId,
        getAccounts = get(),
        getCanWrite = get(),
        getCiphers = get(),
        getCollections = get(),
        getConcealFields = get(),
        addCipherOpenedHistory = get(),
        native = VaultDetailNative(
            sync = get(),
            save = get(),
            queueSyncById = get(),
            expectedCollectionId = expectedCollectionId,
            sessionId = sessionId.takeIf { mode == AppMode.Main },
        ),
    ),
    toolbox = get(),
    keys = vaultDetailKeys(),
    watchtower = vaultDetailWatchtower(),
    attachments = vaultDetailAttachments(),
    getOrganizations = get(),
    getFolderTreeById = get(),
    getUrlOverrides = get(),
    passkeyTargetCheck = get(),
    contentServices = cipherContentServices(),
    retryCipher = get(),
    passkeysCredentialViewRouteFactory = get(),
    collectionsRouteFactory = get(),
    linkInfoExtractors = linkInfoExtractors,
    confirmationRouteFactory = get(),
    environmentAccess = get(),
    environmentMounts = get(),
    mode = mode,
    display = detailDisplay(colors),
)

internal class VaultDetail(
    val access: VaultDetailAccess,
    val actions: VaultDetailActions,
    val native: Flow<VaultNativeItems>,
    val websites: StateFlow<CipherWebsites>,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun RememberStateFlowScope.vaultViewScreenStateProducer(
    mode: AppMode,
    display: Flow<DetailDisplay>,
    contentServices: CipherContentServices,
    source: VaultDetailSource,
    toolbox: CipherToolbox,
    keys: VaultDetailKeys,
    attachments: VaultDetailAttachments,
    watchtower: VaultDetailWatchtower,
    getOrganizations: GetOrganizations,
    getFolderTreeById: GetFolderTreeById,
    getUrlOverrides: GetUrlOverrides,
    passkeyTargetCheck: PasskeyTargetCheck,
    retryCipher: RetryCipher,
    passkeysCredentialViewRouteFactory: PasskeysCredentialViewRouteFactory,
    collectionsRouteFactory: CollectionsRouteFactory,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    environmentAccess: EnvironmentAccess,
    environmentMounts: EnvironmentMounts,
): Flow<VaultViewState> {
    val access = source.open(this)
    watchtower.markReadWhenVisible(this, source.itemId)
    val details = access.map { current ->
        current ?: return@map null
        VaultDetail(
            access = current,
            native = source.native?.observe(current) ?: flowOf(VaultNativeItems()),
            actions = VaultDetailActions(
                access = current,
                mode = mode,
                toolbox = toolbox,
                keys = keys,
                gpgPublicKeyParser = contentServices.gpgPublicKeyParser,
                keyPairGenerator = contentServices.keyPairGenerator,
                environmentAccess = environmentAccess,
                environmentMounts = environmentMounts,
                confirmationRouteFactory = confirmationRouteFactory,
            ),
            websites = current.cipher.detailWebsites(
                scope = current.binding.liveScope,
                linkInfoExtractors = linkInfoExtractors,
                services = contentServices,
                overrides = getUrlOverrides(),
                allowSecrets = if (current.hidePasswords) flowOf(false) else current.granted,
            ),
        )
    }.stateIn(screenScope)
    interceptVaultShortcuts(details)
    val rows = VaultDetailRows(
        screen = this,
        mode = mode,
        contentServices = contentServices,
        keys = keys,
        watchtower = watchtower,
        attachments = attachments,
        retryCipher = retryCipher,
        getFolderTreeById = getFolderTreeById,
        getOrganizations = getOrganizations,
        environmentMounts = environmentMounts,
        confirmationRouteFactory = confirmationRouteFactory,
        passkeyTargetCheck = passkeyTargetCheck,
        passkeysCredentialViewRouteFactory = passkeysCredentialViewRouteFactory,
        collectionsRouteFactory = collectionsRouteFactory,
    )
    return details.flatMapLatest { detail ->
        if (detail == null) flowOf(VaultViewState(VaultViewState.Content.NotFound))
        else rows.observe(detail, source.ciphers, display)
    }.whileDetailCurrent(VaultViewState()) { state ->
        (state.content as? VaultViewState.Content.Cipher)?.version
    }
}

/** The selected item and its permissions stay current even while a prompt covers the screen. */
internal class VaultDetailSource(
    val itemId: String,
    private val accountId: String,
    private val getAccounts: GetAccounts,
    private val getCanWrite: GetCanWrite,
    getCiphers: GetCiphers,
    private val getCollections: GetCollections,
    private val getConcealFields: GetConcealFields,
    private val addCipherOpenedHistory: AddCipherOpenedHistory,
    val native: VaultDetailNative? = null,
) {
    val ciphers = getCiphers()

    suspend fun open(screen: RememberStateFlowScope): StateFlow<VaultDetailAccess?> = with(screen) {
        addCipherOpenedHistory(AddCipherOpenedHistoryRequest(accountId = accountId, cipherId = itemId))
            .attempt()
            .launchIn(appScope)
        val account = getAccounts()
            .map { accounts -> accounts.firstOrNull { it.id.id == accountId } }
            .distinctUntilChanged()
        val selected = ciphers
            .map { secrets ->
                secrets.firstOrNull { it.id == itemId && it.accountId == accountId }?.let { cipher ->
                    VaultDetailTarget(cipher, cipher.detailReferences(secrets, vault = true))
                }
            }
            .distinctUntilChanged()
        val target = (native?.guard(selected, accountId, itemId) ?: selected).shareInScreenScope()
        val secretFlow = target.map { it?.cipher }.distinctUntilChanged()
        launchAutoPopSelfHandler(secretFlow)
        vaultDetailAccess(
            account = account,
            target = target,
            collections = getCollections.observeResults(),
            canWrite = getCanWrite(),
            concealFields = getConcealFields(),
        )
    }
}

@JvmName("verifyContextItemList")
fun List<ContextItem>.verify(
    verify: ((() -> Unit) -> Unit)? = null,
): List<ContextItem> = this
    .map {
        when (it) {
            is ContextItem.Section -> it
            is ContextItem.Custom -> it
            is FlatItemAction -> it.verify(verify)
        }
    }

fun List<FlatItemAction>.verify(
    verify: ((() -> Unit) -> Unit)? = null,
) = this
    .map {
        it.verify(verify)
    }

fun FlatItemAction.verify(
    verify: ((() -> Unit) -> Unit)? = null,
) = if (verify != null) {
    val defaultOnClick = onClick
    val protectedOnClick = if (defaultOnClick != null) {
        // lambda
        {
            verify.invoke {
                defaultOnClick()
            }
        }
    } else {
        null
    }
    this.copy(
        onClick = protectedOnClick,
    )
} else {
    this
}
