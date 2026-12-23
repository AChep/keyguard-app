package com.artemchep.keyguard.apple.core

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.generator.EmailRelayActionRequestSnapshot
import com.artemchep.keyguard.apple.generator.WordlistActionRequestSnapshot
import com.artemchep.keyguard.apple.vault.VaultDetailTotpSnapshot
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.send.failedSendsRoute

/**
 * The navigation stacks, deep links, stack entry actions and the native handlers producers navigate
 * through. Reached through [KeyguardCore.navigation].
 */
@Suppress("TooManyFunctions") // One Swift-facing forwarder per bridge action.
class KeyguardNavigationCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val navigationStackController get() = controllers.navigationStackController

    /** Sets the handler that opens external URLs for producer-emitted [NavigationIntent.NavigateToBrowser] intents. */
    fun setOpenUrlHandler(handler: ((String) -> Unit)?) =
        navigationStackController.setOpenUrlHandler(handler)

    /** Opens system actions (Maps, Mail, Phone, Messages) independently of browser preferences. */
    fun setOpenSystemUrlHandler(handler: ((String) -> Unit)?) =
        navigationStackController.setOpenSystemUrlHandler(handler)

    /**
     * Sets the handler that presents the native share sheet for a producer-emitted
     * [NavigationIntent.NavigateToShare] intent; the argument is the text to share (the public Send link).
     */
    fun setShareHandler(handler: ((String) -> Unit)?) =
        navigationStackController.setShareHandler(handler)

    fun setPreviewFileHandler(handler: ((String) -> Unit)?) =
        navigationStackController.setPreviewFileHandler(handler)

    fun setShareFileHandler(handler: ((String) -> Unit)?) =
        navigationStackController.setShareFileHandler(handler)

    /**
     * Sets the handler that switches the visible section (tab) when a deep link targets a
     * screen in another section. Scope keys: "vault" / "send" / "generator" / "watchtower" /
     * "settings". Set by the shell.
     */
    fun setSelectScopeHandler(handler: ((String) -> Unit)?) =
        navigationStackController.setSelectScopeHandler(handler)

    /**
     * Sets the handler that presents the native create-item sheet for a
     * producer-emitted `AddRoute`; the arguments are (type, name, username, password).
     */
    fun setAddCipherHandler(handler: ((String, String?, String?, String?) -> Unit)?) =
        navigationStackController.setAddCipherHandler(handler)

    /**
     * Sets the handler that presents the native add-account flow for a
     * producer-emitted login route; the argument is the `AccountType` name
     * ("BITWARDEN" / "KEEPASS").
     */
    fun setAddAccountHandler(handler: ((String, String?) -> Unit)?) =
        navigationStackController.setAddAccountHandler(handler)

    /** Sets the handler that reveals a local file natively; the argument is the file uri. */
    fun setRevealFileHandler(handler: ((String) -> Unit)?) =
        navigationStackController.setRevealFileHandler(handler)

    // Navigation stack. Screens layered above the selection-driven root detail, one stack per scope.

    /** Starts the whole-stack session gate for the unlocked lifetime (shell-owned). */
    fun startNavStackSession(): KeyguardCancellable = navigationStackController.startSession()

    /**
     * Opens a `keyguard://` deep link (call from the SwiftUI `onOpenURL` / AppKit URL
     * handler). Routes it to the native navigation stack; applied after unlock if the
     * vault is still locked. Unrecognized URLs are ignored.
     */
    fun handleDeepLink(url: String) {
        navigationStackController.openDeepLink(url)
    }

    /** Sets the scope (section / tab) that subsequent producer pushes target. */
    fun setNavScope(scope: String) = navigationStackController.setScope(scope)

    /** Observes the navigation stack of one [scope]; each section observes its own. */
    fun observeNavStack(
        scope: String,
        onChange: (List<ScreenEntrySnapshot>) -> Unit,
    ): KeyguardCancellable = navigationStackController.observeNavStack(scope, onChange)

    /** Live TOTP badges of the stacked cipher details, keyed by cipher id. Nothing arrives after cancellation. */
    fun observeNavStackTotp(
        onChange: (Map<String, VaultDetailTotpSnapshot>) -> Unit,
    ): KeyguardCancellable = navigationStackController.observeNavStackTotp(onChange)

    /** Pops every screen of [scope], back to its root. Safe from any thread. */
    fun clearNavScope(scope: String) = navigationStackController.clearScope(scope)

    fun invokeEntryAction(instanceId: Long, actionId: String) =
        navigationStackController.invokeEntryAction(instanceId, actionId)

    fun toggleEntryFavorite(instanceId: Long) =
        navigationStackController.toggleEntryFavorite(instanceId)

    fun setEntryListQuery(instanceId: Long, text: String) =
        navigationStackController.setEntryListQuery(instanceId, text)

    fun retryEntryList(instanceId: Long) = navigationStackController.retryEntryList(instanceId)

    fun openEntryListItem(instanceId: Long, itemId: String) =
        navigationStackController.openEntryListItem(instanceId, itemId)

    fun toggleEntryListSelection(instanceId: Long, itemId: String) =
        navigationStackController.toggleEntryListSelection(instanceId, itemId)

    fun clearEntryListSelection(instanceId: Long) = navigationStackController.clearEntryListSelection(instanceId)

    fun selectAllEntryListItems(instanceId: Long) = navigationStackController.selectAllEntryListItems(instanceId)

    fun requestEntryWordlistAction(
        instanceId: Long,
        actionId: String,
        itemId: String?,
        onResult: (WordlistActionRequestSnapshot?) -> Unit,
    ) = navigationStackController.requestEntryWordlistAction(instanceId, actionId, itemId, onResult)

    fun requestEntryEmailRelayAction(
        instanceId: Long,
        actionId: String,
        itemId: String?,
        onResult: (EmailRelayActionRequestSnapshot?) -> Unit,
    ) = navigationStackController.requestEntryEmailRelayAction(instanceId, actionId, itemId, onResult)

    fun openListSend(origin: ListNavigationOrigin, sendId: String, accountId: String) =
        navigationStackController.openListSend(origin, sendId, accountId)

    fun clearListDetail(origin: ListNavigationOrigin, detailInstanceId: Long) =
        navigationStackController.clearListDetail(origin, detailInstanceId)

    fun popToScreen(scope: String, instanceId: Long?) =
        navigationStackController.popToScreen(scope, instanceId)

    fun pushSendDetail(sendId: String, accountId: String) =
        navigationStackController.pushSendDetail(sendId, accountId)

    fun pushFailedSends(accountId: String, title: String) {
        val route = failedSendsRoute(accountId, title)
        navigationStackController.pushScreen(ScreenKind.SendList(route.args, title), route.descriptor)
    }

    /** Account details have no route descriptor and are not restored on relaunch. */
    fun pushAccountDetail(accountId: String) =
        navigationStackController.pushAccountDetail(accountId)

    fun setEntryFeedbackMessage(instanceId: Long, text: String) =
        navigationStackController.setEntryFeedbackMessage(instanceId, text)

    fun submitEntryFeedback(instanceId: Long) =
        navigationStackController.submitEntryFeedback(instanceId)

    fun setExportPassword(instanceId: Long, text: String) =
        navigationStackController.setExportPassword(instanceId, text)

    fun setExportConfirmationPassword(instanceId: Long, text: String) =
        navigationStackController.setExportConfirmationPassword(instanceId, text)

    fun setImportPassword(instanceId: Long, text: String) =
        navigationStackController.setImportPassword(instanceId, text)

    /** [index] is [com.artemchep.keyguard.apple.vault.ImportItemSnapshot.index]. */
    fun setImportItemSelected(instanceId: Long, index: Int, selected: Boolean) =
        navigationStackController.setImportItemSelected(instanceId, index, selected)

    /** Answers the entry's pending [com.artemchep.keyguard.apple.vault.ImportSnapshot.filePickerRequest]. */
    fun resolveImportFilePicker(
        instanceId: Long,
        requestId: String,
        uri: String,
        name: String?,
        size: Long,
        accessToken: String?,
    ) = navigationStackController.resolveImportFilePicker(instanceId, requestId, uri, name, size, accessToken)

    fun cancelImportFilePicker(instanceId: Long, requestId: String) =
        navigationStackController.cancelImportFilePicker(instanceId, requestId)

    /** The WebDAV and S3 settings sheets of a stack entry; see [ScreenEntrySnapshot.webDavSettings]. */
    fun remoteSettingsSheets(instanceId: Long): RemoteSettingsSheets? =
        navigationStackController.remoteSettingsSheets(instanceId)

    fun pushCollectionsList(accountId: String, organizationId: String?, title: String) =
        navigationStackController.pushCollectionsList(accountId, organizationId, title)
}
