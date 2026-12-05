package com.artemchep.keyguard.apple.dialog

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.add.AddFilePickerRequest
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.directory.ServiceDirectoryDetailSnapshot

/**
 * The app-level dialogs. Editors own their form dialogs through FormDialogsSession. Reached through
 * [KeyguardCore.dialogs].
 */
@Suppress("TooManyFunctions") // One Swift-facing forwarder per bridge action.
class KeyguardDialogsCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val dialogController get() = controllers.dialogController

    // Dialogs

    fun observePasswordMemory(
        onChange: (PasswordMemorySnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observePasswordMemory(
        onChange,
    )

    fun setPasswordMemoryText(text: String) = dialogController.setPasswordMemoryText(text)

    fun verifyPasswordMemory() = dialogController.verifyPasswordMemory()

    fun closePasswordMemory() = dialogController.closePasswordMemory()

    fun observeLargeType(
        onChange: (LargeTypeSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeLargeType(onChange)

    fun selectLargeTypeSymbol(index: Int) = dialogController.selectLargeTypeSymbol(index)

    fun closeLargeType() = dialogController.closeLargeType()

    fun observeBarcode(
        onChange: (BarcodeSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeBarcode(onChange)

    fun selectBarcodeFormat(id: String) = dialogController.selectBarcodeFormat(id)

    fun closeBarcode() = dialogController.closeBarcode()

    fun observePasskeyCredential(
        onChange: (PasskeyCredentialSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observePasskeyCredential(onChange)

    fun usePasskeyCredential() = dialogController.usePasskeyCredential()

    fun closePasskeyCredential() = dialogController.closePasskeyCredential()

    fun observeAttachmentPreview(
        onChange: (AttachmentPreviewSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeAttachmentPreview(onChange)

    /** Report the effective SwiftUI color scheme on every change; an open preview re-highlights its code with it. */
    fun setInterfaceDarkMode(isDark: Boolean) = dialogController.setInterfaceDarkMode(isDark)

    /**
     * Copies the previewed text through the app clipboard, so auto-clear applies. Named `invoke…`, not `copy…`:
     * Kotlin/Native exports `copy`-family names as `doCopy…`.
     */
    fun invokeAttachmentPreviewCopy() = dialogController.invokeAttachmentPreviewCopy()

    /** Copies the full value of a JSON tree node, by its id, the same way as [invokeAttachmentPreviewCopy]. */
    fun invokeAttachmentPreviewJsonCopy(id: String) = dialogController.invokeAttachmentPreviewJsonCopy(id)

    fun attachmentPreviewBack() = dialogController.attachmentPreviewBack()

    fun attachmentPreviewOpenBreadcrumb(index: Int) = dialogController.attachmentPreviewOpenBreadcrumb(index)

    fun attachmentPreviewSave() = dialogController.attachmentPreviewSave()

    fun attachmentPreviewOpenEntry(id: String, save: Boolean) = dialogController.attachmentPreviewOpenEntry(id, save)

    fun attachmentPreviewPassword(password: String) = dialogController.attachmentPreviewPassword(password)

    fun attachmentPreviewCancel() = dialogController.attachmentPreviewCancel()

    fun prepareAttachmentPreviewExport(
        onResult: (com.artemchep.keyguard.apple.dialog.AttachmentArchiveExportSnapshot?) -> Unit,
    ) = dialogController.prepareAttachmentPreviewExport(onResult)

    fun finishAttachmentPreviewExport(
        id: String,
        outcome: com.artemchep.keyguard.apple.dialog.AttachmentArchiveExportOutcomeSnapshot,
    ) = dialogController.finishAttachmentPreviewExport(id, outcome)

    fun closeAttachmentPreview() = dialogController.closeAttachmentPreview()

    // Confirmation dialog

    fun observeConfirmation(
        onChange: (ConfirmationSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeConfirmation(onChange)

    fun setConfirmationItemBoolean(key: String, value: Boolean) =
        dialogController.setConfirmationItemBoolean(key, value)

    fun setConfirmationItemString(key: String, text: String) =
        dialogController.setConfirmationItemString(key, text)

    fun selectConfirmationItemEnum(key: String, optionKey: String) =
        dialogController.selectConfirmationItemEnum(key, optionKey)

    fun addConfirmationItem() = dialogController.addConfirmationItem()

    fun removeConfirmationItem(key: String) = dialogController.removeConfirmationItem(key)

    fun selectConfirmationItemFile(key: String) =
        dialogController.selectConfirmationItemFile(key)

    fun clearConfirmationItemFile(key: String) =
        dialogController.clearConfirmationItemFile(key)

    /** Opens the "learn more" link of the selected option of a confirmation choice row. */
    fun openConfirmationItemDoc(key: String) = dialogController.openConfirmationItemDoc(key)

    fun confirmConfirmation() = dialogController.confirmConfirmation()

    fun closeConfirmation() = dialogController.closeConfirmation()

    fun setConfirmationFilePickerRequestHandler(handler: ((AddFilePickerRequest) -> Unit)?) =
        dialogController.setConfirmationFilePickerRequestHandler(handler)

    fun resolveConfirmationFilePicker(requestId: String, uri: String, name: String?, size: Long) =
        dialogController.resolveConfirmationFilePicker(requestId, uri, name, size)

    fun cancelConfirmationFilePicker(requestId: String) =
        dialogController.cancelConfirmationFilePicker(requestId)

    // Master-password re-prompt ("elevated access") dialog

    fun observeElevatedAccess(
        onChange: (ElevatedAccessSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeElevatedAccess(onChange)

    fun setElevatedAccessPassword(text: String) =
        dialogController.setElevatedAccessPassword(text)

    fun triggerElevatedAccessBiometric() = dialogController.triggerElevatedAccessBiometric()

    fun triggerElevatedAccessYubiKey() = dialogController.triggerElevatedAccessYubiKey()

    fun confirmElevatedAccess() = dialogController.confirmElevatedAccess()

    fun closeElevatedAccess() = dialogController.closeElevatedAccess()

    // Service info dialog

    fun observeServiceInfo(
        onChange: (ServiceDirectoryDetailSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeServiceInfo(onChange)

    fun closeServiceInfo() = dialogController.closeServiceInfo()

    // Data breach (HIBP) dialogs

    fun observeEmailLeak(
        onChange: (EmailLeakSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeEmailLeak(onChange)

    fun closeEmailLeak() = dialogController.closeEmailLeak()

    fun observePasswordLeak(
        onChange: (PasswordLeakSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observePasswordLeak(onChange)

    fun closePasswordLeak() = dialogController.closePasswordLeak()

    fun observeWebsiteLeak(
        onChange: (WebsiteLeakSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeWebsiteLeak(onChange)

    fun closeWebsiteLeak() = dialogController.closeWebsiteLeak()

    // Color picker dialog

    fun observeColorPicker(
        onChange: (ColorPickerSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeColorPicker(onChange)

    fun selectColorPickerSwatch(id: String) = dialogController.selectColorPickerSwatch(id)

    fun confirmColorPicker() = dialogController.confirmColorPicker()

    fun closeColorPicker() = dialogController.closeColorPicker()

    // Collection / organization info dialog

    fun observeInfoDialog(
        onChange: (InfoDialogSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeInfoDialog(onChange)

    fun closeInfoDialog() = dialogController.closeInfoDialog()

    // The add form's "Link to an item" cipher picker.

    fun observeCipherLinkPicker(
        onChange: (com.artemchep.keyguard.apple.dialog.CipherLinkPickerSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeCipherLinkPicker(onChange)

    fun setCipherLinkPickerQuery(text: String) = dialogController.setCipherLinkPickerQuery(text)

    fun selectCipherLinkPickerItem(id: String) = dialogController.selectCipherLinkPickerItem(id)

    fun closeCipherLinkPicker() = dialogController.closeCipherLinkPicker()

    // The environment editor's drill-down picker of a field of another item.

    fun observeCipherFieldPicker(
        onChange: (com.artemchep.keyguard.apple.dialog.CipherFieldPickerSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeCipherFieldPicker(onChange)

    fun setCipherFieldPickerQuery(text: String) = dialogController.setCipherFieldPickerQuery(text)

    fun selectCipherFieldPickerItem(id: String) = dialogController.selectCipherFieldPickerItem(id)

    fun selectCipherFieldPickerField(id: String) = dialogController.selectCipherFieldPickerField(id)

    fun backCipherFieldPicker() = dialogController.backCipherFieldPicker()

    fun closeCipherFieldPicker() = dialogController.closeCipherFieldPicker()

    // Account picker ("Save to", "Copy to…") and folder picker ("Move to folder")

    fun observeAccountPicker(
        onChange: (AccountPickerSnapshot?) -> Unit,
    ): KeyguardCancellable = dialogController.observeAccountPicker(onChange)

    fun setAccountPickerNewFolderName(text: String) = dialogController.setAccountPickerNewFolderName(text)

    fun selectAccountPickerItem(key: String) = dialogController.selectAccountPickerItem(key)

    fun confirmAccountPicker() = dialogController.confirmAccountPicker()

    fun closeAccountPicker() = dialogController.closeAccountPicker()
}
