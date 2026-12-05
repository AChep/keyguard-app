package com.artemchep.keyguard.apple.vault

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.ListSession
import com.artemchep.keyguard.apple.lists.PasswordHistorySnapshot
import com.artemchep.keyguard.apple.model.TotpFieldSnapshot
import com.artemchep.keyguard.feature.home.vault.VaultRoute

/**
 * The vault list, item details, recents, folders, quick copy and Quick Search. Reached through
 * [KeyguardCore.vault].
 */
@Suppress("TooManyFunctions") // One Swift-facing forwarder per bridge action.
class KeyguardVaultCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val context get() = controllers.context
    private val quickCopyController get() = controllers.quickCopyController
    private val quickSearchController get() = controllers.quickSearchController
    private val recentsController get() = controllers.recentsController
    private val cipherDetailController get() = controllers.cipherDetailController
    private val foldersController get() = controllers.foldersController
    private val navigationStackController get() = controllers.navigationStackController
    private val readOnlyListsController get() = controllers.readOnlyListsController

    /**
     * [field] is "username", "password" or "otp"; passwords are copied concealed. No-op while locked or when the
     * field is absent. Named `quick…`, not `copy…`: Kotlin/Native exports `copy`-family names as `doCopy…`.
     */
    suspend fun quickCopyCipherField(secretId: String, accountId: String, field: String) =
        quickCopyController.quickCopyCipherField(secretId, accountId, field)

    suspend fun generateAndCopyPassword() = quickCopyController.generateAndCopyPassword()

    // Quick Search (global hotkey overlay)

    /** Emits [QuickSearchSnapshot.empty] while the vault is locked. */
    fun observeQuickSearch(
        onChange: (QuickSearchSnapshot) -> Unit,
    ): KeyguardCancellable = quickSearchController.observeQuickSearch(onChange)

    /** Live TOTP codes keyed by item id, pushed on Main once per second; empty while locked. */
    fun observeQuickSearchTotp(
        onChange: (Map<String, TotpFieldSnapshot>) -> Unit,
    ): KeyguardCancellable = quickSearchController.observeQuickSearchTotp(onChange)

    /**
     * The Quick Search result rows as state-anchored [VaultListDelta]s — the SAME
     * background-delivered contract as the vault list's `observeListDelta` and
     * [RecentsSession.observe].
     */
    fun observeQuickSearchListDelta(
        onChange: (com.artemchep.keyguard.apple.vault.VaultListDelta) -> Unit,
    ): KeyguardCancellable = quickSearchController.observeQuickSearchListDelta(onChange)

    fun setQuickSearchQuery(text: String) = quickSearchController.setQuickSearchQuery(text)

    /** Bumps the field revision, so the SwiftUI buffer adopts the empty text (unlike [setQuickSearchQuery]). */
    fun clearQuickSearchQuery() = quickSearchController.clearQuickSearchQuery()

    /** Moves the highlighted result by [direction]: +1 down, -1 up. */
    fun moveQuickSearchSelection(direction: Int) = quickSearchController.moveQuickSearchSelection(direction)

    fun moveQuickSearchActionSelection(direction: Int) =
        quickSearchController.moveQuickSearchActionSelection(direction)

    fun selectQuickSearchItem(id: String) = quickSearchController.selectQuickSearchItem(id)

    fun invokeQuickSearchDefaultAction() = quickSearchController.invokeQuickSearchDefaultAction()

    fun invokeQuickSearchAction(typeName: String) = quickSearchController.invokeQuickSearchAction(typeName)

    fun setQuickSearchOpenUrlHandler(handler: ((String) -> Unit)?) =
        quickSearchController.setQuickSearchOpenUrlHandler(handler)

    fun makeRecentsSession(): RecentsSession = recentsController.makeSession()

    /** Creates an independent detail presentation; cancel its observation or call [CipherDetailSession.close]. */
    fun makeCipherDetailSession(itemId: String, accountId: String): CipherDetailSession =
        cipherDetailController.makeSession(itemId, accountId)

    /** Creates an independent vault-list session per call; tear it down with [VaultListSession.close]. */
    fun makeVaultListSession(config: VaultListSessionConfig): VaultListSession =
        makeVaultListSession(
            args = config.toArgs(),
            persistenceScope = config.persistenceScope,
            cipherFilterId = config.cipherFilterId.takeIf { it.isNotEmpty() },
        )

    internal fun makeVaultListSession(
        args: VaultRoute.Args,
        persistenceScope: String,
        cipherFilterId: String? = null,
    ): VaultListSession = VaultListSession(
        ctx = context,
        args = args,
        persistenceScope = persistenceScope,
        navigationInterceptorProvider = { sessionKoin ->
            navigationStackController.interceptor(sessionKoin)
        },
        cipherFilterId = cipherFilterId,
        openListCipher = navigationStackController::openListCipher,
    )

    @Throws(Exception::class)
    suspend fun addFolder(accountId: String, name: String) =
        foldersController.addFolder(accountId, name)

    fun makePasswordHistorySession(itemId: String): ListSession<PasswordHistorySnapshot> =
        readOnlyListsController.makePasswordHistorySession(itemId)
}
